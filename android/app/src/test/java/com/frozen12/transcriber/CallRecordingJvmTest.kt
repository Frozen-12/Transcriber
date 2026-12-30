package com.frozen12.transcriber

import com.frozen12.transcriber.audio.WavParser
import com.frozen12.transcriber.calls.CallConnection
import com.frozen12.transcriber.calls.CallGate
import com.frozen12.transcriber.calls.CallMode
import com.frozen12.transcriber.calls.CallPcm
import com.frozen12.transcriber.calls.CallRecording
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.engine.Segment
import com.frozen12.transcriber.recorder.LocalRecordings
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CallRecordingJvmTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun incomingAndOutgoingFiltersApplyOncePerCall() {
        for (mode in CallMode.entries) {
            val gate = CallGate(mode)
            gate.ring()
            assertFalse(gate.active)
            assertEquals(mode in setOf(CallMode.ALL, CallMode.INCOMING), gate.offHook())
            assertTrue(gate.incoming)
            assertFalse(gate.offHook())
            gate.idle()
            assertFalse(gate.active)
            assertEquals(mode in setOf(CallMode.ALL, CallMode.OUTGOING), gate.offHook())
            assertFalse(gate.incoming)
            gate.ring()
            assertFalse(gate.offHook())
            assertFalse(gate.incoming)
        }
    }

    @Test fun missedCallDoesNotStartCaptureOrAffectNextCall() {
        val gate = CallGate(CallMode.INCOMING)
        gate.ring()
        gate.idle()
        assertFalse(gate.offHook())
        assertTrue(gate.active)
        assertFalse(gate.incoming)
    }

    @Test fun shizukuConnectionRetriesAreBoundedAndNeverCancelTooEarly() {
        assertTrue(CallConnection.TIMEOUT_MS >= 15_000L)
        assertTrue(CallConnection.canRetry(0))
        assertTrue(CallConnection.canRetry(CallConnection.MAX_ATTEMPTS - 2))
        assertFalse(CallConnection.canRetry(CallConnection.MAX_ATTEMPTS - 1))
        assertTrue(CallConnection.retryDelayMs(2) > CallConnection.retryDelayMs(1))
        assertTrue(CallConnection.retryDelayMs(1) > 0)
    }

    @Test fun alreadyActiveCallHasUnknownDirection() {
        val gate = CallGate(CallMode.OUTGOING)
        assertFalse(gate.offHook())
        assertFalse(gate.directionKnown)
        gate.idle()
        assertTrue(gate.offHook())
        assertTrue(gate.directionKnown)
    }

    @Test fun stereoRecordingIsPrivateAndReadableAfterClose() {
        val root = temp.newFolder()
        val calls = LocalRecordings.calls(root).apply { mkdirs() }
        val pcm = ByteArray(6400) { when (it % 4) { 1 -> 32; 3 -> 16; else -> 0 } }
        CallRecording(calls, incoming = true, channels = 2).use { call ->
            call.write(pcm)
            assertTrue(LocalRecordings.list(root).isEmpty())
            assertFalse(call.oneSided)
            val file = call.publish()
            val (mono, rate) = WavParser.parse(file.readBytes())
            assertEquals(16000, rate)
            assertEquals(1600, mono.size)
            assertEquals(0.1875f, mono.first(), 0.00001f)
        }
        val recording = LocalRecordings.list(root).single()
        assertTrue(recording.isCall)
        assertEquals(0.1, recording.durationSec, 0.00001)
        assertTrue(recording.name.startsWith("Входящий"))
    }

    @Test fun silenceOrShortAudioNeverLeavesAPartialRecording() {
        val dir = temp.newFolder()
        for (pcm in listOf(ByteArray(32000), ByteArray(200) { 42 })) {
            CallRecording(dir, incoming = false, channels = 1).use { call ->
                call.write(pcm)
                assertThrows(IllegalStateException::class.java) { call.publish() }
            }
            assertTrue(dir.listFiles()!!.isEmpty())
        }
    }

    @Test fun oneSilentChannelKeepsTheOtherAndWarns() {
        val dir = temp.newFolder()
        CallRecording(dir, incoming = false, channels = 2).use { call ->
            call.write(ByteArray(6400) { if (it % 4 == 3) 24 else 0 })
            assertTrue(call.oneSided)
            assertTrue(call.publish().isFile)
        }
    }

    @Test fun stereoTextUsesChannelIdentityAndSortsBothSidesByTime() {
        CallRecording(temp.newFolder(), incoming = true, channels = 2).use { call ->
            call.write(ByteArray(64000) { when (it % 4) { 1 -> 64; 3 -> -32; else -> 0 } })
            val audio = CallPcm(call.publish())
            assertEquals(0.125f, audio.read(0, 1).first(), 0.00001f)
            val progress = mutableListOf<Float>()
            val segments = audio.recognizeStereo({ progress.add(it) }) { samples, report ->
                report(0.5f)
                if (samples.first() > 0) listOf(Segment(0.5, 0.9, "Да"))
                else listOf(Segment(0.0, 0.4, "Алло"))
            }
            assertEquals("Собеседник: Алло\nЯ: Да", Formats.plainText(segments, true))
            assertTrue(Formats.structuredText(segments, true).contains("Я: Да"))
            assertTrue(Formats.srt(segments, true).contains("Собеседник: Алло"))
            assertTrue(Formats.plainText(segments).startsWith("Участник 2"))
            assertEquals(progress.sorted(), progress)
            assertEquals(1f, progress.last())
        }
    }
}
