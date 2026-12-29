package com.frozen12.transcriber.engine

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.io.File

/** Колбэк прогресса распознавания (0..100), вызывается из native в потоке вызова tw_transcribe. */
interface WhisperProgressCb : Callback {
    fun invoke(progress: Int)
}

/** C-обёртка над whisper.cpp (android/whisper/whisper_wrap.c), библиотека libwhisperwrap.so. */
interface WhisperC : Library {
    fun tw_init(modelPath: String, nThreads: Int): Pointer?
    fun tw_free(ctx: Pointer)
    fun tw_transcribe(
        ctx: Pointer, pcm: FloatArray, nSamples: Int, language: String?, prompt: String?,
        nThreads: Int, progress: WhisperProgressCb?,
    ): Int
    fun tw_n_segments(ctx: Pointer): Int
    fun tw_segment_text(ctx: Pointer, i: Int): Pointer?
    fun tw_segment_t0_ms(ctx: Pointer, i: Int): Long
    fun tw_segment_t1_ms(ctx: Pointer, i: Int): Long
    fun tw_lang_id(ctx: Pointer): Int
    fun tw_lang_str(id: Int): Pointer?
}

/** Подсказка распознавания Whisper по умолчанию — как в настольной версии. */
const val DEFAULT_WHISPER_PROMPT =
    "DevOps, CI/CD, Kubernetes, K8s, Docker, Helm, Terraform, Ansible, " +
        "Jenkins, GitLab, GitHub, Git, ArgoCD, Prometheus, Grafana, Alertmanager, " +
        "Loki, ELK, Elasticsearch, Kibana, Kafka, RabbitMQ, Nginx, Traefik, HAProxy, " +
        "PostgreSQL, MySQL, Redis, MongoDB, ClickHouse, S3, MinIO, Vault, Consul, " +
        "Linux, Ubuntu, Debian, CentOS, Bash, Python, Go, YAML, JSON, API, REST, " +
        "gRPC, OAuth, SSL, TLS, DNS, VPN, Docker Hub, AWS, Azure, Google Cloud, " +
        "Yandex Cloud, Selectel, VK Cloud, 1С, Битрикс24, amoCRM, ELMA365, Kaiten, " +
        "Jira, Confluence, Notion, SLA, on-call"

/**
 * Whisper (whisper.cpp, модель ggml в формате Q5) на процессоре.
 * Язык: "ru"/"en"/… или null — автоопределение. Подсказка (prompt) помогает с терминами.
 */
class WhisperEngine(
    private val modelFile: File,
    libraryName: String = "whisperwrap",
    private val threads: Int = defaultThreads(),
) : AutoCloseable {

    private val lib: WhisperC = Native.load(libraryName, WhisperC::class.java)
    private var ctx: Pointer? = null

    val loaded: Boolean get() = ctx != null

    fun ensure(status: (String) -> Unit = {}) {
        if (ctx != null) return
        if (!modelFile.isFile || modelFile.length() == 0L) {
            throw RuntimeException("Модель Whisper не скачана: ${modelFile.name}")
        }
        status("Загрузка ${modelFile.name}…")
        val p = lib.tw_init(modelFile.absolutePath, threads)
            ?: throw RuntimeException("Не удалось загрузить модель Whisper (${modelFile.name})")
        ctx = p
    }

    /**
     * Распознать PCM 16 кГц моно float [-1..1].
     * language: "ru"/"en"/… или null — определить язык автоматически.
     */
    fun transcribe(
        pcm: FloatArray,
        language: String?,
        prompt: String? = null,
        progress: ((Float) -> Unit)? = null,
    ): List<Segment> {
        val c = ctx ?: throw IllegalStateException("модель Whisper не загружена")
        if (pcm.isEmpty()) {
            progress?.invoke(1f)
            return emptyList()
        }
        val cb = progress?.let { cbProgress ->
            object : WhisperProgressCb {
                override fun invoke(progress: Int) {
                    cbProgress((progress / 100f).coerceIn(0f, 1f))
                }
            }
        }
        val rc = lib.tw_transcribe(c, pcm, pcm.size, language, prompt?.takeIf { it.isNotBlank() }, threads, cb)
        if (rc != 0) throw RuntimeException("Ошибка распознавания Whisper (код $rc)")
        val n = lib.tw_n_segments(c)
        val out = ArrayList<Segment>(n)
        for (i in 0 until n) {
            val text = lib.tw_segment_text(c, i)?.getString(0, "UTF-8")?.trim().orEmpty()
            if (text.isEmpty()) continue
            val t0 = lib.tw_segment_t0_ms(c, i) / 1000.0
            val t1 = (lib.tw_segment_t1_ms(c, i) / 1000.0).coerceAtLeast(t0)
            out.add(Segment(t0, t1, text))
        }
        progress?.invoke(1f)
        return out
    }

    /** Код определённого языка (whisper_lang_id) после последнего распознавания; -1 — неизвестно. */
    fun lastLangId(): Int = ctx?.let { lib.tw_lang_id(it) } ?: -1

    fun langStr(id: Int): String? =
        if (id < 0) null else lib.tw_lang_str(id)?.getString(0, "UTF-8")?.takeIf { it.isNotEmpty() }

    override fun close() {
        val c = ctx ?: return
        ctx = null
        runCatching { lib.tw_free(c) }
    }

    companion object {
        fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    }
}
