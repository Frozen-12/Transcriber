package com.frozen12.transcriber.engine

import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/** Аудиозапись из медиатеки устройства (диктофон, голосовые заметки и т.п.). */
data class DeviceRecording(
    val id: Long,
    val uri: Uri,
    val name: String,
    val durationSec: Double?,
    val dateAddedSec: Long,
    val folder: String,
)

object DeviceRecordings {
    private val RECORDING_HINT = Regex("record|recordings|recorder|voice|запис|диктофон", RegexOption.IGNORE_CASE)

    /**
     * Последние аудиозаписи из медиатеки: если есть записи из папок диктофона
     * (Recordings, Voice Recorder, «Записи» и т.п.) — только они, иначе все аудио.
     */
    fun list(ctx: Context, limit: Int = 300): List<DeviceRecording> {
        val cols = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.RELATIVE_PATH,
        )
        val out = ArrayList<DeviceRecording>()
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, null, null,
            "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val dateCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val relCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.RELATIVE_PATH)
            while (c.moveToNext() && out.size < limit) {
                val id = c.getLong(idCol)
                val name = c.getString(nameCol) ?: continue
                val dur = if (c.isNull(durCol)) null else c.getLong(durCol) / 1000.0
                val date = if (c.isNull(dateCol)) 0L else c.getLong(dateCol)
                val rel = c.getString(relCol) ?: ""
                val uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                out.add(DeviceRecording(id, uri, name, dur, date, rel.trimEnd('/')))
            }
        }
        val rec = out.filter {
            RECORDING_HINT.containsMatchIn(it.folder) || RECORDING_HINT.containsMatchIn(it.name)
        }
        return if (rec.isNotEmpty()) rec else out
    }
}
