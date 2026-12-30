package com.frozen12.transcriber

import com.frozen12.transcriber.audio.WavParser
import com.frozen12.transcriber.recorder.LivePcmQueue
import com.frozen12.transcriber.recorder.RecordingFilter
import com.frozen12.transcriber.recorder.WavFileWriter
import com.frozen12.transcriber.recorder.startCapture
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RecorderJvmTest {
    private class TestFilter : RecordingFilter {
        override var enabled = false
        var closed = false
        override fun enable(): Boolean {
            enabled = true
            return true
        }
        override fun close() { closed = true }
    }

    @Test
    fun filterIsActiveBeforeFirstReadAndReleasedAfterCapture() {
        val filter = TestFilter()
        val active = startCapture({ filter }) { check(filter.enabled) }
        assertTrue(active === filter && !filter.closed)
        active?.close()
        assertTrue(filter.closed)
    }

    @Test
    fun filterFailureDoesNotPreventCaptureOrStartItTwice() {
        var starts = 0
        assertEquals(null, startCapture({ error("Не поддерживается") }) { starts++ })
        assertEquals(1, starts)
        val filter = TestFilter()
        assertEquals(null, startCapture({ filter }) {
            starts++
            filter.enabled = false
        })
        assertTrue(filter.closed)
        assertEquals(2, starts)
    }

    @Test
    fun failedStartReleasesFilterBeforeRetry() {
        val filter = TestFilter()
        var attempts = 0
        assertEquals(null, startCapture({ filter }) {
            attempts++
            if (attempts == 1) error("Микрофон не принимает фильтр")
            check(filter.closed)
        })
        assertEquals(2, attempts)
    }

    @Test(expected = IllegalStateException::class)
    fun microphoneFailureWithoutFilterIsReported() {
        startCapture({ null }) { error("Микрофон занят") }
    }

    @Test(timeout = 5000)
    fun wavAndLiveReceiveIdenticalPcmIncludingLastPartialBlock() {
        val file = File.createTempFile("mic_", ".wav")
        try {
            val samples = ShortArray(65536) { (it + Short.MIN_VALUE).toShort() }
            val blocks = mutableListOf<FloatArray>()
            val errors = mutableListOf<String>()
            val reader = ShortArray(1600)
            LivePcmQueue(16, { errors.add(it) }) { blocks.add(it) }.use { live ->
                WavFileWriter(file).use { wav ->
                    for (offset in samples.indices step reader.size) {
                        val n = minOf(reader.size, samples.size - offset)
                        samples.copyInto(reader, 0, offset, offset + n)
                        wav.write(reader, n)
                        live.offer(reader, n)
                        reader.fill(0)
                    }
                }
            }
            assertTrue(errors.isEmpty())
            val (pcm, rate) = WavParser.parse(file.readBytes())
            assertEquals(16000, rate)
            assertArrayEquals(FloatArray(samples.size) { samples[it] / 32768f }, pcm, 0f)
            assertEquals(List(12) { 5120 } + 4096, blocks.map { it.size })
            assertArrayEquals(pcm, blocks.flatMap { it.toList() }.toFloatArray(), 0f)
        } finally {
            file.delete()
        }
    }

    @Test(timeout = 5000)
    fun stalledRecognizerDoesNotBlockRecordingOrSkipWavSamples() {
        val file = File.createTempFile("slow_", ".wav")
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val errors = mutableListOf<String>()
        val block = ShortArray(5120) { it.toShort() }
        try {
            LivePcmQueue(1, { errors.add(it) }) {
                entered.countDown()
                resume.await()
            }.use { live ->
                try {
                    WavFileWriter(file).use { wav ->
                        repeat(20) {
                            wav.write(block)
                            live.offer(block, block.size)
                            if (it == 0) assertTrue(entered.await(2, TimeUnit.SECONDS))
                        }
                    }
                    assertEquals(1, errors.size)
                    assertTrue(errors.single().contains("не успевает"))
                    val pcm = WavParser.parse(file.readBytes()).first
                    assertArrayEquals(FloatArray(20 * block.size) { block[it % block.size] / 32768f }, pcm, 0f)
                } finally {
                    resume.countDown()
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test(timeout = 5000)
    fun failedRecognizerStopsOnlyLiveUpdates() {
        val failed = CountDownLatch(1)
        var calls = 0
        LivePcmQueue(onFailure = { failed.countDown() }) {
            calls++
            error("TinyASR")
        }.use { live ->
            live.offer(ShortArray(5120), 5120)
            assertTrue(failed.await(2, TimeUnit.SECONDS))
            live.offer(ShortArray(5120), 5120)
        }
        assertEquals(1, calls)
    }
}
