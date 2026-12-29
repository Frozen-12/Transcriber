package com.frozen12.transcriber.engine

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.UUID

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

/**
 * Запрос саммари к нейросети — те же провайдеры и контракты, что в настольной версии:
 * OpenCode Go (API-ключ, opencode.ai), Kimi Code API (api.kimi.ai / api.kimi.com) и
 * произвольный OpenAI-совместимый сервер (Ollama, LM Studio, OpenCode server и т.п.).
 */
object AiSummary {
    const val DEFAULT_AI_PROMPT = "Сделай структурированный конспект: основные тезисы, принятые решения, " +
        "поручения с ответственными. Отвечай по-русски. Не используй в выводе " +
        "разделители \"*\", \"|\", \"#\". Используй простые текстовые подзаголовки " +
        "с двоеточием, без ## и ###."

    const val GO_URL = "https://opencode.ai/inference/go/openai/v1/chat/completions"
    private const val GO_UA = "Transcriber-Android/1.0 (+https://github.com/Frozen-12/Transcriber)"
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

    /** Отправить текст на саммари; вернуть ответ модели. Ошибка — RuntimeException с понятной причиной. */
    fun summarize(cfg: AiConfig, transcript: String, timeoutMs: Int = 900_000): String {
        val prompt = cfg.prompt.trim().ifEmpty { DEFAULT_AI_PROMPT }
        val body = if (prompt.isNotEmpty()) prompt + "\n\n" + transcript else transcript
        return when (cfg.provider) {
            "kimi" -> kimi(cfg, body, timeoutMs)
            "server" -> server(cfg, body, timeoutMs)
            else -> go(cfg, body, timeoutMs)
        }
    }

    // ---------- OpenCode Go ----------

    private fun go(cfg: AiConfig, body: String, timeoutMs: Int): String {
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
            .put("max_tokens", 8192)
        if (effort.isNotEmpty()) payload.put("reasoning_effort", effort)
        val headers = mapOf(
            "Authorization" to "Bearer $key",
            "User-Agent" to GO_UA,
            "x-opencode-session" to UUID.randomUUID().toString().replace("-", ""),
        )
        val (code, text) = post(GO_URL, headers, payload, timeoutMs) { e, t -> goHttpError(e, t) }
        if (code !in 200..299) throw goHttpError(code, text)
        val reply = parseObject(text) ?: throw RuntimeException("неожиданный ответ OpenCode Go")
        val out = extractContent(reply)
        if (out.isEmpty()) throw RuntimeException("пустой ответ модели OpenCode Go")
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

    private fun kimi(cfg: AiConfig, body: String, timeoutMs: Int): String {
        val key = cfg.kimiKey.trim()
        if (!validKimiKey(key)) {
            throw RuntimeException("ключ Kimi не задан или некорректен (Настройки → ИИ-саммари)")
        }
        val region = cfg.kimiRegion.trim().ifEmpty { "global" }
        val base = KIMI_ENDPOINTS[region] ?: throw RuntimeException("неизвестный регион Kimi API: $region")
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
        val (code, text) = post("$base/chat/completions", headers, payload, timeoutMs) { e, _ -> kimiHttpError(e) }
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

    private fun server(cfg: AiConfig, body: String, timeoutMs: Int): String {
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
        val (code, text) = post(url, headers, payload, timeoutMs) { e, _ ->
            RuntimeException("сервер ответил HTTP $e")
        }
        if (code !in 200..299) {
            val obj = parseObject(text)
            val msg = obj?.optJSONObject("error")?.optString("message")
                ?: obj?.optString("message")
                ?: text.take(160)
            throw RuntimeException("ошибка сервера ($code): $msg")
        }
        val reply = parseObject(text) ?: throw RuntimeException("неожиданный ответ сервера")
        val out = extractContent(reply)
        if (out.isEmpty()) throw RuntimeException("сервер вернул пустой ответ")
        return out
    }

    // ---------- HTTP и разбор ответа ----------

    private fun post(
        url: String,
        headers: Map<String, String>,
        payload: JSONObject,
        timeoutMs: Int,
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
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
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
