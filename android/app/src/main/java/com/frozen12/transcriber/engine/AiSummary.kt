package com.frozen12.transcriber.engine

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CancellationException

/** Настройки ИИ-саммари (порт ИИ-обработки настольной версии). */
data class AiConfig(
    val enabled: Boolean = false,
    val provider: String = "go", // "go" — OpenCode Go, "kimi" — Kimi Code API, "server" — OpenAI-совместимый сервер
    val goKey: String = "",
    val goModel: String = "qwen3.8-flash",
    val goEffort: String = "",
    val kimiKey: String = "",
    val kimiRegion: String = "global",
    val kimiModel: String = "k3-256k",
    val serverUrl: String = "",
    val serverKey: String = "",
    val serverModel: String = "",
    val prompt: String = AiSummary.DEFAULT_AI_PROMPT,
) {
    val label: String
        get() = when (provider) {
            "kimi" -> "Kimi API"
            "server" -> "сервер"
            else -> "OpenCode Go"
        }
}

/** Модель, доступная у провайдера (для раскрывающегося списка). */
data class AiModelInfo(val id: String, val efforts: List<String> = emptyList())

/** Результат проверки подключения: удалось ли получить ответ модели и (если удалось) список моделей. */
data class AiTestResult(val ok: Boolean, val message: String, val models: List<AiModelInfo>? = null)

/** Саммари с краткой темой встречи (для добавления в имена файлов). */
data class AiSummaryResult(val topic: String?, val text: String)

/**
 * Сигнал отмены для HTTP-запроса к ИИ: при cancel() активные соединения закрываются,
 * и заблокированное чтение ответа немедленно прерывается.
 */
class CancelSignal {
    @Volatile
    var cancelled: Boolean = false
        private set

    private val connections = Collections.synchronizedSet(HashSet<HttpURLConnection>())

    fun register(conn: HttpURLConnection) {
        if (cancelled) {
            runCatching { conn.disconnect() }
            throw CancellationException("остановлено")
        }
        connections.add(conn)
    }

    fun unregister(conn: HttpURLConnection) {
        connections.remove(conn)
    }

    fun cancel() {
        cancelled = true
        val copy = synchronized(connections) { connections.toList() }
        copy.forEach { runCatching { it.disconnect() } }
    }
}

/**
 * Запрос саммари к нейросети — те же провайдеры и контракты, что в настольной версии:
 * OpenCode Go (API-ключ, opencode.ai), Kimi Code API (api.kimi.ai / api.kimi.com) и
 * произвольный OpenAI-совместимый сервер (Ollama, LM Studio, OpenCode server и т.п.).
 * Плюс получение списков доступных моделей (/models, каталог Go) и проверка подключения.
 */
object AiSummary {
    const val DEFAULT_AI_PROMPT = "Сделай структурированный конспект: основные тезисы, принятые решения, " +
        "поручения с ответственными. Отвечай по-русски. Не используй в выводе " +
        "разделители \"*\", \"|\", \"#\". Используй простые текстовые подзаголовки " +
        "с двоеточием, без ## и ###."

    const val GO_BASE = "https://opencode.ai/inference/go"
    const val GO_API_URL = "$GO_BASE/openai/v1/chat/completions"
    const val GO_MODELS_URL = "$GO_BASE/v1/models"
    private const val GO_UA = "Transcriber-Android/1.0 (+https://github.com/Frozen-12/Transcriber)"
    /** Reasoning-модели Go тратят часть лимита на reasoning_content; 8192 токенов не хватало. */
    internal const val GO_MAX_TOKENS = 65_536
    val GO_MODELS_DEFAULT = listOf(
        "qwen3.8-flash", "deepseek-v4.1-flash", "glm-5.3-flash", "kimi-k3", "kimi-k2.7-code",
        "minimax-m3.1-flash", "hy3",
    )
    val KIMI_MODELS = listOf(
        "kimi-for-coding", "kimi-for-coding-highspeed", "k3.1-pro", "k3.1-pro-highspeed", "k3", "k3-256k",
    )
    val KIMI_ENDPOINTS = mapOf(
        "global" to "https://api.kimi.ai/coding/v1",
        "mainland-cn" to "https://api.kimi.com/coding/v1",
    )

