package com.frozen12.transcriber.audio

/** Единые правила для аудио- и видеофайлов: импорт, выбор папок и отправка в очередь. */
object MediaTypes {
    val MIME_EXT = mapOf(
        "audio/mp4" to ".m4a", "audio/x-m4a" to ".m4a", "audio/mp4a-latm" to ".m4a",
        "video/mp4" to ".mp4", "audio/mpeg" to ".mp3", "audio/mp3" to ".mp3",
        "audio/wav" to ".wav", "audio/x-wav" to ".wav", "audio/wave" to ".wav",
        "audio/flac" to ".flac", "audio/x-flac" to ".flac", "audio/ogg" to ".ogg",
        "audio/opus" to ".opus", "audio/webm" to ".webm", "video/webm" to ".webm",
        "audio/aac" to ".aac", "audio/x-aac" to ".aac", "audio/3gpp" to ".3gp",
        "video/3gpp" to ".3gp", "video/x-matroska" to ".mkv", "audio/x-matroska" to ".mka",
        "video/quicktime" to ".mov", "audio/amr" to ".amr", "video/x-msvideo" to ".avi",
        "video/x-ms-wmv" to ".wmv", "video/mpeg" to ".mpg", "audio/x-ms-wma" to ".wma",
        "audio/aiff" to ".aiff", "audio/x-aiff" to ".aiff",
    )

    val MEDIA_EXT = setOf(
        ".mp3", ".mp2", ".wav", ".m4a", ".m4b", ".aac", ".flac", ".ogg", ".opus", ".wma",
        ".aiff", ".aif", ".caf", ".amr", ".ac3", ".mka", ".wv", ".ape",
        ".mp4", ".m4v", ".mkv", ".avi", ".mov", ".webm", ".wmv", ".asf", ".flv", ".f4v",
        ".mpg", ".mpeg", ".mpe", ".m2v", ".ts", ".mts", ".m2ts", ".m2t", ".3gp", ".3g2",
        ".vob", ".ogv", ".rm", ".rmvb", ".divx", ".dv", ".mxf",
    )

    /**
     * Имя, которое можно передать в аудиодекодер, или null для неподдерживаемого файла.
     * Для документа без расширения расширение берётся по MIME-типу, если оно известно.
     */
    fun normalizeName(rawName: String?, mime: String?): String? {
        val name = rawName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val dot = name.lastIndexOf('.')
        if (dot >= 0) return name.takeIf { name.substring(dot).lowercase() in MEDIA_EXT }
        val key = mime?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return MIME_EXT[key]?.let { name + it }
    }
}
