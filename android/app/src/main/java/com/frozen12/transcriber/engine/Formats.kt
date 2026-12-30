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

    fun speakerLabel(spk: Int?, call: Boolean = false): String = when {
        spk == null -> ""
        call && spk == 0 -> "Я"
        call && spk == 1 -> "Собеседник"
        else -> "Участник ${spk + 1}"
    }

    private fun normText(t: String): String = t.trim().replace(Regex("\\s+"), " ")

    /**
     * Обычный текст. Без участников — фразы через пробел (как раньше).
     * С участниками — подряд идущие фразы одного участника склеиваются в строку
     * «Участник N: …» (как в настольной версии).
     */
    fun plainText(segments: List<Segment>, call: Boolean = false): String {
        if (segments.none { it.speaker != null }) {
            return segments.joinToString(" ") { it.text }.trim()
        }
        val lines = ArrayList<String>()
        var curSpk: Int? = null
        var curSet = false
        val cur = StringBuilder()
        fun flush() {
            if (cur.isNotEmpty()) {
                val pref = if (curSpk != null) speakerLabel(curSpk, call) + ": " else ""
                lines.add(pref + cur.toString())
                cur.setLength(0)
            }
        }
        for (s in segments) {
            val t = normText(s.text)
            if (t.isEmpty()) continue
            if (!curSet || s.speaker != curSpk) {
                flush()
                curSpk = s.speaker
                curSet = true
            }
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(t)
        }
        flush()
        return lines.joinToString("\n")
    }

    fun structuredText(segments: List<Segment>, call: Boolean = false): String =
        segments.mapNotNull { s ->
            val t = normText(s.text)
            if (t.isEmpty()) null
            else {
                val pref = if (s.speaker != null) speakerLabel(s.speaker, call) + ": " else ""
                "[${fmtDur(s.start)} – ${fmtDur(s.end)}] $pref$t"
            }
        }.joinToString("\n") + "\n"

    fun srt(segments: List<Segment>, call: Boolean = false): String {
        val sb = StringBuilder()
        var idx = 0
        for (s in segments) {
            val t = normText(s.text)
            if (t.isEmpty()) continue
            idx++
            if (idx > 1) sb.append('\n')
            sb.append(idx).append('\n')
            sb.append(srtTs(s.start)).append(" --> ").append(srtTs(s.end)).append('\n')
            if (s.speaker != null) sb.append(speakerLabel(s.speaker, call)).append(": ")
            sb.append(t).append('\n')
        }
        return sb.toString()
    }
}
