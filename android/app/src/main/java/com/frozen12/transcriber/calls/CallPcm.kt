package com.frozen12.transcriber.calls

import com.frozen12.transcriber.engine.Segment
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Only for the fixed 44-byte PCM16 header written by WavFileWriter in recordings/calls. */
class CallPcm(private val file: File) {
    val channels: Int
    val frames: Int
    init {
        val header = ByteArray(44)
        file.inputStream().use { java.io.DataInputStream(it).readFully(header) }
        val wav = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        channels = wav.getShort(22).toInt()
        val size = wav.getInt(40)
        require(channels in 1..2 && wav.getInt(24) == 16000 && wav.getShort(34).toInt() == 16 &&
            size > 0 && size + 44L == file.length()) { "Повреждён WAV звонка" }
        frames = size / (2 * channels)
    }

    fun read(start: Int, count: Int, channel: Int? = null): FloatArray {
        val out = FloatArray(count)
        val buf = ByteArray(16384)
        val samples = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        RandomAccessFile(file, "r").use { input ->
            input.seek(44L + start * channels * 2L)
            var pos = 0
            while (pos < count) {
                val n = minOf(count - pos, samples.capacity() / channels)
                input.readFully(buf, 0, n * channels * 2)
                for (i in 0 until n) {
                    out[pos++] = if (channel == null && channels == 2)
                        (samples[i * 2] + samples[i * 2 + 1]) / 65536f
                    else samples[i * channels + (channel ?: 0)] / 32768f
                }
            }
        }
        return out
    }

    /** Bound peak memory and keep a shared timeline even when both people speak at once. */
    fun recognizeStereo(
        progress: (Float) -> Unit,
        recognize: (FloatArray, (Float) -> Unit) -> List<Segment>,
    ): List<Segment> {
        require(channels == 2)
        val result = mutableListOf<Segment>()
        for (channel in 0..1) {
            var start = 0
            while (start < frames) {
                progress((channel + start.toFloat() / frames) / 2)
                val chunk = read(start, minOf(180 * 16000, frames - start), channel)
                // Prefer a quiet 100 ms interval near the end of long chunks.
                val end = if (start + chunk.size == frames) chunk.size else
                    (chunk.size - 5 * 16000 until chunk.size step 1600).minBy { i ->
                        (i until i + 1600).sumOf { j -> kotlin.math.abs(chunk[j].toDouble()) }
                    } + 800
                val pcm = if (end == chunk.size) chunk else chunk.copyOf(end)
                if (pcm.size >= 1600 && pcm.any { kotlin.math.abs(it) > 8f / 32768 }) {
                    val offset = start / 16000.0
                    val parts = recognize(pcm) { p -> progress((channel + (start + p * end) / frames) / 2) }
                    result += parts.map { it.copy(start = it.start + offset, end = it.end + offset, speaker = channel) }
                }
                start += end
            }
        }
        progress(1f)
        return result.sortedBy { it.start }
    }
}
