package com.frozen12.transcriber.engine

import com.sun.jna.IntegerType
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import org.json.JSONArray
import java.io.File

/** size_t для JNA (64 бита на arm64/x86_64). */
class SizeT(value: Long = 0) : IntegerType(Native.SIZE_T_SIZE, value, true) {
    constructor(value: Int) : this(value.toLong())
    override fun toByte(): Byte = toInt().toByte()
    override fun toShort(): Short = toInt().toShort()
}

/** C API движка tinyasr (include/tinyasr.h, include/tinylid.h), библиотека libtinyasr.so. */
interface TinyAsrC : Library {
    fun tinyasr_version(): Int
    fun tinyasr_load(asr: ByteArray, asrLen: SizeT, vad: ByteArray, vadLen: SizeT, err: ByteArray, errLen: SizeT): Pointer?
    fun tinyasr_set_para(m: Pointer, para: ByteArray, paraLen: SizeT, err: ByteArray, errLen: SizeT): Int
    fun tinyasr_set_threads(m: Pointer, threads: Int)
    fun tinyasr_free(m: Pointer)
    fun tinyasr_lang_count(m: Pointer): Int
    fun tinyasr_lang(m: Pointer, i: Int): Pointer?
    fun tinyasr_file_new(m: Pointer, pcm: FloatArray, n: SizeT, langs: String, beam: Int): Pointer?
    fun tinyasr_file_next(f: Pointer): Pointer?
    fun tinyasr_file_progress(f: Pointer): Float
    fun tinyasr_file_lang(f: Pointer): Pointer?
    fun tinyasr_file_free(f: Pointer)

    fun tinyasr_session_new(m: Pointer, langs: String, startLang: String?, clock: Pointer?, beam: Int, lowCpu: Int): Pointer?
    fun tinyasr_session_push(s: Pointer, pcm: FloatArray, n: SizeT): Pointer?
    fun tinyasr_session_finish(s: Pointer): Pointer?
    fun tinyasr_session_lang(s: Pointer): Pointer?
    fun tinyasr_session_free(s: Pointer)

    fun tinylid_load(model: ByteArray, len: SizeT): Pointer?
    fun tinylid_free(m: Pointer)
    fun tinylid_set_vad(m: Pointer, vad: ByteArray, len: SizeT): Int
    fun tinylid_speech(m: Pointer, audio: FloatArray, n: SizeT, out: FloatArray): Long
    fun tinylid_predict(m: Pointer, audio: FloatArray, n: SizeT, sampleRate: Int, exact: Int, probsOut: FloatArray): Int
    fun tinylid_num_languages(m: Pointer): Int
    fun tinylid_language(m: Pointer, i: Int): Pointer?
    fun tinylid_restrict(m: Pointer, probs: FloatArray, langs: String, out: FloatArray): Int
    fun tinylid_set_threads(m: Pointer, threads: Int)
}

/**
 * TinyASR (Zipformer2 INT4 + Silero VAD, движок Telegram): модель en-ru-uk (~45 МБ),
 * работает на процессоре. Язык «Авто» определяется tinylid по первым 60 с речи.
 */
