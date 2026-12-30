package com.frozen12.transcriber.monitor

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Папка, доступ к которой пользователь разрешил через системный выбор папок Android (SAF). */
data class WatchedFolder(
    val uri: String,
    val name: String,
    val location: String = "",
    val addedAt: Long = 0L,
)

/** Поддерживаемый аудио- или видеофайл, найденный в выбранной папке (включая вложенные). */
data class WatchedFile(
    val uri: String,
    val name: String,
    val folderUri: String,
    val folderName: String,
    val modifiedMs: Long,
    val sizeBytes: Long,
    val mime: String? = null,
    /** Один и тот же документ не должен дублироваться при пересечении выбранных папок. */
    val documentKey: String = uri,
)

/** Итог одного прохода по папке. Ошибка в одной папке не мешает остальным. */
data class FolderScan(
    val folder: WatchedFolder,
    val files: List<WatchedFile> = emptyList(),
    val error: String? = null,
    val truncated: Boolean = false,
)

object WatchedFiles {
    const val MAX_FOLDERS = 20
    const val MAX_FILES_PER_FOLDER = 200
    const val MAX_TOTAL_FILES = 300
    private val recentFirst = compareByDescending<WatchedFile> { if (it.modifiedMs > 0) it.modifiedMs else Long.MIN_VALUE }
        .thenBy { it.name.lowercase() }
        .thenBy { it.uri }

    fun recentOrder(files: List<WatchedFile>): List<WatchedFile> = files.sortedWith(recentFirst)

    /** Объединить результаты сканирования: без дублей документов, сначала последние изменения. */
    fun merge(scans: List<FolderScan>, limit: Int = MAX_TOTAL_FILES): List<WatchedFile> {
        val seen = HashSet<String>()
        val merged = ArrayList<WatchedFile>()
        for (scan in scans) {
            for (file in scan.files) {
                if (seen.add(file.documentKey)) merged.add(file)
            }
        }
        return merged.sortedWith(recentFirst).take(limit.coerceAtLeast(0))
    }
}

/** Хранение списка выбранных папок в JSON в приватной папке приложения. */
object WatchedFoldersStore {
    fun load(file: File): List<WatchedFolder> {
        if (!file.isFile) return emptyList()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            (0 until arr.length()).mapNotNull { fromJson(arr.optJSONObject(it)) }.distinctBy { it.uri }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(file: File, folders: List<WatchedFolder>) {
        file.parentFile?.mkdirs()
        val arr = JSONArray()
        folders.forEach { arr.put(toJson(it)) }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun toJson(folder: WatchedFolder): JSONObject = JSONObject().apply {
        put("uri", folder.uri)
        put("name", folder.name)
        put("location", folder.location)
        put("addedAt", folder.addedAt)
    }

    private fun fromJson(o: JSONObject?): WatchedFolder? {
        if (o == null) return null
        val uri = o.optString("uri").takeIf { it.isNotBlank() } ?: return null
        val name = o.optString("name").takeIf { it.isNotBlank() } ?: return null
        return WatchedFolder(uri, name, o.optString("location"), o.optLong("addedAt", 0L))
    }
}
