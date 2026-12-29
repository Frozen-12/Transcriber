package com.frozen12.transcriber.engine

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/** Описание удалённого файла модели (имя на диске, имя .gz в репозитории и примерный размер). */
data class RemoteFile(val name: String, val gzName: String? = null, val approxBytes: Long = 0)

object ModelFiles {
    // GigaAM-v4 e2e RNNT INT8 (istupakov/gigaam-v4-onnx) + Silero VAD (istupakov/silero-vad-onnx)
    val gigaam = listOf(
        RemoteFile("config.json", approxBytes = 1_000),
        RemoteFile("v4_rnnt_encoder.int8.onnx", approxBytes = 238_100_000),
        RemoteFile("v4_rnnt_e2e_decoder.int8.onnx", approxBytes = 2_150_000),
        RemoteFile("v4_rnnt_e2e_joint.int8.onnx", approxBytes = 720_000),
        RemoteFile("v4_rnnt_e2e_vocab.txt", approxBytes = 20_000),
    )
    const val GIGAAM_URL = "https://huggingface.co/istupakov/gigaam-v4-onnx/resolve/main/"
    val vad = listOf(
        RemoteFile("config.json", approxBytes = 100),
        RemoteFile("silero_vad.onnx", approxBytes = 2_200_000),
    )
    const val VAD_URL = "https://huggingface.co/istupakov/silero-vad-onnx/resolve/main/"

    // TinyASR en-ru-uk (модели TelegramMessenger/TinyASR)
    val tinyasr = listOf(
        RemoteFile("en-ru-uk.tzf", "en-ru-uk.tzf.gz", 33_400_935),
        RemoteFile("silero_vad.onnx", "silero_vad.onnx.gz", 1_936_861),
        RemoteFile("tinylid.bin", "tinylid.bin.gz", 3_877_996),
        RemoteFile("tinypar.tpar", "tinypar.tpar.gz", 714_826),
    )
    val tinyasrUrls = listOf(
        "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/",
        "https://raw.githubusercontent.com/dkaraush/tinyasr/main/models/",
    )

    // Диаризация (разделение по участникам): pyannote segmentation 3.0 + CAM++ эмбеддинги голоса
    const val DIARIZATION_SEG_URL = "https://huggingface.co/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0/resolve/main/model.onnx"
    const val DIARIZATION_EMB_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
    const val DIARIZATION_SEG_NAME = "segmentation.onnx"
    const val DIARIZATION_EMB_NAME = "embedding.onnx"
    const val DIARIZATION_SEG_SIZE = 5_992_913L
    const val DIARIZATION_EMB_SIZE = 28_281_165L

    // Whisper (whisper.cpp, ggml-модели в квантовании Q5) — по файлу на вариант
    const val WHISPER_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"
    val whisperFiles: Map<TranscriberModel, RemoteFile> = mapOf(
        TranscriberModel.WHISPER_TINY to RemoteFile("ggml-tiny-q5_1.bin", approxBytes = 32_152_673),
        TranscriberModel.WHISPER_BASE to RemoteFile("ggml-base-q5_1.bin", approxBytes = 59_707_625),
        TranscriberModel.WHISPER_SMALL to RemoteFile("ggml-small-q5_1.bin", approxBytes = 190_085_487),
        TranscriberModel.WHISPER_TURBO to RemoteFile("ggml-large-v3-turbo-q5_0.bin", approxBytes = 574_041_195),
    )
}

/** Хранение и загрузка моделей в filesDir/models (GigaAM, Silero VAD, TinyASR, Whisper). */
class ModelStore(val root: File) {
    val gigaamDir = File(root, "gigaam")
    val vadDir = File(root, "vad")
    val tinyasrDir = File(root, "tinyasr")
    val whisperDir = File(root, "whisper")
    val diarizationDir = File(root, "diarization")

    private fun present(files: List<RemoteFile>, dir: File) =
        files.all { val f = File(dir, it.name); f.isFile && f.length() > 0 }

    fun gigaamReady(): Boolean = present(ModelFiles.gigaam, gigaamDir) && present(ModelFiles.vad, vadDir)
    fun tinyasrReady(): Boolean = present(ModelFiles.tinyasr, tinyasrDir)

    fun gigaamSize(): Long = sizeOf(gigaamDir) + sizeOf(vadDir)
    fun tinyasrSize(): Long = sizeOf(tinyasrDir)
    private fun sizeOf(dir: File): Long = dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    fun deleteGigaam() {
        gigaamDir.listFiles()?.forEach { it.delete() }
        vadDir.listFiles()?.forEach { it.delete() }
    }