    /** Тестовый запрос для проверки подключения (как «Проверить связь» в настольной версии). */
    internal const val TEST_PROMPT = "Ответь ровно: {\"ok\":true}"

    /** Адреса API; вынесены в параметр, чтобы тесты могли подставить локальный HTTP-сервер. */
    internal data class Endpoints(
        val goChat: String = GO_API_URL,
        val goModels: String = GO_MODELS_URL,
        val kimi: Map<String, String> = KIMI_ENDPOINTS,
    )

    /** Текстовая инструкция: краткая тема встречи в начале ответа + участники/роли. */
    const val TOPIC_INSTRUCTION =
        "Дополнительно к конспекту: в самом начале ответа отдельной строкой напиши " +
            "«Тема: <краткая тема встречи, 2–6 слов, без кавычек и точки в конце>», затем пустую строку и сам конспект. " +
            "Если в тексте есть реплики «Участник 1», «Участник 2» и т.п., перечисли в конспекте участников и их вероятные роли."

    private val TOPIC_RE = Regex(
        "^\\s*[*#>_`]*\\s*(?:тема(?:\\s+встречи)?|topic)\\s*[*_`]*\\s*[:\\-—]\\s*(.+?)\\s*$",
        RegexOption.IGNORE_CASE,
    )
    private val TOPIC_PREFIX_RE = Regex(
        "^\\s*[*#>_`]*\\s*(?:тема(?:\\s+встречи)?|topic)\\s*[*_`]*\\s*[:\\-—]\\s*",
        RegexOption.IGNORE_CASE,
    )

    /** Отправить текст на саммари; вернуть ответ модели. Ошибка — RuntimeException с понятной причиной. */
    fun summarize(cfg: AiConfig, transcript: String, timeoutMs: Int = 900_000): String =
        summarize(cfg, transcript, timeoutMs, Endpoints())

    internal fun summarize(cfg: AiConfig, transcript: String, timeoutMs: Int, ep: Endpoints): String {
        val prompt = cfg.prompt.trim().ifEmpty { DEFAULT_AI_PROMPT }
        return chat(cfg, prompt, transcript, timeoutMs, ep, null)
    }

    /**
     * Саммари с темой встречи: к промпту добавляется инструкция вывести первой строкой «Тема: …»
     * и перечислить участников/роли. Возвращает тему (для имён файлов) и текст конспекта без этой строки.
     */
    fun summarizeWithTopic(
        cfg: AiConfig,
        transcript: String,
        timeoutMs: Int = 900_000,
        signal: CancelSignal? = null,
    ): AiSummaryResult = summarizeWithTopic(cfg, transcript, timeoutMs, Endpoints(), signal)

    internal fun summarizeWithTopic(
        cfg: AiConfig,
        transcript: String,
        timeoutMs: Int,
        ep: Endpoints,
        signal: CancelSignal? = null,
    ): AiSummaryResult {
        val base = cfg.prompt.trim().ifEmpty { DEFAULT_AI_PROMPT }
        val prompt = "$base\n\n$TOPIC_INSTRUCTION"
        val out = try {
            chat(cfg, prompt, transcript, timeoutMs, ep, signal)
        } catch (e: RuntimeException) {
            // Пустой content при запросе с инструкцией о теме: пробуем обычный промпт один раз.
            if (e.message?.contains("пустой ответ", ignoreCase = true) == true) {
                chat(cfg, base, transcript, timeoutMs, ep, signal)
            } else {
                throw e
            }
        }
        val (topic, body) = splitTopic(out)
        // Некоторые модели возвращают только строку «Тема: …» или склеивают её с конспектом.
        // Если текста конспекта нет, просим саммари ещё раз без инструкции о теме.
        if (body.isBlank() || (topic.isNotBlank() && body.trim() == topic.trim())) {
            val fallback = chat(cfg, base, transcript, timeoutMs, ep, signal).trim()
            if (fallback.isNotEmpty()) {
                val (fallbackTopic, fallbackBody) = splitTopic(fallback)
                val chosenTopic = topic.ifBlank { fallbackTopic }
                val chosenBody = fallbackBody.trim().ifEmpty { fallback }
                if (chosenBody != chosenTopic.trim() || body.isBlank()) {
                    return AiSummaryResult(chosenTopic.ifEmpty { null }, chosenBody)
                }
            }
        }
        return AiSummaryResult(topic.ifEmpty { null }, body)
    }

