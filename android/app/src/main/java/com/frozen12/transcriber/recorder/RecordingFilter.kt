package com.frozen12.transcriber.recorder

import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor

internal interface RecordingFilter : AutoCloseable {
    val enabled: Boolean
    fun enable(): Boolean
}

internal class AndroidNoiseFilter private constructor(private val effect: NoiseSuppressor) : RecordingFilter {
    override val enabled: Boolean get() = effect.enabled
    override fun enable() = effect.setEnabled(true) == AudioEffect.SUCCESS
    override fun close() = effect.release()

    companion object {
        val available: Boolean
            get() = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)

        fun attach(sessionId: Int): AndroidNoiseFilter? {
            if (sessionId <= 0 || !available) return null
            return NoiseSuppressor.create(sessionId)?.let { AndroidNoiseFilter(it) }
        }
    }
}

/**
 * Фильтр необязателен. Проверяем его состояние после запуска микрофона.
 * При отказе фильтра освобождаем его и запускаем обычную запись, если она ещё не идёт.
 * Ошибку запуска без фильтра передаём вызывающему коду.
 */
internal fun startCapture(
    createFilter: () -> RecordingFilter?,
    startMicrophone: () -> Unit,
): RecordingFilter? {
    val filter = runCatching { createFilter() }.getOrNull()
    if (filter != null) {
        var started = false
        val active = runCatching {
            if (!filter.enabled && !filter.enable()) return@runCatching false
            startMicrophone()
            started = true
            filter.enabled
        }.getOrDefault(false)
        if (active) return filter
        runCatching { filter.close() }
        if (started) return null
    }
    startMicrophone()
    return null
}
