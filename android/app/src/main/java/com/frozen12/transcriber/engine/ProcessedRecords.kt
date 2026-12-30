package com.frozen12.transcriber.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Обработанная запись, которая хранится в приложении до удаления пользователем.
 * В отличие от элемента очереди, переживает перезапуск приложения и очистку очереди.
 */
data class ProcessedRecord(
    val id: String,
    /** URI исходника (файл записи диктофона или выбранный документ). */
    val sourceKey: String,
    /** Путь к WAV записи диктофона (для проверки существования исходника). */
    val sourcePath: String? = null,
    val name: String,
    val topic: String? = null,
    val durationSec: Double? = null,
    val realSec: Double? = null,
    val processedAt: Long = 0L,
    val resultText: String? = null,
    val aiText: String? = null,
    val aiError: String? = null,
    val txtFile: String? = null,
    val aiFile: String? = null,
    val srtFile: String? = null,
    val srtText: String? = null,
    val isRecording: Boolean = false,
) {
    /** Название карточки: тема встречи из саммари, иначе имя файла без расширения. */
    fun displayTitle(): String =
        topic?.takeIf { it.isNotBlank() } ?: name.substringBeforeLast('.', name).trim().ifEmpty { name }

    fun hasAi(): Boolean = !aiText.isNullOrBlank()

    /** Базовое имя результатов (с темой встречи, если она есть). */
    fun resultBaseName(): String {
        val stem = name.substringBeforeLast('.', name)
        return if (topic.isNullOrBlank()) stem else "$stem — $topic"
    }

    /** Краткая выжимка о встрече — из саммари, а если его нет, из расшифровки. */
    fun meetingSummary(maxLen: Int = 180): String =
        excerptFrom(aiText?.takeIf { it.isNotBlank() } ?: resultText.orEmpty(), maxLen)
}

private val topicPrefixRe = Regex("^[*#>_`\\s]*тема(?:\\s+встречи)?[*_`\\s]*[:\\-—]", RegexOption.IGNORE_CASE)
private val lineDecorationRe = Regex("^[#*_`>•\\-]+\\s*", RegexOption.MULTILINE)
private val spacesRe = Regex("\\s+")
private val timestampPrefixRe = Regex(
    "^\\[(?:\\d+:)?\\d{1,2}:\\d{2}(?:\\s*[–—-]\\s*(?:\\d+:)?\\d{1,2}:\\d{2})?\\]\\s*",
    RegexOption.MULTILINE,
)

/** Текст расшифровки для саммари: без временных меток, но с разметкой участников. */
internal fun summaryTextFromTranscript(raw: String?): String =
    raw.orEmpty().replace(timestampPrefixRe, "").trim()

/** Убирает строку «Тема: …», служебные маркеры и лишние пробелы, обрезает по границе слова. */
internal fun excerptFrom(raw: String, maxLen: Int = 180): String {
    var lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isNotEmpty() && topicPrefixRe.containsMatchIn(lines.first())) {
        lines = lines.drop(1)
    }
    val text = lines.joinToString(" ")
        .replace(lineDecorationRe, "")
        .replace(spacesRe, " ")
        .trim()
    if (text.length <= maxLen) return text
    val head = text.take(maxLen)
    val cut = head.substringBeforeLast(' ', head)
    return cut.trimEnd(' ', ',', '.', ';', ':', '—', '-') + "…"
}

/** Хранение обработанных записей в JSON-файле в приватной папке приложения. */
object ProcessedStore {
    fun load(file: File): List<ProcessedRecord> {
        if (!file.isFile) return emptyList()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            (0 until arr.length())
                .mapNotNull { i -> fromJson(arr.optJSONObject(i)) }
                .sortedByDescending { it.processedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(file: File, records: List<ProcessedRecord>) {
        file.parentFile?.mkdirs()
        val arr = JSONArray()
        records.forEach { arr.put(toJson(it)) }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
    }

    internal fun toJson(r: ProcessedRecord): JSONObject = JSONObject().apply {
        put("id", r.id)
        put("sourceKey", r.sourceKey)
        put("sourcePath", r.sourcePath ?: JSONObject.NULL)
        put("name", r.name)
        put("topic", r.topic ?: JSONObject.NULL)
        put("durationSec", r.durationSec ?: JSONObject.NULL)
        put("realSec", r.realSec ?: JSONObject.NULL)
        put("processedAt", r.processedAt)
        put("resultText", r.resultText ?: JSONObject.NULL)
        put("aiText", r.aiText ?: JSONObject.NULL)
        put("aiError", r.aiError ?: JSONObject.NULL)
        put("txtFile", r.txtFile ?: JSONObject.NULL)
        put("aiFile", r.aiFile ?: JSONObject.NULL)
        put("srtFile", r.srtFile ?: JSONObject.NULL)
        put("srtText", r.srtText ?: JSONObject.NULL)
        put("isRecording", r.isRecording)
    }

    internal fun fromJson(o: JSONObject?): ProcessedRecord? {
        if (o == null) return null
        val id = text(o, "id")?.takeIf { it.isNotBlank() } ?: return null
        val sourceKey = text(o, "sourceKey") ?: return null
        val name = text(o, "name")?.takeIf { it.isNotBlank() } ?: return null
        return ProcessedRecord(
            id = id,
            sourceKey = sourceKey,
            sourcePath = text(o, "sourcePath"),
            name = name,
            topic = text(o, "topic"),
            durationSec = number(o, "durationSec"),
            realSec = number(o, "realSec"),
            processedAt = o.optLong("processedAt", 0L),
            resultText = text(o, "resultText"),
            aiText = text(o, "aiText"),
            aiError = text(o, "aiError"),
            txtFile = text(o, "txtFile"),
            aiFile = text(o, "aiFile"),
            srtFile = text(o, "srtFile"),
            srtText = text(o, "srtText"),
            isRecording = o.optBoolean("isRecording", false),
        )
    }

    private fun text(o: JSONObject, key: String): String? =
        if (o.has(key) && !o.isNull(key)) o.optString(key).takeIf { it.isNotEmpty() } else null

    private fun number(o: JSONObject, key: String): Double? {
        if (!o.has(key) || o.isNull(key)) return null
        val d = o.optDouble(key, Double.NaN)
        return if (d.isFinite()) d else null
    }
}