    private fun chat(
        cfg: AiConfig, prompt: String, transcript: String, timeoutMs: Int, ep: Endpoints, signal: CancelSignal?,
    ): String {
        val body = when {
            prompt.isEmpty() -> transcript
            transcript.isEmpty() -> prompt
            else -> prompt + "\n\n" + transcript
        }
        return when (cfg.provider) {
            "kimi" -> kimi(cfg, body, timeoutMs, ep, signal)
            "server" -> server(cfg, body, timeoutMs, ep, signal)
            else -> go(cfg, body, timeoutMs, ep, signal)
        }
    }

    // ---------- Тема встречи из ответа ИИ ----------

    /** Краткая тема, пригодная для имени файла. */
    fun sanitizeTopic(raw: String): String {
        var s = raw.trim()
        s = s.replace(Regex("[*#`]+"), "")
        s = s.trim(' ', '\t', '\r', '\n', '"', '\'', '«', '»', '„', '“', '”', '.', '-', '—', '–', ':', ';', ',')
        s = s.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+"), " ")
        s = s.replace(Regex("\\s+"), " ").trim(' ', '.', '-', '—', '–')
        if (s.length > 60) {
            s = s.substring(0, 60)
            val sp = s.lastIndexOf(' ')
            if (sp > 0) s = s.substring(0, sp)
            s = s.trimEnd(' ', '.', '-', '—', '–')
        }
        return s
    }

    private fun fallbackTopic(body: String): String {
        for (rawLine in body.lines()) {
            val line = rawLine.replace(Regex("^\\s*[-•*\\d.)]+\\s*"), "").trim()
            if (line.isEmpty()) continue
            val first = line.split(Regex("(?<=[.!?])\\s"), limit = 2).firstOrNull().orEmpty()
            val words = first.split(Regex("\\s+")).filter { it.isNotEmpty() }.take(10)
            return sanitizeTopic(words.joinToString(" "))
        }
        return ""
    }

    private val inlineHeadingRe = Regex(
        "\\s+(?=(?:итог(?:\\s+встречи)?|основные\\s+тезисы|ключевые\\s+(?:тезисы|договор[её]нности)|" +
            "договор[её]нности|участники|решения|задачи|открытые\\s+вопросы|следующие\\s+шаги|конспект)\\b)",
        RegexOption.IGNORE_CASE,
    )
    private val inlineSentenceRe = Regex("(?<=[.!?])\\s+(?=\\S)")

    /** «Тема: X. Итог: …» → тема X и остаток конспекта после разделителя. */
    private fun splitInlineTopic(content: String): Pair<String, String?> {
        val trimmed = content.trim()
        val cut = listOfNotNull(inlineSentenceRe.find(trimmed), inlineHeadingRe.find(trimmed))
            .minByOrNull { it.range.first }
        if (cut != null && cut.range.first > 0) {
            val left = trimmed.substring(0, cut.range.first).trim().trimEnd('.', '!', '?', ':', ';', ',')
            val right = trimmed.substring(cut.range.last + 1).trim()
            if (left.isNotEmpty() && right.isNotEmpty()) return left to right
        }
        return trimmed to null
    }

