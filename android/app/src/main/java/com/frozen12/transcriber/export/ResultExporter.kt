package com.frozen12.transcriber.export

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

/** Сохранение результатов в «Загрузки/Transcriber» и отправка через «Поделиться». */
object ResultExporter {
    private const val FOLDER = "Transcriber"

    /** Сохранить файл в общую папку Загрузки; вернуть «Download/Transcriber/<имя>» или null при ошибке. */
    fun saveToDownloads(ctx: Context, name: String, mime: String, content: String): String? {
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            "Download/$FOLDER/$name"
        } catch (_: Exception) {
            null
        }
    }

    /** Скопировать готовый файл (например, запись с микрофона) в «Загрузки/Transcriber». */
    fun saveFileToDownloads(ctx: Context, name: String, mime: String, source: File): String? {
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    source.inputStream().use { input -> input.copyTo(out, 1 shl 16) }
                }
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            "Download/$FOLDER/$name"
        } catch (e: Exception) {
            android.util.Log.e("Transcriber", "save file to downloads failed", e)
            null
        }
    }

    /** Отправить текст файлом через системное меню «Поделиться». */
    fun shareText(ctx: Context, name: String, mime: String, content: String) {
        try {
            val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
            val f = File(dir, name)
            f.writeText(content, Charsets.UTF_8)
            shareUri(ctx, name, mime, FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f))
        } catch (e: Exception) {
            android.util.Log.e("Transcriber", "share failed", e)
        }
    }

    /** Переслать файл из выбранной папки, не раскрывая приватные пути. */
    fun shareDocument(ctx: Context, name: String, uri: Uri) {
        try {
            val mime = ctx.contentResolver.getType(uri) ?: "*/*"
            shareUri(ctx, name, mime, uri)
        } catch (e: Exception) {
            android.util.Log.w("Transcriber", "share document failed: ${e.message}")
        }
    }

    /** Переслать существующий файл (например, запись диктофона) через «Поделиться». */
    fun shareFile(ctx: Context, name: String, mime: String, file: File) {
        try {
            if (!file.isFile) return
            val uri: Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
            shareUri(ctx, name, mime, uri)
        } catch (e: Exception) {
            android.util.Log.e("Transcriber", "share file failed", e)
        }
    }

    private fun shareUri(ctx: Context, name: String, mime: String, uri: Uri) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, name)
            clipData = ClipData.newUri(ctx.contentResolver, name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(
            Intent.createChooser(send, "Поделиться").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun downloadSelection(): String =
        "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"

    private fun downloadArgs(name: String): Array<String> =
        arrayOf(name, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "%")

    /**
     * Переименовать копию файла в «Загрузки/Transcriber»: MediaStore не разрешает менять
     * DISPLAY_NAME у Download-коллекции, поэтому создаём новую копию из [source] и удаляем старую.
     */
    fun renameDownload(ctx: Context, oldName: String, newName: String, source: File): Boolean {
        if (oldName == newName) return true
        return try {
            val saved = saveFileToDownloads(ctx, newName, "audio/wav", source) ?: return false
            deleteDownload(ctx, oldName)
            saved.isNotEmpty()
        } catch (e: Exception) {
            android.util.Log.w("Transcriber", "rename download failed: ${e.message}")
            false
        }
    }

    /** Удалить копию файла из «Загрузки/Transcriber» (лучшее усилие). */
    fun deleteDownload(ctx: Context, name: String): Boolean {
        return try {
            ctx.contentResolver.delete(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, downloadSelection(), downloadArgs(name)
            ) > 0
        } catch (e: Exception) {
            android.util.Log.w("Transcriber", "delete download failed: ${e.message}")
            false
        }
    }
}
