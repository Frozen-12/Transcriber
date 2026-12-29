package com.frozen12.transcriber

import com.frozen12.transcriber.audio.PcmUtils
import com.frozen12.transcriber.audio.StreamingResampler16k
import com.frozen12.transcriber.audio.WavParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioUtilsTest {

    private fun sine(rate: Int, freq: Double, seconds: Double): FloatArray {
        val n = (rate * seconds).toInt()
        return FloatArray(n) { (0.5 * sin(2 * PI * freq * it / rate)).toFloat() }
    }

    private fun rms(a: FloatArray): Double = kotlin.math.sqrt(a.sumOf { (it * it).toDouble() } / a.size.coerceAtLeast(1))

    private fun freqByZeroCrossings(a: FloatArray, rate: Int): Double {
        var crossings = 0
        for (i in 1 until a.size) if (a[i - 1] <= 0f && a[i] > 0f) crossings++
        return crossings / (a.size.toDouble() / rate)
    }

    @Test
    fun resample48kBox() {
        val src = sine(48000, 440.0, 1.0)
        val out = PcmUtils.resampleTo16k(src, 48000)
        assertEquals(16000, out.size)
        assertEquals(440.0, freqByZeroCrossings(out, 16000), 2.0)
        // амплитуда сохраняется (синус на 440 Гц не страдает от усреднения по 3 отсчётам)
        assertTrue("rms=${rms(out)}", abs(rms(out) - 0.5 / kotlin.math.sqrt(2.0)) < 0.05)
    }

    @Test
    fun resample44kSinc() {
        val src = sine(44100, 1000.0, 1.0)
        val out = PcmUtils.resampleTo16k(src, 44100)
        assertEquals((44100L * 16000 / 44100).toInt(), out.size)
        assertEquals(1000.0, freqByZeroCrossings(out, 16000), 4.0)
        assertTrue("rms=${rms(out)}", abs(rms(out) - 0.5 / kotlin.math.sqrt(2.0)) < 0.05)
    }

    @Test
    fun streamingResamplerMatchesOffline() {
        val src = sine(44100, 700.0, 0.5)
        val r = StreamingResampler16k(44100)
        val parts = ArrayList<FloatArray>()
        var pos = 0
        val chunk = 1234
        while (pos < src.size) {
            val n = minOf(chunk, src.size - pos)
            parts.add(r.feed(src.copyOfRange(pos, pos + n)))
            pos += n
        }
        parts.add(r.finish())
        val streamed = parts.reduce { a, b -> a + b }
        val offline = PcmUtils.resampleTo16k(src, 44100)
        assertEquals(offline.size, streamed.size)
        var maxDiff = 0f
        for (i in offline.indices) maxDiff = maxOf(maxDiff, abs(offline[i] - streamed[i]))
        assertTrue("maxDiff=$maxDiff", maxDiff < 1e-4f)
    }

    @Test
    fun wavParseStereo16() {
        val rate = 48000
        val frames = 480
        val pcm = ByteArray(frames * 4)
        val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            bb.putShort((16384).toShort())   // L = +0.5
            bb.putShort((-16384).toShort())  // R = -0.5
        }
        val out = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        out.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate * 4).putShort(4).putShort(16)
        out.put("data".toByteArray()).putInt(pcm.size).put(pcm)
        val bytes = out.array()
        assertTrue(WavParser.looksLikeWav(bytes.copyOf(12)))
        val (mono, r) = WavParser.parse(bytes)
        assertEquals(rate, r)
        assertEquals(frames, mono.size)
        // (0.5 + -0.5) / 2 = 0 — каналы взаимно гасятся
        assertEquals(0f, mono[0], 1e-4f)
    }

    @Test
    fun formatsSrtEdge() {
        assertEquals("0:00", com.frozen12.transcriber.engine.Formats.fmtDur(0.0))
        assertEquals("01:00:00,000", com.frozen12.transcriber.engine.Formats.srtTs(3600.0))
    }
}
