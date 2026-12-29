package com.frozen12.transcriber

import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.engine.GigaAmEngine
import com.frozen12.transcriber.engine.Segment
import com.frozen12.transcriber.engine.TinyAsrEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Проверка движков на обычной JVM (Windows/Linux): те же Kotlin-классы, что и в Android-приложении,
 * но с десктопным onnxruntime и Windows-DLL TinyASR. Запуск:
 *   gradlew -Dtranscriber.test.data=<папка с test.properties> testDebugUnitTest
 * Без test.properties тесты движков пропускаются.
 */
class EngineJvmTest {

    private fun props(): Map<String, String>? {
        val dir = System.getProperty("transcriber.test.data") ?: return null
        val f = File(dir, "test.properties")
        if (!f.isFile) return null
        return f.readLines().filter { it.contains('=') }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    private fun pcm(path: String): FloatArray {
        val bytes = File(path).readBytes()
        val out = FloatArray(bytes.size / 4)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
        return out
    }

    @Test
    fun formatsMatchDesktop() {
        val segs = listOf(Segment(0.26, 0.86, "Привет."), Segment(5.47, 7.42, "Сегодня хорошая погода."))
        assertEquals("Привет. Сегодня хорошая погода.", Formats.plainText(segs))
        assertEquals("[0:00 – 0:01] Привет.\n[0:05 – 0:07] Сегодня хорошая погода.\n", Formats.structuredText(segs))
        assertEquals(
            "1\n00:00:00,260 --> 00:00:00,860\nПривет.\n\n2\n00:00:05,470 --> 00:00:07,420\nСегодня хорошая погода.\n",
            Formats.srt(segs)
        )
        assertEquals("1:02:03", Formats.fmtDur(3723.0))
        assertEquals("00:01:02,003", Formats.srtTs(62.0034))
    }

    @Test
    fun gigaamV4Russian() {
        val p = props(); assumeTrue("нет test.properties", p != null)
        val pre = File(p!!["preprocessor"]!!).readBytes()
        GigaAmEngine(File(p["gigaam.model.dir"]!!), pre, File(p["gigaam.vad.dir"]!!), threads = 4).use { eng ->
            val pcm = pcm(p["pcm.ru"]!!)
            val t0 = System.currentTimeMillis()
            val segs = eng.transcribe(pcm)
            val dt = (System.currentTimeMillis() - t0) / 1000.0
            println("GigaAM ru: %.2fs (%.1fx): ".format(dt, pcm.size / 16000.0 / dt) +
                segs.joinToString(" | ") { "[%.2f-%.2f] %s".format(it.start, it.end, it.text) })
            val full = segs.joinToString(" ") { it.text }
            assertEquals(4, segs.size)
            assertTrue(full, full.contains("Привет"))
            assertTrue(full, full.contains("проверка распознавания русской речи"))
            assertTrue(full, full.contains("Сегодня хорошая погода"))
            assertTrue(full, full.contains("идём в парк"))
            // как в эталонном onnx-asr: [0.32-0.93] … [7.71-8.99]
            assertEquals(0.32, segs[0].start, 0.12)
            assertEquals(8.99, segs.last().end, 0.15)
        }
    }

    @Test
    fun gigaamV4English() {
        val p = props(); assumeTrue("нет test.properties", p != null)
        val pre = File(p!!["preprocessor"]!!).readBytes()
        GigaAmEngine(File(p["gigaam.model.dir"]!!), pre, File(p["gigaam.vad.dir"]!!), threads = 4).use { eng ->
            val segs = eng.transcribe(pcm(p["pcm.en"]!!))
            val full = segs.joinToString(" ") { it.text }
            println("GigaAM en: $full")
            assertTrue(full, full.contains("Hello"))
            assertTrue(full, full.contains("English speech recognition"))
            assertTrue(full, full.contains("The weather is nice today"))
        }
    }

    @Test
    fun tinyAsrRussianAndAuto() {
        val p = props(); assumeTrue("нет test.properties", p != null)
        val dll = File(p!!["tinyasr.lib.dir"]!!, "tinyasr_dll.dll").absolutePath
        TinyAsrEngine(File(p["tinyasr.model.dir"]!!), libraryName = dll, threads = 4).use { eng ->
            eng.ensure { println(it) }
            val pcm = pcm(p["pcm.ru"]!!)
            val t0 = System.currentTimeMillis()
            val segs = eng.transcribe(pcm, "ru")
            val dt = (System.currentTimeMillis() - t0) / 1000.0
            println("TinyASR ru: %.2fs (%.1fx): ".format(dt, pcm.size / 16000.0 / dt) +
                segs.joinToString(" | ") { "[%.2f-%.2f] %s".format(it.start, it.end, it.text) })
            val full = segs.joinToString(" ") { it.text }
            assertEquals(3, segs.size)
            assertTrue(full, full.contains("Привет"))
            assertTrue(full, full.contains("проверка распознавания русской речи"))
            assertTrue(full, full.contains("идём в парк"))
            assertTrue(segs[0].start > 0.1 && segs[0].end < 1.0)

            // «Авто»: русская речь → ru
            val auto = eng.transcribe(pcm, null).joinToString(" ") { it.text }
            assertTrue(auto, auto.contains("проверка распознавания"))
        }
    }

    @Test
    fun tinyAsrEnglishAuto() {
        val p = props(); assumeTrue("нет test.properties", p != null)
        val dll = File(p!!["tinyasr.lib.dir"]!!, "tinyasr_dll.dll").absolutePath
        TinyAsrEngine(File(p["tinyasr.model.dir"]!!), libraryName = dll, threads = 4).use { eng ->
            eng.ensure { }
            val pcm = pcm(p["pcm.en"]!!)
            val auto = eng.transcribe(pcm, null).joinToString(" ") { it.text }
            println("TinyASR en auto: $auto")
            assertTrue(auto, auto.contains("English speech recognition"))
            assertTrue(auto, auto.contains("The weather is nice today"))
        }
    }
}
