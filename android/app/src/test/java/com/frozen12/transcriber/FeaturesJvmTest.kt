package com.frozen12.transcriber

import com.frozen12.transcriber.audio.WavParser
import com.frozen12.transcriber.engine.AiConfig
import com.frozen12.transcriber.engine.AiSummary
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.engine.ProcessedRecord
import com.frozen12.transcriber.engine.ProcessedStore
import com.frozen12.transcriber.engine.PromptTemplates
import com.frozen12.transcriber.engine.excerptFrom
import com.frozen12.transcriber.engine.Segment
import com.frozen12.transcriber.engine.SpeakerLabeler
import com.frozen12.transcriber.engine.SpeakerSpan
import com.frozen12.transcriber.engine.TinyAsrEngine
import com.frozen12.transcriber.recorder.LocalRecordings
import com.frozen12.transcriber.recorder.LivePcmQueue
import com.frozen12.transcriber.recorder.WavFileWriter
import com.frozen12.transcriber.ui.ProcessingIndicator
import com.frozen12.transcriber.ui.processingIndicator
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Тесты новых возможностей: WAV-запись диктофона, потоковая расшифровка TinyASR, ИИ-саммари. */
class FeaturesJvmTest {

    private fun props(): Map<String, String>? {
        val dir = System.getProperty("transcriber.test.data") ?: return null
        val f = File(dir, "test.properties")
        if (!f.isFile) return null
        return f.readLines().filter { it.contains('=') }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    private fun pcmFile(path: String): FloatArray {
        val bytes = File(path).readBytes()
        val out = FloatArray(bytes.size / 4)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
        return out
    }

    @Test
    fun wavWriterRoundTrip() {
        val f = File.createTempFile("rec_", ".wav")
        try {
            val samples = FloatArray(16000) { (0.5 * sin(2 * PI * 440.0 * it / 16000.0)).toFloat() }
            WavFileWriter(f, 16000).use { w ->
                w.write(samples, 8000)
                w.write(samples.copyOfRange(8000, 16000))
                assertEquals(16000L, w.samplesWritten)
            }
            assertTrue(WavParser.looksLikeWav(f.readBytes().copyOf(12)))
            val (mono, rate) = WavParser.parse(f.readBytes())
            assertEquals(16000, rate)
            assertEquals(16000, mono.size)
            for (i in intArrayOf(0, 100, 8000, 15999)) {
                assertTrue("i=$i", abs(mono[i] - samples[i]) < 1e-3f)
            }
        } finally {
            f.delete()
        }
    }

    @Test
    fun tinyAsrStreamingSession() {
        val p = props(); assumeTrue("нет test.properties", p != null)
        val dll = File(p!!["tinyasr.lib.dir"]!!, "tinyasr_dll.dll").absolutePath
        TinyAsrEngine(File(p["tinyasr.model.dir"]!!), libraryName = dll, threads = 4).use { eng ->
            eng.ensure { }
            eng.openSession("ru", beam = 4, lowCpu = true).use { s ->
                val pcm = pcmFile(p["pcm.ru"]!!)
                val snapshots = ArrayList<String>()
                val errors = ArrayList<String>()
                // Тест подаёт всю фразу без пауз между чтениями микрофона.
                LivePcmQueue(pcm.size / 5120 + 1, { errors.add(it) }) { snapshots.add(s.push(it)) }.use { live ->
                    for (pos in pcm.indices step 1600) {
                        val n = minOf(1600, pcm.size - pos)
                        val audio = ShortArray(n) { (pcm[pos + it] * 32768).toInt().coerceIn(-32768, 32767).toShort() }
                        live.offer(audio, n)
                    }
                }
                assertTrue(errors.toString(), errors.isEmpty())
                val fin = s.finish()
                val nonEmpty = snapshots.filter { it.isNotEmpty() }
                println("TinyASR live: промежуточных обновлений ${nonEmpty.size}/${snapshots.size}; " +
                    "первое: ${nonEmpty.firstOrNull()}; финальное: $fin; язык=${s.currentLang}")
                assertTrue("не было промежуточного текста", nonEmpty.isNotEmpty())
                // промежуточный текст появляется ещё до конца записи
                assertTrue(nonEmpty.first().length < fin.length || nonEmpty.size > 1)
                assertTrue(fin, fin.contains("Привет", ignoreCase = true))
                assertTrue(fin, fin.contains("проверка распознавания", ignoreCase = true))
                assertTrue(fin, fin.contains("идём в парк", ignoreCase = true))
                assertEquals("ru", s.currentLang)
            }
        }
    }

    @Test
    fun aiSummaryOpenAiCompatibleServer() {
        val requests = ArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            requests.add(body)
            val reply = JSONObject()
                .put("choices", JSONArray().put(
                    JSONObject().put("message", JSONObject().put("role", "assistant")
                        .put("content", "КОНСПЕКТ: тезисы\nрешения")))
                )
            val bytes = reply.toString().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val cfg = AiConfig(
                enabled = true, provider = "server", serverUrl = "http://127.0.0.1:$port",
                serverModel = "test-model", prompt = "Сделай конспект",
            )
            val out = AiSummary.summarize(cfg, "Привет мир")
            assertEquals("КОНСПЕКТ: тезисы\nрешения", out)
            val req = JSONObject(requests[0])
            assertEquals("test-model", req.getString("model"))
            assertEquals("Сделай конспект\n\nПривет мир",
                req.getJSONArray("messages").getJSONObject(0).getString("content"))
        } finally {
            server.stop(0)
        }
        assertEquals("http://127.0.0.1:1234/v1/chat/completions", AiSummary.normalizeServerUrl("127.0.0.1:1234"))
        assertEquals("http://127.0.0.1:11434/v1/chat/completions", AiSummary.normalizeServerUrl("http://127.0.0.1:11434/"))
        assertEquals("https://x/v1/chat/completions", AiSummary.normalizeServerUrl("https://x/v1"))
        assertEquals("https://x/y/chat/completions", AiSummary.normalizeServerUrl("https://x/y/chat/completions"))
    }

