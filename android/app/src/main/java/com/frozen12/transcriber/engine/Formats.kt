package com.frozen12.transcriber.engine

import kotlin.math.roundToInt

/** Формирование результатов (.txt, структурированный .txt, .srt) — как в настольной версии. */
object Formats {

    /** «0:12» или «1:02:03» (как fmt_dur в transcriber.py). */
    fun fmtDur(sec: Double): String {
        var total = sec.roundToInt().coerceAtLeast(0)
        val s = total % 60; total /= 60
        val m = total % 60; total /= 60
        val h = total
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** «00:01:02,345» для .srt. */
    fun srtTs(t: Double): String {
        var ms = (t * 1000).roundToInt().coerceAtLeast(0)
        val msPart = ms % 1000; ms /= 1000
        val s = ms % 60; ms /= 60
        val m = ms % 60
        val h = ms / 60
        return "%02d:%02d:%02d,%03d".format(h, m, s, msPart)
    }

    fun plainText(segments: List<Segment>): String =
        segments.joinToString(" ") { it.text }.trim()

    fun structuredText(segments: List<Segment>): String =
        segments.joinToString("\n") { "[${fmtDur(it.start)} – ${fmtDur(it.end)}] ${it.text}" } + "\n"

    fun srt(segments: List<Segment>): String {
        val sb = StringBuilder()
        segments.forEachIndexed { i, s ->
            if (i > 0) sb.append('\n')
            sb.append(i + 1).append('\n')
            sb.append(srtTs(s.start)).append(" --> ").append(srtTs(s.end)).append('\n')
            sb.append(s.text).append('\n')
        }
        return sb.toString()
    }
}
