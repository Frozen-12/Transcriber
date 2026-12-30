package com.frozen12.transcriber

import com.frozen12.transcriber.engine.GigaAmEngine
import com.frozen12.transcriber.engine.TinyAsrEngine
import com.frozen12.transcriber.recorder.LivePcmQueue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DenoiseBenchmark {
    private val dir = File(requireNotNull(System.getProperty("denoise.dir"))).also { require(it.isDirectory) }
    private val props = File(requireNotNull(System.getProperty("transcriber.test.data")), "test.properties")
        .readLines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    private fun evaluate(engine: String, transcribe: (ShortArray, String) -> String) {
        val aospOnly = java.lang.Boolean.getBoolean("denoise.aospOnly")
        val modes = if (aospOnly) listOf("aosp") else listOf("raw", "gtcrn", "dpdfnet2")
        val output = if (aospOnly) "$engine-aosp.tsv" else "$engine.tsv"
        File(dir, output).bufferedWriter().use { out ->
            out.appendLine("id\tfilter\ttext")
            for (row in File(dir, "input.tsv").readLines().drop(1)) {
                val fields = row.split('\t')
                val id = fields[0]
                for (filter in modes) {
                    val bytes = File(dir, "$id-$filter.pcm").readBytes()
                    require(bytes.size == 2 * fields[7].toInt())
                    val samples = ShortArray(bytes.size / 2)
                    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                    val text = transcribe(samples, fields[1]).replace(Regex("\\s+"), " ").trim()
                    out.appendLine("$id\t$filter\t$text")
                }
            }
        }
    }

    @Test
    fun giga() {
        GigaAmEngine(File(props.getValue("gigaam.model.dir")), File(props.getValue("preprocessor")).readBytes(),
            File(props.getValue("gigaam.vad.dir")), threads = 4).use { engine ->
            evaluate("giga") { pcm, _ ->
                engine.transcribe(FloatArray(pcm.size) { pcm[it] / 32768f }).joinToString(" ") { it.text }
            }
        }
    }

    @Test
    fun tiny() {
        val dll = File(props.getValue("tinyasr.lib.dir"), "tinyasr_dll.dll")
        TinyAsrEngine(File(props.getValue("tinyasr.model.dir")), dll.absolutePath, threads = 4).use { engine ->
            engine.ensure()
            evaluate("tiny") { pcm, lang ->
                engine.openSession(lang, beam = 4, lowCpu = true).use { session ->
                    val errors = mutableListOf<String>()
                    // Batch replay runs without a microphone clock. Allow the entire clip to queue.
                    LivePcmQueue(pcm.size / 5120 + 1, { errors.add(it) }) { session.push(it) }.use { live ->
                        for (pos in pcm.indices step 1600) {
                            val chunk = pcm.copyOfRange(pos, minOf(pos + 1600, pcm.size))
                            live.offer(chunk, chunk.size)
                        }
                    }
                    check(errors.isEmpty()) { errors }
                    session.finish()
                }
            }
        }
    }
}