    /**
     * Ответ ИИ → (тема, текст конспекта без строки «Тема: …»). Если модель не вывела тему,
     * берётся первая фраза конспекта (не длиннее 10 слов). Текст после темы в той же строке
     * не теряется.
     */
    fun splitTopic(text: String): Pair<String, String> {
        val raw = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = raw.split("\n")
        var topic = ""
        var removed = false
        var nonEmptySeen = 0
        var inlineFallback: String? = null
        var inlineRemainder: String? = null
        val out = ArrayList<String>()
        for (line in lines) {
            if (!removed && nonEmptySeen < 6) {
                val m = TOPIC_RE.matchEntire(line)
                if (m != null) {
                    val inline = m.groupValues[1].trim()
                    val (topicPart, rest) = splitInlineTopic(inline)
                    topic = sanitizeTopic(topicPart)
                    inlineFallback = inline.ifEmpty { null }
                    inlineRemainder = rest
                    removed = true
                    continue
                }
            }
            if (line.isNotBlank()) nonEmptySeen++
            out.add(line)
        }
        var body = out.joinToString("\n").trim()
        if (!inlineRemainder.isNullOrBlank()) {
            body = listOf(inlineRemainder.trim(), body).filter { it.isNotEmpty() }.joinToString("\n")
        }
        if (body.isEmpty() && !inlineFallback.isNullOrBlank()) body = inlineFallback
        if (topic.isEmpty() && body.isNotEmpty()) {
            val stripped = TOPIC_PREFIX_RE.replaceFirst(body, "")
            if (stripped != body) {
                val nl = stripped.indexOf('\n')
                if (nl >= 0) {
                    topic = sanitizeTopic(stripped.substring(0, nl))
                    body = stripped.substring(nl + 1).trim()
                } else {
                    val inline = stripped.trim()
                    val (topicPart, rest) = splitInlineTopic(inline)
                    topic = sanitizeTopic(topicPart)
                    body = rest ?: inline
                }
            }
        }
        if (topic.isEmpty()) topic = fallbackTopic(body)
        return topic to body
    }

    // ---------- Списки моделей ----------

    /**
     * Каталог моделей OpenCode Go (с уровнями рассуждения). Ключ необязателен для самого каталога,
     * но с ключом сервис может показать доступные по подписке модели.
     */
    fun fetchGoCatalog(key: String, timeoutMs: Int = 45_000): List<AiModelInfo> =
        fetchGoCatalog(key, timeoutMs, Endpoints())

    internal fun fetchGoCatalog(key: String, timeoutMs: Int, ep: Endpoints): List<AiModelInfo> {
        val headers = HashMap<String, String>()
        headers["User-Agent"] = GO_UA
        headers["Accept"] = "application/json"
        if (key.isNotBlank()) headers["Authorization"] = "Bearer ${key.trim()}"
        val (code, text) = get(ep.goModels, headers, timeoutMs)
        if (code == 401 || code == 403) throw RuntimeException("ключ OpenCode Go не принят каталогом ($code)")
        if (code !in 200..299) throw RuntimeException("каталог моделей недоступен ($code)")
        val list = parseGoCatalog(text)
        return list.ifEmpty { GO_MODELS_DEFAULT.map { AiModelInfo(it) } }
    }

