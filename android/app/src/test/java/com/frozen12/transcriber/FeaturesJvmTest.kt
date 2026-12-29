package com.frozen12.transcriber

import com.frozen12.transcriber.audio.WavParser
import com.frozen12.transcriber.engine.AiConfig
import com.frozen12.transcriber.engine.AiSummary
import com.frozen12.transcriber.engine.TinyAsrEngine
import com.frozen12.transcriber.recorder.WavFileWriter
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
                val chunk = 5120
                val snapshots = ArrayList<String>()
                var pos = 0
                while (pos < pcm.size) {
                    val n = minOf(chunk, pcm.size - pos)
                    snapshots.add(s.push(pcm.copyOfRange(pos, pos + n)))
                    pos += n
                }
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
}