    @Test
    fun aiSummaryServerErrors() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            val bytes = "{\"error\":{\"message\":\"boom\"}}".toByteArray()
            ex.sendResponseHeaders(500, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val cfg = AiConfig(provider = "server", serverUrl = "http://127.0.0.1:${server.address.port}", serverModel = "m")
            val err = runCatching { AiSummary.summarize(cfg, "текст") }.exceptionOrNull()
            assertTrue("$err", err?.message?.contains("ошибка сервера (500)") == true)
            assertTrue("$err", err?.message?.contains("boom") == true)
        } finally {
            server.stop(0)
        }
        val noKey = runCatching { AiSummary.summarize(AiConfig(provider = "go", goKey = ""), "текст") }.exceptionOrNull()
        assertTrue(noKey?.message?.contains("ключ OpenCode Go не задан") == true)
        assertTrue(AiSummary.goHttpError(401, "{}").message!!.contains("401"))
        assertTrue(AiSummary.goHttpError(402, "{}").message!!.contains("402"))
        assertTrue(AiSummary.goHttpError(429, "{}").message!!.contains("лимит"))
        assertTrue(AiSummary.kimiHttpError(401).message!!.contains("401"))
        val emptyUrl = runCatching { AiSummary.summarize(AiConfig(provider = "server", serverUrl = ""), "т") }.exceptionOrNull()
        assertTrue(emptyUrl?.message?.contains("не указан адрес") == true)
    }

    private fun jsonResponse(ex: com.sun.net.httpserver.HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    @Test
    fun aiModelCatalogsAndConnectionTest() {
        val headersSeen = HashMap<String, String>()
        val bodies = HashMap<String, String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.createContext("/go/v1/models") { ex ->
            headersSeen["go_auth"] = ex.requestHeaders.getFirst("Authorization") ?: ""
            headersSeen["go_ua"] = ex.requestHeaders.getFirst("User-Agent") ?: ""
            jsonResponse(
                ex, 200,
                """{"data":[
                  {"id":"qwen3.8-flash","capabilities":{"reasoning":{"effort":["low","high"]}}},
                  {"id":"kimi-k3","capabilities":{"reasoning":{"effort":{"values":["low","max"]}}}},
                  {"id":"other-model"}]}""",
            )
        }
        server.createContext("/go/openai/v1/chat/completions") { ex ->
            headersSeen["go_session"] = ex.requestHeaders.getFirst("x-opencode-session") ?: ""
            bodies["go_chat"] = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            jsonResponse(ex, 200, """{"choices":[{"message":{"role":"assistant","content":"{\"ok\":true}"}}]}""")
        }
        server.createContext("/kimi-global/models") { ex ->
            headersSeen["kimi_auth"] = ex.requestHeaders.getFirst("Authorization") ?: ""
            jsonResponse(
                ex, 200,
                """{"data":[{"id":"k3-256k"},{"id":"unknown-model"},{"id":"kimi-for-coding"},{"id":"k3-256k"}]}""",
            )
        }
        server.createContext("/kimi-global/chat/completions") { ex ->
            bodies["kimi_chat"] = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            jsonResponse(ex, 200, """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"{\"ok\":true}"}}]}""")
        }
        server.createContext("/v1/models") { ex ->
            jsonResponse(ex, 200, """{"object":"list","data":[{"id":"stub-model"},{"id":"llama3"}]}""")
        }
        server.createContext("/v1/chat/completions") { ex ->
            bodies["srv_chat"] = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            jsonResponse(ex, 200, """{"choices":[{"message":{"role":"assistant","content":"ok"}}]}""")
        }
        server.createContext("/bad/go/v1/models") { ex -> jsonResponse(ex, 401, """{"error":{"message":"bad key"}}""") }
        server.createContext("/nomodels/v1/models") { ex -> jsonResponse(ex, 404, """{"error":"not found"}""") }
        server.start()
        val ep = AiSummary.Endpoints(
            goChat = "http://127.0.0.1:$port/go/openai/v1/chat/completions",
            goModels = "http://127.0.0.1:$port/go/v1/models",
            kimi = mapOf(
                "global" to "http://127.0.0.1:$port/kimi-global",
                "mainland-cn" to "http://127.0.0.1:$port/kimi-cn",
            ),
        )
        try {
            val goCatalog = AiSummary.fetchGoCatalog("test-go-key", 10_000, ep)
            assertEquals(listOf("qwen3.8-flash", "kimi-k3", "other-model"), goCatalog.map { it.id })
            assertEquals(listOf("low", "high"), goCatalog[0].efforts)
            assertEquals(listOf("low", "max"), goCatalog[1].efforts)
            assertEquals("Bearer test-go-key", headersSeen["go_auth"])
            assertTrue(headersSeen["go_ua"]!!.startsWith("Transcriber-Android/"))

            val kimiModels = AiSummary.fetchKimiModels("kimi-key-1234567890", "global", 10_000, ep)
            assertEquals(listOf("k3-256k", "kimi-for-coding"), kimiModels.map { it.id })
            assertEquals("Bearer kimi-key-1234567890", headersSeen["kimi_auth"])

            val srvModels = AiSummary.fetchServerModels("http://127.0.0.1:$port", "")
            assertEquals(listOf("stub-model", "llama3"), srvModels.map { it.id })
            assertEquals(
                listOf("qwen2.5:7b"),
                AiSummary.parseServerModels("""{"models":[{"name":"qwen2.5:7b"}]}""").map { it.id },
            )
            assertTrue(AiSummary.parseGoCatalog("not json").isEmpty())

            val goTest = AiSummary.testConnection(
                AiConfig(provider = "go", goKey = "test-go-key", goModel = "qwen3.8-flash"), 10_000, ep,
            )
            assertTrue(goTest.message, goTest.ok)
            assertEquals(3, goTest.models?.size)
            assertTrue(goTest.message, goTest.message.contains("OpenCode Go") && goTest.message.contains("qwen3.8-flash"))
            val goReq = JSONObject(bodies["go_chat"]!!)
            assertEquals("qwen3.8-flash", goReq.getString("model"))
            assertEquals(AiSummary.GO_MAX_TOKENS, goReq.getInt("max_tokens"))
            assertTrue(AiSummary.GO_MAX_TOKENS >= 32_768)
            assertEquals(AiSummary.TEST_PROMPT, goReq.getJSONArray("messages").getJSONObject(0).getString("content"))
            assertTrue(!headersSeen["go_session"].isNullOrEmpty())

            val kimiTest = AiSummary.testConnection(
                AiConfig(provider = "kimi", kimiKey = "kimi-key-1234567890", kimiRegion = "global", kimiModel = "k3-256k"),
                10_000, ep,
            )
            assertTrue(kimiTest.message, kimiTest.ok)
            assertEquals(listOf("k3-256k", "kimi-for-coding"), kimiTest.models?.map { it.id })
            val kimiReq = JSONObject(bodies["kimi_chat"]!!)
            assertEquals("k3-256k", kimiReq.getString("model"))
            assertEquals("enabled", kimiReq.getJSONObject("thinking").getString("type"))
            assertEquals(AiSummary.TEST_PROMPT, kimiReq.getJSONArray("messages").getJSONObject(0).getString("content"))

            // Сервер: модель не выбрана — тест берёт первую модель из списка /v1/models.
            val srvTest = AiSummary.testConnection(
                AiConfig(provider = "server", serverUrl = "http://127.0.0.1:$port"), 10_000, ep,
            )
            assertTrue(srvTest.message, srvTest.ok)
            assertEquals(listOf("stub-model", "llama3"), srvTest.models?.map { it.id })
            assertEquals("stub-model", JSONObject(bodies["srv_chat"]!!).getString("model"))
            assertTrue(srvTest.message, srvTest.message.contains("stub-model"))

            val badKey = runCatching {
                AiSummary.fetchGoCatalog("x", 10_000, ep.copy(goModels = "http://127.0.0.1:$port/bad/go/v1/models"))
            }.exceptionOrNull()
            assertTrue("$badKey", badKey?.message?.contains("не принят каталогом (401)") == true)
            val noModels = runCatching { AiSummary.fetchServerModels("http://127.0.0.1:$port/nomodels", "") }.exceptionOrNull()
            assertTrue("$noModels", noModels?.message?.contains("HTTP 404") == true && noModels.message!!.contains("вручную"))
            val badKimi = runCatching { AiSummary.fetchKimiModels("short", "global", 10_000, ep) }.exceptionOrNull()
            assertTrue("$badKimi", badKimi?.message?.contains("некорректен") == true)

            assertEquals("http://127.0.0.1:11434/v1/models", AiSummary.normalizeServerModelsUrl("http://127.0.0.1:11434"))
            assertEquals("https://x/y/models", AiSummary.normalizeServerModelsUrl("https://x/y/chat/completions"))
            assertEquals("https://x/v1/models", AiSummary.normalizeServerModelsUrl("https://x/v1"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun speakerFormatsAndLabeler() {
        val segs = listOf(
            Segment(0.0, 2.4, "Привет всем"),
            Segment(2.4, 5.0, "Как дела"),
            Segment(5.0, 8.0, "Привет"),
            Segment(8.0, 10.0, "Нормально"),
        )
        val spans = listOf(SpeakerSpan(0.0, 5.2, 7), SpeakerSpan(5.1, 10.0, 3))
        val labeled = SpeakerLabeler.label(segs, spans)
        assertEquals(listOf(0, 0, 1, 1), labeled.map { it.speaker })
        assertEquals(
            "Участник 1: Привет всем Как дела\nУчастник 2: Привет Нормально",
            Formats.plainText(labeled),
        )
        assertEquals(
            "[0:00 – 0:02] Участник 1: Привет всем\n[0:02 – 0:05] Участник 1: Как дела\n" +
                "[0:05 – 0:08] Участник 2: Привет\n[0:08 – 0:10] Участник 2: Нормально\n",
            Formats.structuredText(labeled),
        )
        assertTrue(Formats.srt(labeled).contains("1\n00:00:00,000 --> 00:00:02,400\nУчастник 1: Привет всем\n"))
        // без участников формат не меняется
        assertEquals("Привет всем Как дела", Formats.plainText(segs.take(2)))
        // пересечение с чужим span важнее порядка: фраза 5.0–8.0 попадает к участнику 2 (3 → номер 2)
        assertTrue(Formats.plainText(labeled).contains("Участник 2: Привет Нормально"))
    }

    @Test
    fun aiSummaryTopicAndCancel() {
        val bodies = ArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            bodies.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            jsonResponse(
                ex, 200,
                """{"choices":[{"message":{"role":"assistant","content":"Тема: Согласование бюджета\n\nОсновные тезисы: обсудили план.\nУчастники: Участник 1 — руководитель, Участник 2 — разработчик."}}]}""",
            )
        }
        server.start()
        try {
            val cfg = AiConfig(
                enabled = true, provider = "server", serverUrl = "http://127.0.0.1:${server.address.port}",
                serverModel = "stub", prompt = "Сделай конспект",
            )
            val res = AiSummary.summarizeWithTopic(cfg, "Участник 1: Привет")
            assertEquals("Согласование бюджета", res.topic)
            assertEquals(
                "Основные тезисы: обсудили план.\nУчастники: Участник 1 — руководитель, Участник 2 — разработчик.",
                res.text,
            )
            val req = JSONObject(bodies[0])
            val content = req.getJSONArray("messages").getJSONObject(0).getString("content")
            assertTrue(content.contains("Сделай конспект"))
            assertTrue(content.contains(AiSummary.TOPIC_INSTRUCTION))
            assertTrue(content.endsWith("Участник 1: Привет"))
        } finally {
            server.stop(0)
        }
        val (topic, body) = AiSummary.splitTopic("Основные тезисы: коротко о встрече. Второе предложение.")
        assertEquals("Основные тезисы коротко о встрече", topic)
        assertTrue(body.startsWith("Основные тезисы"))
        assertEquals("План релиза", AiSummary.splitTopic("**Тема:** «План релиза»\n\nКонспект").first)
        assertEquals("Согласование бюджета 2026", AiSummary.sanitizeTopic("  Согласование: <бюджета> / 2026 * #  "))
        assertTrue(AiSummary.sanitizeTopic("а".repeat(100)).length <= 60)
    }

    @Test
    fun promptTemplatesCoverSituations() {
        val all = PromptTemplates.ALL
        assertEquals("universal", all.first().id)
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertEquals(all.size, all.map { it.title }.toSet().size)
        // универсальный шаблон — прежний промпт по умолчанию (совместимость с сохранёнными настройками)
        assertEquals(AiSummary.DEFAULT_AI_PROMPT, PromptTemplates.ALL.first().prompt)
        assertTrue(all.all { it.prompt.contains("Отвечай по-русски") && it.hint.isNotBlank() })
        val ids = all.map { it.id }.toSet()
        assertTrue(ids.containsAll(setOf("universal", "protocol", "followup", "dialogue", "boss", "client", "lecture", "tasks")))
        val protocol = PromptTemplates.byId("protocol")!!
        assertTrue(protocol.prompt.contains("протокол заседания"))
        assertTrue(protocol.prompt.contains("Постановили"))
        assertTrue(PromptTemplates.byId("followup")!!.prompt.contains("фоллоу-ап"))
        assertTrue(PromptTemplates.byId("dialogue")!!.prompt.contains("нескольких собеседников"))
        assertTrue(PromptTemplates.byId("boss")!!.prompt.contains("руководителем"))
        // каждый шаблон — отдельный текст, чтобы выбор однозначно определялся по тексту промпта
        assertEquals(all.size, all.map { it.prompt.trim() }.toSet().size)
        for (t in all) {
            assertEquals(t.id, PromptTemplates.idForPrompt(t.prompt))
            assertEquals(t.id, PromptTemplates.resolve(t.id, t.prompt))
        }
        val custom = "Мой особый промпт"
        assertEquals(PromptTemplates.CUSTOM_ID, PromptTemplates.idForPrompt(custom))
        assertEquals(PromptTemplates.CUSTOM_ID, PromptTemplates.resolve("custom", PromptTemplates.byId("protocol")!!.prompt))
        // сохранённый старый промпт без id шаблона определяется по тексту, изменённый — становится «своим»
        assertEquals("protocol", PromptTemplates.resolve(null, protocol.prompt))
        assertEquals("universal", PromptTemplates.resolve(null, AiSummary.DEFAULT_AI_PROMPT))
        assertEquals(PromptTemplates.CUSTOM_ID, PromptTemplates.resolve("universal", custom))
    }

    @Test
    fun localRecordingsDurationAndSanitize() {
        val dir = File.createTempFile("recs_", "").let { f -> f.delete(); f.mkdirs(); f }
        try {
            val f = File(dir, "Запись 2026-12-29 18-10-40.wav")
            WavFileWriter(f, 16000).use { w -> w.write(FloatArray(16000) { 0.1f }) }
            assertEquals(1.0, LocalRecordings.wavDurationSec(f), 0.02)
            val list = LocalRecordings.list(dir)
            assertEquals(1, list.size)
            assertEquals("Запись 2026-12-29 18-10-40.wav", list[0].name)
            assertEquals(1.0, list[0].durationSec, 0.02)
            assertEquals("Отчёт за март 2026", LocalRecordings.sanitizeStem("  Отчёт: за <март>? / 2026.wav "))
            assertEquals("", LocalRecordings.sanitizeStem("  ...  "))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun processedStoreRoundTripAndMeetingSummary() {
        val dir = File.createTempFile("processed_", "").let { f -> f.delete(); f.mkdirs(); f }
        try {
            val file = File(dir, "processed_records.json")
            assertTrue(ProcessedStore.load(file).isEmpty())
            val a = ProcessedRecord(
                id = "id-1", sourceKey = "file:///rec/Запись 1.wav", sourcePath = "/rec/Запись 1.wav",
                name = "Запись 1.wav", topic = "Согласование бюджета", durationSec = 61.5, realSec = 4.2,
                processedAt = 1000L, resultText = "Участник 1: привет", aiText = "Тема: Согласование бюджета\n\nИтог: обсудили бюджет.",
                aiFile = "Download/Transcriber/Запись 1 — Согласование бюджета.ai.txt",
                txtFile = "Download/Transcriber/Запись 1 — Согласование бюджета.txt", isRecording = true,
            )
            val b = ProcessedRecord(
                id = "id-2", sourceKey = "content://docs/meeting.mp3", name = "meeting.mp3",
                processedAt = 2000L, resultText = "Короткая расшифровка", srtText = "1\n00:00:00,000 --> 00:00:01,000\nПривет\n",
            )
            ProcessedStore.save(file, listOf(a, b))
            val loaded = ProcessedStore.load(file)
            assertEquals(listOf(b, a), loaded)
            assertEquals("Согласование бюджета", loaded[1].displayTitle())
            assertEquals("Запись 1 — Согласование бюджета", loaded[1].resultBaseName())
            assertTrue(loaded[1].hasAi())
            assertEquals("Итог: обсудили бюджет.", loaded[1].meetingSummary())
            assertEquals("meeting", loaded[0].displayTitle())
            assertEquals("Короткая расшифровка", loaded[0].meetingSummary())
            assertEquals("", excerptFrom("Тема: Встреча\n\n"))
            assertTrue(excerptFrom("Тема: Встреча\n\nПервый тезис. Второй тезис.", 20).endsWith("…"))
            // повреждённый файл не роняет загрузку
            file.writeText("{не json", Charsets.UTF_8)
            assertTrue(ProcessedStore.load(file).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun processingIndicatorShowsStagesAndAnimatedState() {
        assertEquals(null, processingIndicator(false, null, null, "GigaAM-v4", null))
        // загрузка модели до появления активного элемента — анимированный индикатор
        assertEquals(
            ProcessingIndicator("Подготовка модели · GigaAM-v4…", null),
            processingIndicator(true, null, "Подготовка модели", "GigaAM-v4", null),
        )
        // скачивание модели — измеримый прогресс
        assertEquals(
            ProcessingIndicator("Скачивание модели · 35%", 0.35f),
            processingIndicator(true, 0.35f, "Подготовка модели", "GigaAM-v4", null),
        )
        // декодирование и первый сегмент — этап без процентов
        assertEquals(
            ProcessingIndicator("Декодирование аудио…", null),
            processingIndicator(true, null, "Декодирование аудио", "GigaAM-v4", 0f),
        )
        assertEquals(
            ProcessingIndicator("Распознавание…", null),
            processingIndicator(true, null, "Распознавание", "GigaAM-v4", 0f),
        )
        // пошли проценты распознавания
        assertEquals(
            ProcessingIndicator("Распознавание · 42%", 0.42f),
            processingIndicator(true, null, "Распознавание", "GigaAM-v4", 0.42f),
        )
        assertEquals(
            ProcessingIndicator("Определение участников · 80%", 0.8f),
            processingIndicator(true, null, "Определение участников", "GigaAM-v4", 0.8f),
        )
        // ИИ-саммари — без процентов, чтобы не показывать ложные 100%
        assertEquals(
            ProcessingIndicator("ИИ-саммари…", null),
            processingIndicator(true, null, "ИИ-саммари", "GigaAM-v4", 1f),
        )
    }
}