class TinyAsrEngine(
    private val modelDir: File,
    libraryName: String = "tinyasr",
    private val threads: Int = defaultThreads(),
) : AutoCloseable {

    private val lib: TinyAsrC = Native.load(libraryName, TinyAsrC::class.java)
    private var models: Pointer? = null
    private var lid: Pointer? = null
    private val apiVersion: Int = lib.tinyasr_version()

    val loaded: Boolean get() = models != null

    fun ensure(status: (String) -> Unit = {}) {
        if (models != null) return
        if (apiVersion != API_VERSION) {
            throw RuntimeException("несовместимая версия модуля TinyASR ($apiVersion, нужна $API_VERSION)")
        }
        status("Загрузка TinyASR…")
        val asr = File(modelDir, "en-ru-uk.tzf").readBytes()
        val vad = File(modelDir, "silero_vad.onnx").readBytes()
        val err = ByteArray(512)
        val m = lib.tinyasr_load(
            asr, SizeT(asr.size.toLong()), vad, SizeT(vad.size.toLong()), err, SizeT(512)
        ) ?: throw RuntimeException("TinyASR: не удалось загрузить модель: " + cstr(err))
        lib.tinyasr_set_threads(m, threads)
        val para = File(modelDir, "tinypar.tpar")
        if (para.isFile) {
            val pb = para.readBytes()
            lib.tinyasr_set_para(m, pb, SizeT(pb.size.toLong()), err, SizeT(512))
        }
        models = m
        val lidFile = File(modelDir, "tinylid.bin")
        if (lidFile.isFile) {
            val lb = lidFile.readBytes()
            val l = lib.tinylid_load(lb, SizeT(lb.size.toLong()))
            if (l != null) {
                lib.tinylid_set_vad(l, vad, SizeT(vad.size.toLong()))
                lib.tinylid_set_threads(l, threads)
                lid = l
            }
        }
    }

    fun availableLangs(): List<String> {
        val m = models ?: return emptyList()
        val n = lib.tinyasr_lang_count(m)
        val out = ArrayList<String>(n)
        for (i in 0 until n) {
            val p = lib.tinyasr_lang(m, i) ?: continue
            out.add(p.getString(0, "UTF-8").lowercase())
        }
        return out
    }

    /** Распознать PCM (16 кГц, моно, float [-1..1]); language: "ru"/"en"/"uk" или null — определить. */
    fun transcribe(pcm: FloatArray, language: String?, progress: ((Float) -> Unit)? = null): List<Segment> {
        val m = models ?: throw IllegalStateException("модель TinyASR не загружена")
        if (pcm.size < 1600) {
            progress?.invoke(1f)
            return emptyList()
        }
        val avail = availableLangs()
        var lang = (language ?: "").trim().lowercase()
        if (lang !in avail) lang = detectLanguage(pcm, avail)
        val dur = pcm.size / 16000.0
        val f = lib.tinyasr_file_new(m, pcm, SizeT(pcm.size.toLong()), lang, 4)
            ?: throw RuntimeException("TinyASR не смог начать распознавание (язык: $lang)")
        val segs = ArrayList<Segment>()
        try {
            while (true) {
                val piece = lib.tinyasr_file_next(f) ?: break
                val arr = JSONArray(piece.getString(0, "UTF-8"))
                val sb = StringBuilder()
                var st = Double.NaN
                var en = Double.NaN
                for (i in 0 until arr.length()) {
                    val w = arr.optJSONObject(i) ?: continue
                    val t = w.optString("text", "").trim().replace(Regex("\\s+"), " ")
                    if (t.isEmpty()) continue
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(t)
                    val a = w.optDouble("start", 0.0).let { if (it.isNaN()) 0.0 else it }
                    val b = w.optDouble("end", a).let { if (it.isNaN()) a else it }
                    st = if (st.isNaN()) a else minOf(st, a)
                    en = if (en.isNaN()) b else maxOf(en, b)
                }
                if (sb.isNotEmpty()) {
                    val s0 = if (st.isNaN()) 0.0 else st
                    val s1 = if (en.isNaN() || en < s0) s0 else en
                    segs.add(Segment(s0, s1, sb.toString()))
                }
                if (progress != null && dur > 0) {
                    var pr = lib.tinyasr_file_progress(f)
                    if (pr < 0f) pr = (if (en.isNaN()) 0.0 else en / dur).toFloat()
                    progress(pr.coerceIn(0f, 1f))
                }
            }
        } finally {
            lib.tinyasr_file_free(f)
        }
        progress?.invoke(1f)
        return segs
    }

    /** Открыть потоковую сессию для живой расшифровки (текст обновляется по мере речи). */
    fun openSession(langs: String, beam: Int = 4, lowCpu: Boolean = true): TinyAsrSession {
        val m = models ?: throw IllegalStateException("модель TinyASR не загружена")
        val p = lib.tinyasr_session_new(m, langs, null, null, beam, if (lowCpu) 1 else 0)
            ?: throw RuntimeException("TinyASR не смог начать сессию (языки: $langs)")
        return TinyAsrSession(lib, p)
    }

    /** Язык речи для режима «Авто» (tinylid по первым 60 с). По умолчанию — ru. */
    fun detectLanguage(pcm: FloatArray, avail: List<String> = availableLangs()): String {
        val cands = CANDIDATE_LANGS.filter { it in avail }
        if (cands.isEmpty()) return avail.firstOrNull() ?: "ru"
        val default = if ("ru" in cands) "ru" else cands.first()
        val l = lid ?: return default
        try {
            val n = minOf(pcm.size, 16000 * 60)
            if (n < 1600) return default
            val seg = if (n == pcm.size) pcm else pcm.copyOfRange(0, n)
            val speech = FloatArray(n)
            val ns = lib.tinylid_speech(l, seg, SizeT(n.toLong()), speech)
            if (ns <= 0) return default
            val nl = lib.tinylid_num_languages(l)
            val probs = FloatArray(nl)
            if (lib.tinylid_predict(l, speech, SizeT(ns), 16000, 0, probs) != 0) return default
            val restricted = FloatArray(nl)
            if (lib.tinylid_restrict(l, probs, cands.joinToString(","), restricted) != 0) return default
            var best = default
            var bestP = -1.0f
            for (i in 0 until nl) {
                val p = lib.tinylid_language(l, i) ?: continue
                val code = p.getString(0, "UTF-8").substringBefore('-').lowercase()
                if (code in cands && restricted[i] > bestP) {
                    bestP = restricted[i]
                    best = code
                }
            }
            return best
        } catch (e: Exception) {
            return default
        }
    }

    override fun close() {
        models?.let { runCatching { lib.tinyasr_free(it) } }
        models = null
        lid?.let { runCatching { lib.tinylid_free(it) } }
        lid = null
    }

    private fun cstr(b: ByteArray): String {
        var n = 0
        while (n < b.size && b[n] != 0.toByte()) n++
        return String(b, 0, n, Charsets.UTF_8)
    }

    companion object {
        const val API_VERSION = 9
        val CANDIDATE_LANGS = listOf("en", "ru", "uk")

        /** Число потоков: большие ядра (по cpu_capacity), иначе 4. */
        fun defaultThreads(): Int {
            try {
                val caps = File("/sys/devices/system/cpu").listFiles { f -> f.name.matches(Regex("cpu\\d+")) }
                    ?.mapNotNull { cpu ->
                        val f = File(cpu, "cpu_capacity")
                        if (f.isFile) f.readText().trim().toIntOrNull() else null
                    } ?: emptyList()
                if (caps.isNotEmpty()) {
                    val max = caps.max()
                    val big = caps.count { it * 10 >= max * 9 }
                    if (big > 0) return big.coerceIn(1, 8)
                }
            } catch (_: Exception) {
            }
            return Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        }
    }
}

