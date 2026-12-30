package com.frozen12.transcriber.recorder

import java.util.concurrent.ArrayBlockingQueue
import kotlin.concurrent.thread

/**
 * Один писатель (микрофон), один читатель (TinyASR). Кольцевой буфер на 3,2 с.
 * При перегрузке останавливаем только предварительную расшифровку: нельзя
 * задерживать запись или склеивать фрагменты речи через пропущенный участок.
 */
internal class LivePcmQueue(
    capacity: Int = 10,
    private val onFailure: (String) -> Unit,
    private val push: (FloatArray) -> Unit,
) : AutoCloseable {
    // Последнее место зарезервировано для сигнала завершения.
    private val chunks = ArrayBlockingQueue<FloatArray>(capacity + 1)
    private val end = FloatArray(0)
    private var buffer = FloatArray(CHUNK)
    private var used = 0
    @Volatile private var failed = false

    private val worker = thread(name = "TranscriberLiveASR") {
        try {
            while (true) {
                val chunk = chunks.take()
                if (chunk === end) break
                push(chunk)
            }
            if (!failed && used > 0) push(buffer.copyOf(used))
        } catch (e: Exception) {
            fail("Ошибка живой расшифровки. Запись продолжается.")
        }
    }

    /** Копирует данные до возврата: AudioRecord переиспользует массив на следующем чтении. */
    fun offer(pcm: ShortArray, count: Int) {
        if (failed) return
        for (i in 0 until count) {
            buffer[used++] = pcm[i] / 32768f
            if (used == CHUNK) {
                if (chunks.remainingCapacity() <= 1 || !chunks.offer(buffer)) {
                    fail("Живая расшифровка не успевает и отключена. Запись продолжается.")
                    return
                }
                buffer = FloatArray(CHUNK)
                used = 0
            }
        }
    }

    @Synchronized
    private fun fail(message: String) {
        if (failed) return
        failed = true
        chunks.clear()
        chunks.offer(end)
        onFailure(message)
    }

    /** Вызывается после остановки микрофона, до finish/free нативной сессии. */
    override fun close() {
        if (!failed) chunks.offer(end)
        worker.join()
    }

    private companion object {
        const val CHUNK = 5120 // 320 мс при 16 кГц
    }
}
