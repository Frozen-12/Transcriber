package com.frozen12.transcriber

import com.frozen12.transcriber.audio.MediaTypes
import com.frozen12.transcriber.monitor.FolderScan
import com.frozen12.transcriber.monitor.WatchedFile
import com.frozen12.transcriber.monitor.WatchedFiles
import com.frozen12.transcriber.monitor.WatchedFolder
import com.frozen12.transcriber.monitor.WatchedFoldersStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MonitoredFoldersJvmTest {
    @Test
    fun mediaNamesAcceptSupportedAudioAndVideoOnly() {
        assertEquals("Встреча.WAV", MediaTypes.normalizeName(" Встреча.WAV ", "audio/x-wav"))
        assertEquals("clip.mp4", MediaTypes.normalizeName("clip.mp4", "video/mp4"))
        assertEquals("rec.opus", MediaTypes.normalizeName("rec.opus", null))
        assertEquals("rec.m4a", MediaTypes.normalizeName("rec", "audio/mp4"))
        assertEquals("voice.mp3", MediaTypes.normalizeName("voice", "audio/mpeg; charset=binary"))
        assertNull(MediaTypes.normalizeName("notes.txt", "text/plain"))
        // неподдерживаемое расширение не превращаем в аудио из-за MIME-типа
        assertNull(MediaTypes.normalizeName("notes.txt", "audio/mpeg"))
        assertNull(MediaTypes.normalizeName("audio", null))
        assertNull(MediaTypes.normalizeName(".nomedia", "audio/mpeg"))
        assertNull(MediaTypes.normalizeName("", "audio/mpeg"))
        assertTrue(MediaTypes.MIME_EXT.values.all { it in MediaTypes.MEDIA_EXT })
    }

    @Test
    fun watchedFoldersPersistAndTolerateCorruptFile() {
        val dir = File.createTempFile("watched_", "").let { it.delete(); it.mkdirs(); it }
        try {
            val file = File(dir, "monitored_folders.json")
            assertTrue(WatchedFoldersStore.load(file).isEmpty())
            val folders = listOf(
                WatchedFolder("content://com.android.externalstorage.documents/tree/primary%3ACalls", "Звонки", "Внутренняя память / Calls", 100),
                WatchedFolder("content://com.android.externalstorage.documents/tree/primary%3AОтчёты", "Отчёты", "", 200),
                WatchedFolder("content://com.android.externalstorage.documents/tree/primary%3ACalls", "Дубль", "", 300),
                WatchedFolder("", "Без адреса", "", 400),
            )
            WatchedFoldersStore.save(file, folders)
            assertEquals(listOf(folders[0], folders[1]), WatchedFoldersStore.load(file))

            file.writeText("{не json", Charsets.UTF_8)
            assertTrue(WatchedFoldersStore.load(file).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun mergeKeepsNewestDistinctDocumentsAndLimitsResult() {
        fun file(key: String, name: String, modified: Long, folder: String = "f1", uri: String = "content://docs/$folder/$key") =
            WatchedFile(uri, name, folder, folder, modified, 1024L, "audio/mpeg", key)

        val folder1 = FolderScan(WatchedFolder("content://tree/f1", "Первая"), listOf(
            file("a", "старое.mp3", 100),
            file("b", "новое.mp3", 300),
            file("c", "без даты.mp3", 0),
        ))
        // Пересекающиеся папки: тот же документ «b» и документ с тем же именем, но другим путём.
        val folder2 = FolderScan(WatchedFolder("content://tree/f2", "Вторая"), listOf(
            file("b", "дубль.mp3", 900, "f2"),
            file("d", "новое.mp3", 300, "f2"),
            file("e", "старое.mp3", 200, "f2"),
        ))
        val merged = WatchedFiles.merge(listOf(folder1, folder2), limit = 4)
        assertEquals(listOf("b", "d", "e", "a"), merged.map { it.documentKey })
        assertEquals("f1", merged.first().folderUri.substringAfterLast('/'))
        assertEquals(5, WatchedFiles.merge(listOf(folder1, folder2), limit = 100).size)
        // Ошибка сканирования одной папки не должна стирать файлы остальных.
        val broken = FolderScan(WatchedFolder("content://tree/broken", "Без доступа"), error = "Нет доступа")
        assertEquals(merged, WatchedFiles.merge(listOf(broken, folder1, folder2), limit = 4))
        assertEquals(200, WatchedFiles.MAX_FILES_PER_FOLDER)
        assertTrue(WatchedFiles.MAX_TOTAL_FILES <= WatchedFiles.MAX_FOLDERS * WatchedFiles.MAX_FILES_PER_FOLDER)
    }
}
