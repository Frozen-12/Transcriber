package com.frozen12.transcriber.recorder

import java.io.File
import java.io.RandomAccessFile

/** Запись диктофона или звонка в приватной папке приложения. */
data class LocalRecording(
    val file: File,
    val name: String,
    val durationSec: Double,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val isCall: Boolean = false,
)

object LocalRecordings {
    fun dir(filesDir: File): File = File(filesDir, "recordings")
    fun calls(dir: File): File = File(dir, "calls")

    fun list(dir: File): List<LocalRecording> {
        val files = listOf(dir, calls(dir)).flatMap { folder ->
            folder.listFiles { f -> f.isFile && f.name.endsWith(".wav", ignoreCase = true) }.orEmpty().toList()
        }
        return files.sortedByDescending { it.lastModified() }.map { f ->
            LocalRecording(f, f.name, wavDurationSec(f), f.length(), f.lastModified(), f.parentFile == calls(dir))
        }
    }

    /** Длительность WAV в секундах по заголовку (dataSize / byteRate); 0 при ошибке. */
    fun wavDurationSec(f: File): Double {
        return try {
            RandomAccessFile(f, "r").use { raf ->
                val len = raf.length()
                if (len < 44) return 0.0
                val hdr = ByteArray(44)
                raf.readFully(hdr)
                if (String(hdr, 0, 4, Charsets.US_ASCII) != "RIFF" || String(hdr, 8, 4, Charsets.US_ASCII) != "WAVE") {
                    return 0.0
                }
                var off = 12L
                while (off + 8 <= len) {
                    raf.seek(off)
                    val ch = ByteArray(8)
                    raf.readFully(ch)
                    val id = String(ch, 0, 4, Charsets.US_ASCII)
                    val size = leInt(ch, 4).toLong() and 0xFFFFFFFFL
                    if (id == "data") {
                        val byteRate = leInt(hdr, 28)
                        if (byteRate <= 0) return 0.0
                        val avail = (len - off - 8).coerceAtLeast(0L)
                        return size.coerceAtMost(avail) / byteRate.toDouble()
                    }
                    off += 8 + size + (size and 1L)
                }
                0.0
            }
        } catch (_: Exception) {
            0.0
        }
    }

    /** Безопасное имя файла без расширения: без запрещённых символов и лишних пробелов. */
    fun sanitizeStem(raw: String): String {
        var s = raw.trim()
        if (s.endsWith(".wav", ignoreCase = true)) s = s.substring(0, s.length - 4)
        s = s.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+"), " ")
        s = s.replace(Regex("\\s+"), " ").trim().trim('.')
        return s
    }

    private fun leInt(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)
}
