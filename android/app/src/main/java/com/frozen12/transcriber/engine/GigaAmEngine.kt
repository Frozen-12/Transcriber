package com.frozen12.transcriber.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * GigaAM-v4 (RNN-T с E2E-головой, INT8) на ONNX Runtime: порт пайплайна onnx-asr
 * (istupakov/gigaam-v4-onnx) на Kotlin. Модель работает на процессоре.
 *
 * Файлы в [modelDir]: config.json, v4_rnnt_encoder.int8.onnx, v4_rnnt_e2e_decoder.int8.onnx,
 * v4_rnnt_e2e_joint.int8.onnx, v4_rnnt_e2e_vocab.txt; [vadDir]: silero_vad.onnx.
 * [preprocessorBytes] — граф gigaam_v4.onnx (лог-мел препроцессор из onnx-asr, 44 КБ).
 */
class GigaAmEngine(
    modelDir: File,
    preprocessorBytes: ByteArray,
    vadDir: File = modelDir,
    threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4),
) : AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val preprocessor: OrtSession = env.createSession(preprocessorBytes, opts)
    private val encoder: OrtSession = env.createSession(File(modelDir, ENCODER).absolutePath, opts)
    private val decoder: OrtSession = env.createSession(File(modelDir, DECODER).absolutePath, opts)
    private val joint: OrtSession = env.createSession(File(modelDir, JOINT).absolutePath, opts)
    private val vad: OrtSession = env.createSession(File(vadDir, VAD).absolutePath, opts)

    private val vocab: Array<String>
    private val hashBlank: Int
    private val maxTokensPerStep: Int
    private val decoderHidden: Int
    private val encoderHidden: Int

    init {
        val cfg = JSONObject(File(modelDir, "config.json").readText(Charsets.UTF_8))
        maxTokensPerStep = cfg.optInt("max_tokens_per_step", 3)
        decoderHidden = cfg.optInt("decoder_hidden_size", 320)
        encoderHidden = cfg.optInt("encoder_hidden_size", 768)

        // словарь: строки «<токен> <id>», «▁» означает пробел
        val tokens = HashMap<Int, String>()
        var maxId = 0
        File(modelDir, VOCAB).forEachLine { raw ->
            val line = raw.trimEnd('\r', '\n')
            val sp = line.lastIndexOf(' ')
            if (sp > 0) {
                val id = line.substring(sp + 1).toIntOrNull()
                if (id != null) {
                    tokens[id] = line.substring(0, sp).replace('\u2581', ' ')
                    if (id > maxId) maxId = id
                }
            }
        }
        vocab = Array(maxId + 1) { tokens[it] ?: "" }
        hashBlank = tokens.entries.firstOrNull { it.value == "<blk>" }?.key ?: 0
    }

    /** Распознать PCM (16 кГц, моно, float [-1..1]); вернуть фразы с таймкодами. */
    fun transcribe(pcm: FloatArray, progress: ((Float) -> Unit)? = null): List<Segment> {
        val total = pcm.size
        if (total < 1600) {
            progress?.invoke(1f)
            return emptyList()
        }
        val spans = detectSpeech(pcm)
        val out = ArrayList<Segment>(spans.size)
        for (span in spans) {
            val start = span.first.coerceIn(0, total)
            val end = span.second.coerceIn(start, total)
            if (end <= start) continue
            val text = recognizeSegment(pcm.copyOfRange(start, end))
            if (text.isNotEmpty()) {
                out.add(Segment(start / 16000.0, end / 16000.0, text))
            }
            progress?.invoke((end.toFloat() / total).coerceIn(0f, 1f))
        }
        progress?.invoke(1f)
        return out
    }

    override fun close() {
        runCatching { preprocessor.close() }
        runCatching { encoder.close() }
        runCatching { decoder.close() }
        runCatching { joint.close() }
        runCatching { vad.close() }
        runCatching { opts.close() }
    }

    // ---------- VAD (Silero + сегментатор как в onnx-asr/vad.py) ----------

    private fun detectSpeech(pcm: FloatArray): List<Pair<Int, Int>> {
        val total = pcm.size
        val hop = 512
        val ctx = 64
        val win = hop + ctx
        var state = FloatArray(2 * 128)
        var context = FloatArray(ctx)
        val segmenter = Segmenter(16000)
        val spans = ArrayList<Pair<Int, Int>>()
        val windows = maxOf(1, (total + 447) / hop)
        val srTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(16000L)), longArrayOf())
        try {
            var start = 0
            for (w in 0 until windows) {
                val input = FloatArray(win)
                System.arraycopy(context, 0, input, 0, ctx)
                val n = minOf(hop, total - start)
                if (n > 0) System.arraycopy(pcm, start, input, ctx, n)
                val newContext = input.copyOfRange(win - ctx, win)

                val inT = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, win.toLong()))
                val stateT = OnnxTensor.createTensor(env, FloatBuffer.wrap(state), longArrayOf(2, 1, 128))
                val prob: Float
                try {
                    vad.run(mapOf("input" to inT, "state" to stateT, "sr" to srTensor)).use { res ->
                        prob = (res.get("output").get() as OnnxTensor).floatBuffer.get(0)
                        val ns = (res.get("stateN").get() as OnnxTensor).floatBuffer
                        state = FloatArray(2 * 128).also { ns.get(it) }
                    }
                } finally {
                    inT.close(); stateT.close()
                }
                context = newContext

                spans.addAll(segmenter.process(prob.toDouble(), start, hop))
                if (start + hop >= total) spans.addAll(segmenter.finish(total))
                start += hop
            }
        } finally {
            srTensor.close()
        }
        return spans
    }

    /** Сегментатор речи (гистерезис Silero, склейка пауз, паддинг) — порт _Segmenter из onnx-asr. */
    private class Segmenter(sampleRate: Int) {
        val threshold = 0.5
        val negThreshold = maxOf(threshold - 0.15, 0.01)
        val pad = 30.0 * sampleRate / 1000
        val minSpeech = 250.0 * sampleRate / 1000
        val minSilence = 100.0 * sampleRate / 1000
        val maxSpeech = 20.0 * sampleRate - 2 * pad
        val minSplitSilence = 98.0 * sampleRate / 1000
        var start: Int? = null
        var silenceStart: Int? = null
        var bestPause: Pair<Int, Int>? = null
        var pending: Pair<Int, Int>? = null
        var lastEnd = 0

        private fun accept(start: Int, end: Int): MutableList<Pair<Int, Int>> {
            val result = ArrayList<Pair<Int, Int>>()
            var paddedStart = maxOf(lastEnd.toDouble(), start - pad).toInt()
            val p = pending
            if (p != null) {
                val prevStart = p.first
                val prevEnd = p.second
                val gap = start - prevEnd
                val endPad = minOf(pad, Math.floorDiv(gap, 2).toDouble()).toInt()
                lastEnd = (prevEnd + endPad).toInt()
                result.add(prevStart to lastEnd)
                paddedStart = (start - endPad).toInt()
            }
            pending = paddedStart to end
            return result
        }

        private fun drain(sample: Int): List<Pair<Int, Int>> {
            val p = pending ?: return emptyList()
            val start = p.first
            val end = p.second
            var padding = pad
            val st = this.start
            if (st != null && st < end + 2 * pad) {
                val speechEnd = silenceStart ?: sample
                if (speechEnd - st <= minSpeech) return emptyList()
                padding = minOf(padding, Math.floorDiv(st - end, 2).toDouble())
            } else if (sample < end + 2 * pad) {
                return emptyList()
            }
            pending = null
            lastEnd = (end + padding).toInt()
            return listOf(start to lastEnd)
        }

        private fun split(probability: Double, sample: Int, step: Int): List<Pair<Int, Int>> {
            val st = start
            if (st == null || sample - st <= maxSpeech - step) return emptyList()
            val end: Int
            val nextStart: Int?
            val bp = bestPause
            if (bp == null) {
                end = sample
                nextStart = if (silenceStart != null || probability < negThreshold) null else sample
            } else {
                end = bp.first
                nextStart = bp.second
            }
            silenceStart = null
            val result = accept(st, end)
            start = nextStart
            bestPause = null
            return result
        }

        fun process(probability: Double, sample: Int, step: Int): List<Pair<Int, Int>> {
            val result = ArrayList<Pair<Int, Int>>()
            if (probability >= threshold) {
                val ss = silenceStart
                if (ss != null) {
                    val duration = sample - ss
                    val bp = bestPause
                    if (duration > minSplitSilence && (bp == null || duration > bp.second - bp.first)) {
                        bestPause = ss to sample
                    }
                    silenceStart = null
                }
                if (start == null) start = sample
            }
            result.addAll(split(probability, sample, step))
            val st = start
            if (st != null && probability < negThreshold) {
                if (silenceStart == null) silenceStart = sample
                val ss = silenceStart!!
                if (sample - ss >= minSilence) {
                    if (ss - st > minSpeech) result.addAll(accept(st, ss))
                    start = null
                    silenceStart = null
                    bestPause = null
                }
            }
            result.addAll(drain(sample))
            return result
        }

        fun finish(length: Int): List<Pair<Int, Int>> {
            val result = ArrayList<Pair<Int, Int>>()
            val st = start
            if (st != null && length - st > minSpeech) result.addAll(accept(st, length))
            val p = pending
            if (p != null) {
                result.add(p.first to minOf(length, (p.second + pad).toInt()))
            }
            return result
        }
    }

    // ---------- GigaAM-v4: препроцессор → энкодер → жадное RNN-T декодирование ----------

    private fun recognizeSegment(samples: FloatArray): String {
        val n = samples.size
        if (n < 320) return ""
        val wfT = OnnxTensor.createTensor(env, FloatBuffer.wrap(samples), longArrayOf(1, n.toLong()))
        val lenT = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(n.toLong())), longArrayOf(1))
        val preResult = try {
            preprocessor.run(mapOf("waveforms" to wfT, "waveforms_lens" to lenT))
        } finally {
            wfT.close(); lenT.close()
        }
        var text = ""
        preResult.use { preRes ->
            val features = preRes.get("features").get() as OnnxTensor
            val featuresLen = (preRes.get("features_lens").get() as OnnxTensor).longBuffer.get(0)
            val encLenT = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(featuresLen)), longArrayOf(1))
            val encRes = try {
                encoder.run(mapOf("audio_signal" to features, "length" to encLenT))
            } finally {
                encLenT.close()
            }
            encRes.use { er ->
                val encodedT = er.get("encoded").get() as OnnxTensor
                val encLen = (er.get("encoded_len").get() as OnnxTensor).intBuffer.get(0)
                if (encLen > 0) {
                    val t2 = encodedT.info.shape[2].toInt()
                    val steps = minOf(encLen, t2)
                    val encData = FloatArray(encoderHidden * t2)
                    encodedT.floatBuffer.get(encData)
                    text = decodeRnnT(encData, t2, steps)
                }
            }
        }
        return text
    }

    private fun decodeRnnT(encData: FloatArray, t2: Int, steps: Int): String {
        var h = FloatArray(decoderHidden)
        var c = FloatArray(decoderHidden)
        var decOut = FloatArray(decoderHidden)
        var needDecode = true
        var lastToken = hashBlank
        val tokens = ArrayList<Int>()
        val encSlice = FloatArray(encoderHidden)
        var t = 0
        var emitted = 0

        while (t < steps) {
            if (needDecode) {
                val xT = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(lastToken.toLong())), longArrayOf(1, 1))
                val hT = OnnxTensor.createTensor(env, FloatBuffer.wrap(h), longArrayOf(1, 1, decoderHidden.toLong()))
                val cT = OnnxTensor.createTensor(env, FloatBuffer.wrap(c), longArrayOf(1, 1, decoderHidden.toLong()))
                try {
                    decoder.run(mapOf("x" to xT, "h.1" to hT, "c.1" to cT)).use { r ->
                        val d = (r.get("dec").get() as OnnxTensor).floatBuffer
                        decOut = FloatArray(decoderHidden).also { d.get(it) }
                        val hn = (r.get("h").get() as OnnxTensor).floatBuffer
                        h = FloatArray(decoderHidden).also { hn.get(it) }
                        val cn = (r.get("c").get() as OnnxTensor).floatBuffer
                        c = FloatArray(decoderHidden).also { cn.get(it) }
                    }
                } finally {
                    xT.close(); hT.close(); cT.close()
                }
                needDecode = false
            }
            // кадр энкодера t: [1, 768, t2] → вектор длины 768
            for (d in 0 until encoderHidden) encSlice[d] = encData[d * t2 + t]
            val encT = OnnxTensor.createTensor(env, FloatBuffer.wrap(encSlice), longArrayOf(1, encoderHidden.toLong(), 1))
            val decT = OnnxTensor.createTensor(env, FloatBuffer.wrap(decOut), longArrayOf(1, decoderHidden.toLong(), 1))
            var token = hashBlank
            try {
                joint.run(mapOf("enc" to encT, "dec" to decT)).use { r ->
                    val jb = (r.get("joint").get() as OnnxTensor).floatBuffer
                    val count = jb.remaining()
                    var best = -Float.MAX_VALUE
                    var bestIdx = 0
                    for (i in 0 until count) {
                        val v = jb.get(i)
                        if (v > best) { best = v; bestIdx = i }
                    }
                    token = bestIdx
                }
            } finally {
                encT.close(); decT.close()
            }
            if (token != hashBlank) {
                tokens.add(token)
                lastToken = token
                emitted++
                needDecode = true
            }
            if (token == hashBlank || emitted == maxTokensPerStep) {
                t++
                emitted = 0
            }
        }
        val sb = StringBuilder()
        for (id in tokens) if (id in vocab.indices) sb.append(vocab[id])
        return sb.toString().trimStart(' ').trim()
    }

    companion object {
        const val ENCODER = "v4_rnnt_encoder.int8.onnx"
        const val DECODER = "v4_rnnt_e2e_decoder.int8.onnx"
        const val JOINT = "v4_rnnt_e2e_joint.int8.onnx"
        const val VOCAB = "v4_rnnt_e2e_vocab.txt"
        const val VAD = "silero_vad.onnx"
    }
}
