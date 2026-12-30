package com.frozen12.transcriber.recorder

import java.io.File
import java.io.RandomAccessFile

/**
 * Потоковая запись WAV (PCM 16 бит, моно или стерео): заголовок дописывается в конце.
 * Формат совместим с [com.frozen12.transcriber.audio.WavParser] и настольной версией.
 */
class WavFileWriter(private val file: File, private val sampleRate: Int = 16000, private val channels: Int = 1) : AutoCloseable {
    private val raf = RandomAccessFile(file, "rw")
    private var dataBytes = 0L
    private var closed = false
    private var bytes = ByteArray(3200)

    init {
        raf.setLength(0)
        writeHeader(0)
    }

    private fun writeHeader(dataSize: Long) {
        raf.seek(0)
        val byteRate = sampleRate * 2 * channels
        raf.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeIntLe((36 + dataSize).toInt())
        raf.write("WAVE".toByteArray(Charsets.US_ASCII))
        raf.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeIntLe(16)
        writeShortLe(1) // PCM
        writeShortLe(channels)
        writeIntLe(sampleRate)
        writeIntLe(byteRate)
        writeShortLe(2 * channels) // block align
        writeShortLe(16)
        raf.write("data".toByteArray(Charsets.US_ASCII))
        writeIntLe(dataSize.toInt())
    }

    private fun writeIntLe(v: Int) {
        raf.write(v and 0xFF)
        raf.write((v shr 8) and 0xFF)
        raf.write((v shr 16) and 0xFF)
        raf.write((v shr 24) and 0xFF)
    }

    private fun writeShortLe(v: Int) {
        raf.write(v and 0xFF)
        raf.write((v shr 8) and 0xFF)
    }

    /** Прямой путь из AudioRecord: сохраняем PCM16 без повторного округления. */
    fun write(samples: ShortArray, count: Int = samples.size) {
        if (closed || count <= 0) return
        if (bytes.size < count * 2) bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            val v = samples[i].toInt()
            bytes[i * 2] = v.toByte()
            bytes[i * 2 + 1] = (v shr 8).toByte()
        }
        raf.write(bytes, 0, count * 2)
        dataBytes += count * 2L
    }

    fun write(samples: FloatArray, count: Int = samples.size) {
        if (closed || count <= 0) return
        write(ShortArray(count) { (samples[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() })
    }

    fun writePcm16(pcm: ByteArray) {
        check(!closed && pcm.size % (channels * 2) == 0)
        raf.write(pcm)
        dataBytes += pcm.size
    }

    /** Сколько сэмплов уже записано. */
    val samplesWritten: Long get() = dataBytes / 2

    override fun close() {
        if (closed) return
        closed = true
        try {
            writeHeader(dataBytes)
        } finally {
            raf.close()
        }
    }
}