/**
 * Потоковая сессия TinyASR для живой расшифровки во время записи.
 * push() скармливает очередной кусок PCM (16 кГц моно float) и возвращает актуальный текст:
 * зафиксированные фразы + промежуточный «хвост» текущей фразы.
 */
class TinyAsrSession internal constructor(
    private val lib: TinyAsrC,
    private val ptr: Pointer,
) : AutoCloseable {

    private var committed = ""
    private var partial = ""
    private var closed = false

    /** Полный видимый текст: зафиксированное + промежуточное. */
    var text: String = ""
        private set

    /** Язык сессии/распознавания (код модели: ru/en/uk). */
    var currentLang: String? = null
        private set

    fun push(pcm: FloatArray): String {
        if (closed || pcm.isEmpty()) return text
        val p = lib.tinyasr_session_push(ptr, pcm, SizeT(pcm.size.toLong()))
        if (p != null) applyEvents(p.getString(0, "UTF-8"))
        return text
    }

    /** Завершить сессию: вернуть финальный текст. */
    fun finish(): String {
        if (closed) return text
        val p = lib.tinyasr_session_finish(ptr)
        if (p != null) applyEvents(p.getString(0, "UTF-8"))
        partial = ""
        refresh()
        return text
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { lib.tinyasr_session_free(ptr) }
    }

    private fun applyEvents(json: String) {
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val ev = arr.optJSONObject(i) ?: continue
                when (ev.optString("type")) {
                    "commit" -> {
                        val w = wordsToString(ev.optJSONArray("words"))
                        if (w.isNotEmpty()) {
                            committed = when {
                                committed.isEmpty() -> w
                                committed.endsWith("\n") || w.startsWith("\n") -> committed + w
                                else -> "$committed $w"
                            }
                        }
                    }
                    "replace" -> committed = wordsToString(ev.optJSONArray("words"))
                    "partial" -> {
                        val sb = StringBuilder()
                        val a = wordsToString(ev.optJSONArray("open"))
                        val b = wordsToString(ev.optJSONArray("tail"))
                        if (a.isNotEmpty()) sb.append(a)
                        if (b.isNotEmpty()) {
                            if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append(' ')
                            sb.append(b)
                        }
                        partial = sb.toString()
                    }
                    "language" -> ev.optString("lang").takeIf { it.isNotEmpty() }?.let { currentLang = it }
                }
            }
        } catch (_: Exception) {
        }
        runCatching {
            lib.tinyasr_session_lang(ptr)?.let { currentLang = it.getString(0, "UTF-8") }
        }
        refresh()
    }

    private fun refresh() {
        text = when {
            committed.isEmpty() -> partial
            partial.isEmpty() -> committed
            committed.endsWith("\n") -> committed + partial
            else -> "$committed $partial"
        }
    }

    private fun wordsToString(arr: JSONArray?): String {
        if (arr == null) return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val w = arr.optJSONObject(i) ?: continue
            val raw = w.optString("text", "")
            val t = raw.replace("\n", " ").trim()
            if (t.isEmpty()) {
                if (raw.contains("\n") && sb.isNotEmpty() && !sb.endsWith("\n")) sb.append('\n')
                continue
            }
            if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append(' ')
            sb.append(t)
        }
        return sb.toString()
    }
}
