package com.frozen12.transcriber.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Разбор WAV (RIFF PCM: 8/16/24/32 бит, float32, несколько каналов) в моно float. */
object WavParser {
    fun looksLikeWav(head: ByteArray): Boolean =
        head.size >= 12 &&
            String(head, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(head, 8, 4, Charsets.US_ASCII) == "WAVE"

    /** Вернуть (моно float, частота дискретизации). */
    fun parse(bytes: ByteArray): Pair<FloatArray, Int> {
        if (!looksLikeWav(bytes)) throw RuntimeException("Не WAV-файл")
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var fmt = 0
        var channels = 1
        var rate = 16000
        var bits = 16
        var dataOff = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = bb.getInt(pos + 4)
            val off = pos + 8
            if (id == "fmt " && off + 16 <= bytes.size) {
                fmt = bb.getShort(off).toInt() and 0xFFFF
                channels = bb.getShort(off + 2).toInt() and 0xFFFF
                rate = bb.getInt(off + 4)
                bits = bb.getShort(off + 14).toInt() and 0xFFFF
                if (fmt == 0xFFFE && size >= 26 && off + 26 <= bytes.size) {
                    fmt = bb.getShort(off + 24).toInt() and 0xFFFF
                }
            } else if (id == "data") {
                dataOff = off
                dataLen = if (size < 0) bytes.size - off else minOf(size, bytes.size - off)
                break
            }
            if (size < 0) break
            pos = off + size + (size and 1)
        }
        if (dataOff < 0 || channels <= 0 || channels > 16 || rate <= 0) {
            throw RuntimeException("Не удалось разобрать WAV")
        }
        val bytesPer = bits / 8
        if (bytesPer <= 0) throw RuntimeException("Неподдерживаемый WAV: $bits бит")
        val frameBytes = bytesPer * channels
        val frames = dataLen / frameBytes
        val out = FloatArray(frames)
        for (i in 0 until frames) {
            var sum = 0f
            for (ch in 0 until channels) {
                val o = dataOff + i * frameBytes + ch * bytesPer
                val v: Float = when {
                    fmt == 1 && bits == 16 -> bb.getShort(o) / 32768f
                    fmt == 1 && bits == 24 -> {
                        val lo = bb.get(o).toInt() and 0xFF
                        val mid = bb.get(o + 1).toInt() and 0xFF
                        val hi = bb.get(o + 2).toInt()
                        ((hi shl 16) or (mid shl 8) or lo) / 8388608f
                    }
                    fmt == 1 && bits == 32 -> bb.getInt(o) / 2147483648f
                    fmt == 1 && bits == 8 -> ((bb.get(o).toInt() and 0xFF) - 128) / 128f
                    fmt == 3 && bits == 32 -> bb.getFloat(o)
                    else -> throw RuntimeException("Неподдерживаемый WAV: формат $fmt, $bits бит")
                }
                sum += v
            }
            out[i] = sum / channels
        }
        return out to rate
    }
}