    internal fun parseGoCatalog(text: String): List<AiModelInfo> {
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return emptyList()
        }
        val items: JSONArray = when (val data = root.opt("data")) {
            is JSONArray -> data
            is JSONObject -> data.optJSONArray("data") ?: JSONArray()
            else -> JSONArray()
        }
        val out = ArrayList<AiModelInfo>()
        val seen = HashSet<String>()
        for (i in 0 until items.length()) {
            val m = items.optJSONObject(i) ?: continue
            val id = m.optString("id", "").trim()
            if (id.isEmpty() || !seen.add(id)) continue
            val efforts = ArrayList<String>()
            val eff = m.optJSONObject("capabilities")?.optJSONObject("reasoning")?.opt("effort")
            if (eff is JSONArray) {
                for (j in 0 until eff.length()) {
                    val v = eff.optString(j, "").trim()
                    if (v.isNotEmpty()) efforts.add(v)
                }
            } else if (eff is JSONObject) {
                val vals = eff.optJSONArray("values") ?: eff.optJSONArray("levels")
                if (vals != null) {
                    for (j in 0 until vals.length()) {
                        val v = vals.optString(j, "").trim()
                        if (v.isNotEmpty()) efforts.add(v)
                    }
                }
            }
            out.add(AiModelInfo(id, efforts))
        }
        return out
    }

    /** Каталог моделей Kimi Code API (GET /models, только известные клиенту модели). */
    fun fetchKimiModels(key: String, region: String, timeoutMs: Int = 30_000): List<AiModelInfo> =
        fetchKimiModels(key, region, timeoutMs, Endpoints())

    internal fun fetchKimiModels(key0: String, region0: String, timeoutMs: Int, ep: Endpoints): List<AiModelInfo> {
        val key = key0.trim()
        if (!validKimiKey(key)) {
            throw RuntimeException("ключ Kimi не задан или некорректен (Настройки → ИИ-саммари)")
        }
        val region = region0.trim().ifEmpty { "global" }
        val base = ep.kimi[region] ?: throw RuntimeException("неизвестный регион Kimi API: $region")
        val headers = mapOf(
            "Authorization" to "Bearer $key",
            "User-Agent" to "Kimi-Code-API-Integration",
            "Accept" to "application/json",
        )
        val (code, text) = get("$base/models", headers, timeoutMs)
        if (code !in 200..299) throw kimiHttpError(code)
        val list = parseKimiModels(text)
        if (list.isEmpty()) throw RuntimeException("сервис Kimi не вернул доступных моделей")
        return list
    }

    internal fun parseKimiModels(text: String): List<AiModelInfo> {
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return emptyList()
        }
        val data = root.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<AiModelInfo>()
        val seen = HashSet<String>()
        for (i in 0 until data.length()) {
            val m = data.optJSONObject(i) ?: continue
            val id = m.optString("id", "").trim()
            if (id in KIMI_MODELS && seen.add(id)) out.add(AiModelInfo(id))
        }
        return out
    }

    /**
     * Список моделей OpenAI-совместимого сервера: GET <база>/v1/models (или <указанный путь>/models).
     * Понимает формат OpenAI ({data:[{id}]}) и Ollama ({models:[{name}]}).
     */
    fun fetchServerModels(url: String, key: String, timeoutMs: Int = 25_000): List<AiModelInfo> {
        val modelsUrl = normalizeServerModelsUrl(url)
        val headers = HashMap<String, String>()
        headers["Accept"] = "application/json"
        headers["User-Agent"] = "Transcriber-Android/1.0"
        if (key.isNotBlank()) headers["Authorization"] = "Bearer ${key.trim()}"
        val (code, text) = get(modelsUrl, headers, timeoutMs)
        if (code !in 200..299) {
            val hint = if (code == 404) " — сервер не поддерживает /v1/models, введите модель вручную" else ""
            val msg = parseErrorMessage(text)
            throw RuntimeException("сервер не вернул список моделей (HTTP $code)$hint" + if (msg.isNotEmpty()) ": $msg" else "")
        }
        val list = parseServerModels(text)
        if (list.isEmpty()) throw RuntimeException("сервер вернул пустой список моделей — введите модель вручную")
        return list
    }

    internal fun parseServerModels(text: String): List<AiModelInfo> {
        val out = ArrayList<AiModelInfo>()
        val seen = HashSet<String>()
        fun add(id: String) {
            val v = id.trim()
            if (v.isNotEmpty() && seen.add(v)) out.add(AiModelInfo(v))
        }
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return emptyList()
        }
        val data = root.optJSONArray("data")
        if (data != null) {
            for (i in 0 until data.length()) {
                val m = data.optJSONObject(i)
                if (m != null) add(m.optString("id", "")) else add(data.optString(i, ""))
            }
        }
        if (out.isEmpty()) {
            val models = root.optJSONArray("models")
            if (models != null) {
                for (i in 0 until models.length()) {
                    val m = models.optJSONObject(i) ?: continue
                    add(m.optString("id", "").ifEmpty { m.optString("name", "") })
                }
            }
        }
        return out
    }

    /** Запросить список моделей у выбранного провайдера (с учётом его настроек). */
    fun fetchProviderModels(cfg: AiConfig): List<AiModelInfo> = fetchProviderModels(cfg, Endpoints())

    internal fun fetchProviderModels(cfg: AiConfig, ep: Endpoints): List<AiModelInfo> = when (cfg.provider) {
        "kimi" -> fetchKimiModels(cfg.kimiKey, cfg.kimiRegion, 30_000, ep)
        "server" -> fetchServerModels(cfg.serverUrl, cfg.serverKey)
        else -> fetchGoCatalog(cfg.goKey, 45_000, ep)
    }

    // ---------- Проверка подключения ----------

    /**
     * Проверить подключение к API: получить список моделей (для раскрывающегося списка) и отправить
     * минимальный тестовый запрос выбранной модели. Возвращает человекочитаемый итог и список моделей
     * (если его удалось получить — даже при ошибке тестового запроса).
     */
    fun testConnection(cfg: AiConfig, timeoutMs: Int = 120_000): AiTestResult =
        testConnection(cfg, timeoutMs, Endpoints())

    internal fun testConnection(cfg: AiConfig, timeoutMs: Int, ep: Endpoints): AiTestResult {
        val modelsResult = runCatching { fetchProviderModels(cfg, ep) }
        val models = modelsResult.getOrNull()
        val modelsErr = modelsResult.exceptionOrNull()?.message
        // Если модель сервера не выбрана, а список получен — проверяем первую доступную модель.
        var effective = cfg
        if (cfg.provider == "server" && cfg.serverModel.isBlank() && !models.isNullOrEmpty()) {
            effective = cfg.copy(serverModel = models.first().id)
        }
        val chatErr: String? = try {
            chat(effective, TEST_PROMPT, "", timeoutMs, ep, null)
            null
        } catch (e: Exception) {
            (e.message ?: e.javaClass.simpleName).take(240)
        }
        val modelName = effectiveModel(effective)
        return if (chatErr == null) {
            val sb = StringBuilder("Подключение работает: ${cfg.label}, модель $modelName ответила")
            if (models != null) sb.append(", доступно моделей: ${models.size}")
            else if (!modelsErr.isNullOrBlank()) sb.append(". Список моделей не получен: $modelsErr")
            AiTestResult(true, sb.toString(), models)
        } else {
            val sb = StringBuilder(chatErr)
            if (models != null) sb.append(" (список моделей получен: ${models.size})")
            AiTestResult(false, sb.toString(), models)
        }
    }

    private fun effectiveModel(cfg: AiConfig): String = when (cfg.provider) {
        "kimi" -> cfg.kimiModel.trim().ifEmpty { "k3-256k" }
        "server" -> cfg.serverModel.trim().ifEmpty { "default" }
        else -> {
            var mid = cfg.goModel.trim().ifEmpty { "qwen3.8-flash" }
            if (mid.contains('/')) mid = mid.substringAfter('/')
            mid.substringBefore('#')
        }
    }

    // ---------- OpenCode Go ----------

    private fun go(cfg: AiConfig, body: String, timeoutMs: Int, ep: Endpoints, signal: CancelSignal?): String {
        val key = cfg.goKey.trim()
        if (key.isEmpty()) throw RuntimeException("ключ OpenCode Go не задан (Настройки → ИИ-саммари)")
        var mid = cfg.goModel.trim().ifEmpty { "qwen3.8-flash" }
        if (mid.contains('/')) mid = mid.substringAfter('/')
        var effort = cfg.goEffort.trim()
        if (mid.contains('#')) {
            val parts = mid.split('#', limit = 2)
            mid = parts[0]
            if (effort.isEmpty()) effort = parts[1]
        }
        val payload = JSONObject()
            .put("model", mid)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", body)))
            .put("stream", false)
            .put("max_tokens", GO_MAX_TOKENS)
        if (effort.isNotEmpty()) payload.put("reasoning_effort", effort)
        val headers = mapOf(
            "Authorization" to "Bearer $key",
            "User-Agent" to GO_UA,
            "x-opencode-session" to UUID.randomUUID().toString().replace("-", ""),
        )
        val (code, text) = post(ep.goChat, headers, payload, timeoutMs, signal) { e, t -> goHttpError(e, t) }
        if (code !in 200..299) throw goHttpError(code, text)
        val reply = parseObject(text) ?: throw RuntimeException("неожиданный ответ OpenCode Go")
        val out = extractContent(reply)
        if (out.isEmpty()) {
            val choice = reply.optJSONArray("choices")?.optJSONObject(0)
            val finish = choice?.optString("finish_reason", "").orEmpty()
            val reasoningLen = choice?.optJSONObject("message")?.optString("reasoning_content", "")?.length ?: 0
            val details = listOfNotNull(
                finish.takeIf { it.isNotEmpty() }?.let { "finish_reason=$it" },
                reasoningLen.takeIf { it > 0 }?.let { "reasoning=$it символов" },
            ).joinToString(", ")
            throw RuntimeException("пустой ответ модели OpenCode Go" + if (details.isEmpty()) "" else " ($details)")
        }
        return out
    }

    internal fun goHttpError(status: Int, raw: String): RuntimeException {
        val data = parseObject(raw)
        val err: JSONObject = when {
            data == null -> JSONObject()
            data.optJSONObject("error") != null -> data.optJSONObject("error")!!
            else -> data
        }
        val et = err.optString("type", "")
        val msg = err.optString("message", "").ifEmpty { data?.optString("message", "") ?: raw.take(200) }
        val low = (et + " " + msg).lowercase()
        val human = when {
            status == 401 || "auth" in low || "credential" in low ->
                "ключ отклонён (401) — проверьте ключ OpenCode Go в opencode.ai/console"
            status == 402 || "payment" in low || "subscription" in low ->
                "нет доступа по подписке (402) — проверьте тариф Go в opencode.ai/console"
            status == 403 || "region" in low ->
                "доступ запрещён (403) — модель недоступна для вашего региона/настроек приватности"
            status == 429 || "quota" in low || "usage limit" in low || "allowance" in low ->
                "лимит тарифа исчерпан (429) — см. Usage в opencode.ai/console"
            "unavailable" in low || "not found" in low ->
                "модель недоступна — выберите другую"
            else -> "ошибка OpenCode Go ($status): " + (msg.ifEmpty { et.ifEmpty { "неизвестно" } }).take(160)
        }
        return RuntimeException(human)
    }

    // ---------- Kimi Code API ----------

    private fun kimi(cfg: AiConfig, body: String, timeoutMs: Int, ep: Endpoints, signal: CancelSignal?): String {
        val key = cfg.kimiKey.trim()
        if (!validKimiKey(key)) {
            throw RuntimeException("ключ Kimi не задан или некорректен (Настройки → ИИ-саммари)")
        }
        val region = cfg.kimiRegion.trim().ifEmpty { "global" }
        val base = ep.kimi[region] ?: throw RuntimeException("неизвестный регион Kimi API: $region")
        val model = cfg.kimiModel.trim().ifEmpty { "k3-256k" }
        val payload = JSONObject()
            .put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", body)))
            .put("stream", false)
            .put("max_tokens", 8192)
            .put("thinking", JSONObject().put("type", "enabled"))
        val headers = mapOf(
            "Authorization" to "Bearer $key",
            "User-Agent" to "Kimi-Code-API-Integration",
        )
        val (code, text) = post("$base/chat/completions", headers, payload, timeoutMs, signal) { e, _ -> kimiHttpError(e) }
        if (code !in 200..299) throw kimiHttpError(code)
        val reply = parseObject(text) ?: throw RuntimeException("неожиданный ответ сервиса Kimi API")
        val choices = reply.optJSONArray("choices")
        if (choices == null || choices.length() != 1 || choices.optJSONObject(0) == null) {
            throw RuntimeException("неожиданный ответ сервиса Kimi API")
        }
        val choice = choices.optJSONObject(0)!!
        val message = choice.optJSONObject("message") ?: throw RuntimeException("неожиданный ответ сервиса Kimi API")
        if (message.has("tool_calls") || message.has("function_call")) {
            throw RuntimeException("модель вернула tool_call вместо текста")
        }
        if (choice.optString("finish_reason") != "stop") {
            throw RuntimeException("ответ оборвался (finish_reason != stop)")
        }
        val content = message.optString("content", "").trim()
        if (content.isEmpty()) throw RuntimeException("неожиданный ответ сервиса Kimi API")
        return content
    }

    private fun validKimiKey(key: String): Boolean =
        key.length in 16..4096 && key.all { it.code in 33..126 }

    internal fun kimiHttpError(status: Int): RuntimeException = RuntimeException(
        when (status) {
            401 -> "ключ отклонён (401) — проверьте ключ в Kimi Code Console"
            403 -> "доступ запрещён (403) — у ключа нет доступа к этой модели"
            429 -> "превышена квота (429) — попробуйте позже"
            400 -> "запрос отклонён (400) — проверьте модель и настройки"
            else -> "ошибка Kimi API (HTTP $status)"
        }
    )

    // ---------- OpenAI-совместимый сервер (Ollama, LM Studio, OpenCode server…) ----------

    internal fun normalizeServerUrl(raw: String): String {
        var u = raw.trim()
        if (u.isEmpty()) throw RuntimeException("не указан адрес сервера (Настройки → ИИ-саммари)")
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://$u"
        u = u.trimEnd('/')
        if (u.endsWith("/chat/completions")) return u
        if (u.endsWith("/v1")) return "$u/chat/completions"
        return "$u/v1/chat/completions"
    }

    /** Адрес списка моделей того же сервера: .../v1/chat/completions → .../v1/models. */
    internal fun normalizeServerModelsUrl(raw: String): String =
        normalizeServerUrl(raw).removeSuffix("/chat/completions") + "/models"

    private fun server(cfg: AiConfig, body: String, timeoutMs: Int, ep: Endpoints, signal: CancelSignal?): String {
        val url = normalizeServerUrl(cfg.serverUrl)
        val model = cfg.serverModel.trim().ifEmpty { "default" }
        val payload = JSONObject()
            .put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", body)))
            .put("stream", false)
            .put("max_tokens", 8192)
        val headers = HashMap<String, String>()
        val key = cfg.serverKey.trim()
        if (key.isNotEmpty()) headers["Authorization"] = "Bearer $key"
        val (code, text) = post(url, headers, payload, timeoutMs, signal) { e, _ ->
            RuntimeException("сервер ответил HTTP $e")
        }
        if (code !in 200..299) {
            val msg = parseErrorMessage(text)
            throw RuntimeException("ошибка сервера ($code)" + if (msg.isNotEmpty()) ": $msg" else "")
        }
        val reply = parseObject(text) ?: throw RuntimeException("неожиданный ответ сервера")
        val out = extractContent(reply)
        if (out.isEmpty()) throw RuntimeException("сервер вернул пустой ответ")
        return out
    }

    private fun parseErrorMessage(text: String): String {
        val obj = parseObject(text) ?: return text.take(160)
        return obj.optJSONObject("error")?.optString("message")
            ?: obj.optString("message")
            ?: obj.optString("error")
            ?: text.take(160)
    }

    // ---------- HTTP и разбор ответа ----------

    private fun post(
        url: String,
        headers: Map<String, String>,
        payload: JSONObject,
        timeoutMs: Int,
        signal: CancelSignal?,
        httpError: (Int, String) -> RuntimeException,
    ): Pair<Int, String> {
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw RuntimeException("неверный адрес: $url")
        }
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 30_000
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            signal?.register(conn)
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code in 301..308) throw RuntimeException("сервер перенаправил запрос (HTTP $code) — проверьте адрес")
            return code to text
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            if (signal?.cancelled == true) throw CancellationException("остановлено")
            throw e
        } catch (e: SocketTimeoutException) {
            if (signal?.cancelled == true) throw CancellationException("остановлено")
            throw RuntimeException("сервис не ответил вовремя")
        } catch (e: Exception) {
            if (signal?.cancelled == true) throw CancellationException("остановлено")
            throw RuntimeException("нет связи с сервисом: " + (e.message ?: e.javaClass.simpleName).take(120))
        } finally {
            signal?.unregister(conn)
            conn.disconnect()
        }
    }

    private fun get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
    ): Pair<Int, String> {
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw RuntimeException("неверный адрес: $url")
        }
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 30_000
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/json")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code in 301..308) throw RuntimeException("сервер перенаправил запрос (HTTP $code) — проверьте адрес")
            return code to text
        } catch (e: RuntimeException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw RuntimeException("сервис не ответил вовремя")
        } catch (e: Exception) {
            throw RuntimeException("нет связи с сервисом: " + (e.message ?: e.javaClass.simpleName).take(120))
        } finally {
            conn.disconnect()
        }
    }

    private fun parseObject(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (_: Exception) {
        null
    }

    private fun extractContent(reply: JSONObject): String {
        val choices = reply.optJSONArray("choices")
        if (choices == null || choices.length() == 0) return ""
        val message = choices.optJSONObject(0)?.optJSONObject("message") ?: return ""
        val content = message.opt("content")
        return when (content) {
            is String -> content.trim()
            is JSONArray -> {
                val sb = StringBuilder()
                for (i in 0 until content.length()) {
                    val part = content.optJSONObject(i)
                    if (part != null) sb.append(part.optString("text", ""))
                }
                sb.toString().trim()
            }
            else -> ""
        }
    }
}
