package com.frozen12.transcriber

import com.frozen12.transcriber.engine.AiConfig
import com.frozen12.transcriber.engine.AiSummary
import com.frozen12.transcriber.engine.summaryTextFromTranscript
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class SummaryOnlyJvmTest {
    @Test fun structuredTranscriptLosesTimestampsButKeepsSpeakers() {
        val raw = "[0:00 – 0:01] Я: Привет.\n[0:02 – 0:03] Собеседник: Да.\n[1:02:03 – 1:02:05] Участник 2: Пока."
        assertEquals(
            "Я: Привет.\nСобеседник: Да.\nУчастник 2: Пока.",
            summaryTextFromTranscript(raw),
        )
    }

    @Test fun plainTranscriptIsReadyForSummaryAndEmptyIsRejected() {
        val plain = "Участник 1: Привет.\nУчастник 2: Да."
        assertEquals(plain, summaryTextFromTranscript(plain))
        assertEquals("", summaryTextFromTranscript("   \n"))
        assertEquals("", summaryTextFromTranscript(null))
    }

    @Test fun oneLineTopicAndSummaryBothSurviveParsing() {
        val (topic, body) = AiSummary.splitTopic(
            "Тема: Согласование бюджета. Итог встречи: обсудили поставку.\nСледующие шаги: отправить договор.",
        )
        assertEquals("Согласование бюджета", topic)
        assertEquals(
            "Итог встречи: обсудили поставку.\nСледующие шаги: отправить договор.",
            body,
        )
        val (onlyTopic, nonEmptyBody) = AiSummary.splitTopic("Тема: План релиза")
        assertEquals("План релиза", onlyTopic)
        assertEquals("План релиза", nonEmptyBody)
    }

    @Test fun headingOnlyResponseRetriesWithoutTopicInstruction() {
        retriesWithoutTopicInstruction(first = "Тема: Согласование бюджета")
    }

    @Test fun emptyProviderContentRetriesWithoutTopicInstruction() {
        retriesWithoutTopicInstruction(first = "")
    }

    private fun retriesWithoutTopicInstruction(first: String) {
        val bodies = ArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            bodies.add(ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val content = if (bodies.size == 1) first
            else "Обсудили поставку.\nИван пришлёт договор в пятницу."
            val json = org.json.JSONObject().put("choices", org.json.JSONArray().put(
                org.json.JSONObject().put("message", org.json.JSONObject()
                    .put("role", "assistant").put("content", content)),
            )).toString()
            val bytes = json.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val cfg = AiConfig(
                enabled = true, provider = "server",
                serverUrl = "http://127.0.0.1:${server.address.port}",
                serverModel = "stub", prompt = "Сделай конспект",
            )
            val res = AiSummary.summarizeWithTopic(cfg, "Я: Привет")
            if (first.startsWith("Тема:")) assertEquals("Согласование бюджета", res.topic)
            assertTrue(res.text.contains("Обсудили поставку"))
            assertTrue(res.text.contains("Иван пришлёт договор"))
            assertEquals(2, bodies.size)
            fun promptOf(i: Int) = org.json.JSONObject(bodies[i])
                .getJSONArray("messages").getJSONObject(0).getString("content")
            assertTrue(promptOf(0).contains(AiSummary.TOPIC_INSTRUCTION))
            assertTrue(!promptOf(1).contains(AiSummary.TOPIC_INSTRUCTION))
        } finally {
            server.stop(0)
        }
    }
}