    fun deleteTinyAsr() {
        tinyasrDir.listFiles()?.forEach { it.delete() }
    }

    /** Файл модели Whisper для варианта (WHISPER_*); null для остальных моделей. */
    fun whisperFile(model: TranscriberModel): File? =
        ModelFiles.whisperFiles[model]?.let { File(whisperDir, it.name) }

    fun whisperReady(model: TranscriberModel): Boolean =
        whisperFile(model)?.let { it.isFile && it.length() > 0 } ?: false

    fun whisperSize(model: TranscriberModel): Long =
        whisperFile(model)?.takeIf { it.isFile }?.length() ?: 0L

    fun deleteWhisper(model: TranscriberModel) {
        val f = ModelFiles.whisperFiles[model] ?: return
        File(whisperDir, f.name).delete()
        File(whisperDir, f.name + ".part").delete()
        File(whisperDir, f.name + ".tmp").delete()
    }

    fun ensureWhisper(model: TranscriberModel, status: (String) -> Unit, progress: (Float) -> Unit = {}) {
        val rf = ModelFiles.whisperFiles[model] ?: throw RuntimeException("Неизвестная модель Whisper: ${model.name}")
        // Блокировка общая для всех экземпляров ModelStore (обработка очереди и диктофон
        // создают свои ModelStore): параллельная загрузка одних и тех же файлов недопустима.
        synchronized(lockFor(whisperDir)) {
            downloadMissing(listOf(rf), whisperDir, listOf(ModelFiles.WHISPER_URL), model.title, status, progress)
        }
    }

    // ---------- Диаризация (разделение по участникам) ----------

    private data class DiarFile(val name: String, val url: String, val approxBytes: Long)

    private val diarFiles = listOf(
        DiarFile(ModelFiles.DIARIZATION_SEG_NAME, ModelFiles.DIARIZATION_SEG_URL, ModelFiles.DIARIZATION_SEG_SIZE),
        DiarFile(ModelFiles.DIARIZATION_EMB_NAME, ModelFiles.DIARIZATION_EMB_URL, ModelFiles.DIARIZATION_EMB_SIZE),
    )

    fun diarizationReady(): Boolean = diarFiles.all { val f = File(diarizationDir, it.name); f.isFile && f.length() > 0 }

    fun diarizationSize(): Long = sizeOf(diarizationDir)

    fun deleteDiarization() {
        diarizationDir.listFiles()?.forEach { it.delete() }
    }

    fun ensureDiarization(status: (String) -> Unit, progress: (Float) -> Unit = {}) {
        synchronized(lockFor(diarizationDir)) {
            diarizationDir.mkdirs()
            val todo = diarFiles.filter { val f = File(diarizationDir, it.name); !(f.isFile && f.length() > 0) }
            if (todo.isEmpty()) {
                progress(1f)
                return
            }
            val total = todo.sumOf { it.approxBytes.coerceAtLeast(1L) }
            var done = 0L
            for ((idx, df) in todo.withIndex()) {
                val finalFile = File(diarizationDir, df.name)
                var ok = false
                var lastErr: Exception? = null
                for (attempt in 1..3) {
                    val part = File(diarizationDir, df.name + ".part")
                    try {
                        status("Скачивание диаризации: ${df.name} (${idx + 1} из ${todo.size})…")
                        downloadOne(df.url, part, RemoteFile(df.name, approxBytes = df.approxBytes), "диаризация", status) { frac ->
                            progress(((done + frac * df.approxBytes) / total).coerceIn(0f, 1f))
                        }
                        if (!part.renameTo(finalFile)) {
                            part.copyTo(finalFile, overwrite = true)
                            part.delete()
                        }
                        ok = true
                        break
                    } catch (e: Exception) {
                        lastErr = e
                        part.delete()
                        if (attempt < 3) {
                            status("Повтор загрузки ${df.name} ($attempt из 2)…")
                            Thread.sleep(1500L * attempt)
                        }
                    }
                }
                if (!ok) {
                    throw RuntimeException(
                        "Не удалось скачать модели диаризации (${df.name}): ${lastErr?.message ?: "ошибка сети"}. " +
                            "Проверьте интернет и повторите."
                    )
                }
                done += df.approxBytes
                progress((done.toFloat() / total).coerceIn(0f, 1f))
            }
            progress(1f)
        }
    }

