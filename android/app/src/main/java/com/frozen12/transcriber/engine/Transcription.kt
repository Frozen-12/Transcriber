package com.frozen12.transcriber.engine

/** Фраза распознавания: границы в секундах от начала записи и текст. */
data class Segment(val start: Double, val end: Double, val text: String)

/** Модели распознавания (как в настольной версии). */
enum class TranscriberModel(val title: String, val subtitle: String) {
    GIGAAM("GigaAM-v4", "лучшая для русского языка · процессор · ~240 МБ"),
    TINYASR("TinyASR", "лёгкая · процессор · ~45 МБ · ru / en / uk");

    val id: String get() = name
}
