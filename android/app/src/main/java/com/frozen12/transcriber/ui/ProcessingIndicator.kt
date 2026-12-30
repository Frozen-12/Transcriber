package com.frozen12.transcriber.ui

import kotlin.math.roundToInt

/** Что показать в нижней панели во время обработки: подпись этапа и прогресс (null — анимированный). */
data class ProcessingIndicator(val label: String, val progress: Float?)

/**
 * Подпись и прогресс для нижней панели «Файлов».
 * Пока модель загружается, файл декодируется или идёт первый сегмент распознавания,
 * прогресс ещё не приходит — показываем этап и неопределённый (анимированный) индикатор.
 */
internal fun processingIndicator(
    busy: Boolean,
    downloadProgress: Float?,
    stage: String?,
    modelTitle: String,
    activeProgress: Float?,
): ProcessingIndicator? {
    if (!busy) return null
    if (downloadProgress != null) {
        val p = downloadProgress.coerceIn(0f, 1f)
        return ProcessingIndicator("Скачивание модели · ${(p * 100).roundToInt()}%", p)
    }
    val name = stage?.takeIf { it.isNotBlank() } ?: "Подготовка модели"
    if (activeProgress == null) {
        val label = if (name == "Подготовка модели") "Подготовка модели · $modelTitle…" else "$name…"
        return ProcessingIndicator(label, null)
    }
    if (name == "ИИ-саммари") return ProcessingIndicator("ИИ-саммари…", null)
    if (activeProgress <= 0f) return ProcessingIndicator("$name…", null)
    val p = activeProgress.coerceIn(0f, 1f)
    return ProcessingIndicator("$name · ${(p * 100).roundToInt()}%", p)
}