    fun ensureGigaam(status: (String) -> Unit, progress: (Float) -> Unit = {}) {
        synchronized(lockFor(gigaamDir)) {
            downloadMissing(ModelFiles.gigaam, gigaamDir, listOf(ModelFiles.GIGAAM_URL), "GigaAM-v4", status, progress)
            downloadMissing(ModelFiles.vad, vadDir, listOf(ModelFiles.VAD_URL), "Silero VAD", status, progress)
        }
    }

    fun ensureTinyAsr(status: (String) -> Unit, progress: (Float) -> Unit = {}) {
        synchronized(lockFor(tinyasrDir)) {
            downloadMissing(ModelFiles.tinyasr, tinyasrDir, ModelFiles.tinyasrUrls, "TinyASR", status, progress)
        }
    }

    private companion object {
        // Общие блокировки загрузки по каталогу модели (на все экземпляры ModelStore в процессе).
        private val downloadLocks = ConcurrentHashMap<String, Any>()

        fun lockFor(dir: File): Any = downloadLocks.computeIfAbsent(dir.absolutePath) { Any() }
    }

    private fun downloadMissing(
        files: List<RemoteFile>,
        dir: File,
        baseUrls: List<String>,
        label: String,
        status: (String) -> Unit,
        progress: (Float) -> Unit,
    ) {
        dir.mkdirs()
        val todo = files.filter { val f = File(dir, it.name); !(f.isFile && f.length() > 0) }
        if (todo.isEmpty()) {
            progress(1f)
            return
        }
        val totalExpected = todo.sumOf { it.approxBytes.coerceAtLeast(1L) }
        var doneExpected = 0L
        for ((idx, rf) in todo.withIndex()) {
            val finalFile = File(dir, rf.name)
            val remoteName = rf.gzName ?: rf.name
            var ok = false
            var lastErr: Exception? = null
            for (base in baseUrls) {
                for (attempt in 1..3) {
                    val part = File(dir, rf.name + ".part")
                    try {
                        val num = idx + 1
                        status("Скачивание $label: ${rf.name} ($num из ${todo.size})…")
                        downloadOne(base + remoteName, part, rf, label, status) { frac ->
                            val overall = (doneExpected + frac * rf.approxBytes) / totalExpected
                            progress(overall.coerceIn(0f, 1f))
                        }
                        val tmp = File(dir, rf.name + ".tmp")
                        if (rf.gzName != null) {
                            GZIPInputStream(part.inputStream().buffered(1 shl 16)).use { gz ->
                                FileOutputStream(tmp).use { out -> gz.copyTo(out, 1 shl 16) }
                            }
                            part.delete()
                            if (!tmp.renameTo(finalFile)) {
                                tmp.copyTo(finalFile, overwrite = true)
                                tmp.delete()
                            }
                        } else {
                            if (!part.renameTo(finalFile)) {
                                part.copyTo(finalFile, overwrite = true)
                                part.delete()
                            }
                        }
                        ok = true
                        break
                    } catch (e: Exception) {
                        lastErr = e
                        part.delete()
                        File(dir, rf.name + ".tmp").delete()
                        if (attempt < 3) {
                            status("Повтор загрузки ${rf.name} ($attempt из 2)…")
                            Thread.sleep(1500L * attempt)
                        }
                    }
                }
                if (ok) break
            }
            if (!ok) {
                throw RuntimeException(
                    "Не удалось скачать $label (${rf.name}): ${lastErr?.message ?: "ошибка сети"}. " +
                        "Проверьте интернет и повторите."
                )
            }
            doneExpected += rf.approxBytes
            progress((doneExpected.toFloat() / totalExpected).coerceIn(0f, 1f))
        }
        progress(1f)
    }

    private fun downloadOne(
        url: String,
        dst: File,
        rf: RemoteFile,
        label: String,
        status: (String) -> Unit,
        onFrac: (Float) -> Unit,
    ) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Transcriber-Android/1.0")
        }
        try {
            val code = conn.responseCode
            if (code != 200) throw RuntimeException("HTTP $code")
            val total = conn.contentLengthLong
            var got = 0L
            var last = 0L
            conn.inputStream.use { input ->
                FileOutputStream(dst).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r < 0) break
                        out.write(buf, 0, r)
                        got += r
                        if (total > 0) {
                            onFrac(got.toFloat() / total)
                            val now = System.currentTimeMillis()
                            if (now - last > 500) {
                                last = now
                                status("Скачивание $label: ${rf.name} — ${got * 100 / total}%")
                            }
                        } else {
                            onFrac(0f)
                        }
                    }
                }
            }
            if (total > 0 && got != total) throw RuntimeException("скачано $got из $total байт")
        } finally {
            conn.disconnect()
        }
    }
}
