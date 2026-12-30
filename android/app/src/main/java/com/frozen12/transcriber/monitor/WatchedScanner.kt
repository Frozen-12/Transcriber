package com.frozen12.transcriber.monitor

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.frozen12.transcriber.audio.MediaTypes

/**
 * Чтение выбранных через SAF папок. Ничего не копирует и не изменяет: только запрашивает
 * последние поддерживаемые файлы, включая вложенные папки, с ограничением объёма обхода.
 */
object WatchedScanner {
    const val MAX_DEPTH = 6
    const val MAX_DIRECTORIES = 100
    const val MAX_FOUND_PER_FOLDER = 500

    private val CHILD_COLUMNS = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        DocumentsContract.Document.COLUMN_SIZE,
    )

    private val recentFirst = compareByDescending<WatchedFile> { if (it.modifiedMs > 0) it.modifiedMs else Long.MIN_VALUE }
        .thenBy { it.name.lowercase() }
        .thenBy { it.uri }

    fun hasReadPermission(ctx: Context, treeUri: Uri): Boolean =
        ctx.contentResolver.persistedUriPermissions.any { it.isReadPermission && it.uri == treeUri }

    /** Название и расположение корня выбранного дерева; требуется уже выданное право чтения. */
    fun describeRoot(ctx: Context, treeUri: Uri, addedAt: Long = System.currentTimeMillis()): WatchedFolder {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
        var display: String? = null
        ctx.contentResolver.query(
            rootUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { c ->
            if (c.moveToFirst()) {
                val index = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (index >= 0 && !c.isNull(index)) display = c.getString(index)
            }
        }
        val fallback = rootId.substringAfter(':').substringAfterLast('/').ifBlank { "Папка" }
        return WatchedFolder(
            uri = treeUri.toString(),
            name = display?.trim()?.takeIf { it.isNotEmpty() } ?: fallback,
            location = locationOf(rootId),
            addedAt = addedAt,
        )
    }

    internal fun locationOf(treeDocumentId: String): String {
        val colon = treeDocumentId.indexOf(':')
        val path = (if (colon >= 0) treeDocumentId.substring(colon + 1) else treeDocumentId).trim('/')
        val prefix = when {
            treeDocumentId.startsWith("primary:") -> "Внутренняя память"
            treeDocumentId.startsWith("home:") -> "Домашняя папка"
            Regex("^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}:").containsMatchIn(treeDocumentId) -> "Карта памяти"
            else -> ""
        }
        if (prefix.isEmpty()) return treeDocumentId
        return if (path.isEmpty()) prefix else "$prefix / $path"
    }

    fun scan(ctx: Context, folder: WatchedFolder): FolderScan {
        val treeUri = runCatching { Uri.parse(folder.uri) }.getOrNull()
            ?: return FolderScan(folder, error = "Некорректный адрес папки")
        if (!hasReadPermission(ctx, treeUri)) {
            return FolderScan(folder, error = "Нет доступа к папке — выберите её снова")
        }
        return try {
            val rootId = DocumentsContract.getTreeDocumentId(treeUri)
            val queue = ArrayDeque<Pair<String, Int>>()
            val seenDirectories = HashSet<String>()
            queue.add(rootId to 0)
            seenDirectories.add(rootId)
            val found = ArrayList<WatchedFile>()
            var directories = 0
            var truncated = false

            while (queue.isNotEmpty() && found.size < MAX_FOUND_PER_FOLDER && directories < MAX_DIRECTORIES) {
                val (parentId, depth) = queue.removeFirst()
                directories++
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
                val cursor = ctx.contentResolver.query(children, CHILD_COLUMNS, null, null, null)
                if (cursor == null) {
                    if (parentId == rootId) return FolderScan(folder, error = "Не удалось прочитать папку")
                    truncated = true
                    continue
                }
                cursor.use { c ->
                    val idCol = c.getColumnIndex(CHILD_COLUMNS[0])
                    val nameCol = c.getColumnIndex(CHILD_COLUMNS[1])
                    val mimeCol = c.getColumnIndex(CHILD_COLUMNS[2])
                    val dateCol = c.getColumnIndex(CHILD_COLUMNS[3])
                    val sizeCol = c.getColumnIndex(CHILD_COLUMNS[4])
                    if (idCol < 0) return FolderScan(folder, error = "Поставщик папок не вернул идентификаторы файлов")
                    while (c.moveToNext()) {
                        if (c.isNull(idCol)) continue
                        val docId = c.getString(idCol) ?: continue
                        val mime = if (mimeCol >= 0 && !c.isNull(mimeCol)) c.getString(mimeCol) else null
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (depth < MAX_DEPTH && seenDirectories.add(docId)) {
                                if (queue.size + directories >= MAX_DIRECTORIES) truncated = true
                                else queue.add(docId to depth + 1)
                            } else if (depth >= MAX_DEPTH) truncated = true
                            continue
                        }
                        val rawName = if (nameCol >= 0 && !c.isNull(nameCol)) c.getString(nameCol) else null
                        val name = MediaTypes.normalizeName(rawName, mime) ?: continue
                        val modified = if (dateCol >= 0 && !c.isNull(dateCol)) c.getLong(dateCol).coerceAtLeast(0L) else 0L
                        val size = if (sizeCol >= 0 && !c.isNull(sizeCol)) c.getLong(sizeCol) else -1L
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        found.add(
                            WatchedFile(
                                uri = docUri.toString(),
                                name = name,
                                folderUri = folder.uri,
                                folderName = folder.name,
                                modifiedMs = modified,
                                sizeBytes = size,
                                mime = mime,
                                documentKey = (treeUri.authority ?: "") + "|" + docId,
                            )
                        )
                        if (found.size >= MAX_FOUND_PER_FOLDER) {
                            truncated = true
                            break
                        }
                    }
                }
            }
            if (queue.isNotEmpty()) truncated = true
            val limited = found.sortedWith(recentFirst).take(WatchedFiles.MAX_FILES_PER_FOLDER)
            if (found.size > limited.size) truncated = true
            FolderScan(folder, limited, truncated = truncated)
        } catch (_: SecurityException) {
            FolderScan(folder, error = "Нет доступа к папке — выберите её снова")
        } catch (e: Exception) {
            FolderScan(folder, error = "Не удалось прочитать папку: " + (e.message ?: "ошибка").take(100))
        }
    }
}
