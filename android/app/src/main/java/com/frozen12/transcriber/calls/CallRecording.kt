package com.frozen12.transcriber.calls

import com.frozen12.transcriber.recorder.WavFileWriter
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

enum class CallMode(val label: String) {
    MANUAL("Вручную"), ALL("Все звонки"), INCOMING("Входящие"), OUTGOING("Исходящие")
}

/** Shizuku starts a UserService slowly on some OEM builds; never cancel a live attempt too early. */
object CallConnection {
    const val MAX_ATTEMPTS = 3
    const val TIMEOUT_MS = 20_000L
    fun canRetry(completedRetries: Int) = completedRetries + 1 < MAX_ATTEMPTS
    fun retryDelayMs(nextRetry: Int) = 2_500L * nextRetry.coerceAtLeast(1)
}

/** OFFHOOK includes outgoing dialling. Ignore repeat callbacks and call waiting. */
class CallGate(private val mode: CallMode) {
    var active = false
        private set
    var incoming = false
        private set
    var directionKnown = false
        private set
    private var ringing = false
    private var observed = false

    fun ring() { if (!active) ringing = true; observed = true }
    fun idle() { active = false; ringing = false; observed = true }
    fun offHook(): Boolean {
        if (active) return false
        // The first callback may report a conversation that was already underway.
        directionKnown = observed
        observed = true
        incoming = ringing
        active = true
        return when (mode) {
            CallMode.ALL -> true
            CallMode.MANUAL -> false
            CallMode.INCOMING -> incoming
            CallMode.OUTGOING -> directionKnown && !incoming
        }
    }
}

/** Incomplete WAVs stay out of the list. Never publish an empty or digitally silent call. */
class CallRecording(dir: File, incoming: Boolean?, private val channels: Int) : AutoCloseable {
    private val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss-SSS"))
    private val prefix = when (incoming) { true -> "Входящий"; false -> "Исходящий"; null -> "Звонок" }
    private val file = File(dir, "$prefix $stamp.wav")
    private val part = File(dir, "${file.name}.part")
    private val writer = WavFileWriter(part, channels = channels)
    private var signal = 0
    val oneSided get() = channels == 2 && signal in 1..2

    fun write(pcm: ByteArray) {
        writer.writePcm16(pcm)
        if (signal == (1 shl channels) - 1) return
        for (i in pcm.indices step 2) {
            val sample = (pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)
            if (sample !in -8..8) signal = signal or (1 shl ((i / 2) % channels))
        }
    }

    fun publish(): File {
        writer.close()
        check(signal != 0 && writer.samplesWritten >= channels * 1600) {
            "Нет звука звонка. Проверьте другой режим каналов и поддержку на телефоне."
        }
        check(!file.exists() && part.renameTo(file)) { "Не удалось сохранить звонок" }
        return file
    }

    override fun close() {
        try { writer.close() } finally { part.delete() }
    }
}
