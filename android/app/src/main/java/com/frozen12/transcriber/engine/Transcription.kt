package com.frozen12.transcriber.engine

/** Фраза распознавания: границы в секундах от начала записи, текст и участник (0 → «Участник 1»). */
data class Segment(val start: Double, val end: Double, val text: String, val speaker: Int? = null)

/** Модели распознавания (как в настольной версии). */
enum class TranscriberModel(val title: String, val subtitle: String) {
    GIGAAM("GigaAM-v4", "лучшая для русского языка · процессор · ~240 МБ"),
    TINYASR("TinyASR", "лёгкая · процессор · ~45 МБ · ru/en/uk"),
    WHISPER_TINY("Whisper tiny", "whisper.cpp · процессор · ~32 МБ · 99 языков"),
    WHISPER_BASE("Whisper base", "whisper.cpp · процессор · ~60 МБ · 99 языков"),
    WHISPER_SMALL("Whisper small", "whisper.cpp · процессор · ~190 МБ · 99 языков"),
    WHISPER_TURBO(
        "Whisper large-v3-turbo",
        "whisper.cpp · процессор · ~574 МБ · лучшее качество Whisper",
    );

    val isWhisper: Boolean
        get() = this == WHISPER_TINY || this == WHISPER_BASE || this == WHISPER_SMALL || this == WHISPER_TURBO

    val id: String get() = name
}
