package com.frozen12.transcriber.engine

import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Отрезок речи одного участника (время в секундах от начала записи). */
data class SpeakerSpan(val start: Double, val end: Double, val speaker: Int)

/**
 * Разделение речи по участникам (диаризация) на sherpa-onnx:
 * pyannote segmentation 3.0 + CAM++ эмбеддинги голоса + кластеризация.
 * Модели — filesDir/models/diarization/{segmentation,embedding}.onnx (~35 МБ).
 */
class DiarizationEngine(
    segModel: File,
    embModel: File,
    threshold: Float = 0.65f,
) : AutoCloseable {

    private val sd: OfflineSpeakerDiarization = OfflineSpeakerDiarization(
        assetManager = null,
        config = OfflineSpeakerDiarizationConfig(
            segmentation = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(
                    model = segModel.absolutePath,
                    windowShiftRatio = 0.1f,
                ),
                numThreads = 1,
                debug = false,
            ),
            embedding = SpeakerEmbeddingExtractorConfig(
                model = embModel.absolutePath,
                numThreads = 2,
                debug = false,
            ),
            clustering = FastClusteringConfig(numClusters = -1, threshold = threshold),
            minDurationOn = 0.2f,
            minDurationOff = 0.5f,
        ),
    )
    private var closed = false

    /**
     * PCM 16 кГц моно float [-1..1] → отрезки по участникам.
     * [shouldStop] возвращает true — обработка прерывается (пустой результат).
     */
    fun diarize(
        pcm: FloatArray,
        shouldStop: () -> Boolean = { false },
        progress: ((Float) -> Unit)? = null,
    ): List<SpeakerSpan> {
        if (pcm.size < 1600) return emptyList()
        val res = sd.processWithCallback(
            pcm,
            callback = { processed, total, _ ->
                if (shouldStop()) {
                    1
                } else {
                    if (total > 0) progress?.invoke((processed.toFloat() / total).coerceIn(0f, 1f))
                    0
                }
            },
            arg = 0L,
        )
        if (shouldStop()) return emptyList()
        return res.map { SpeakerSpan(it.start.toDouble(), it.end.toDouble(), it.speaker) }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { sd.release() }
    }
}

/** Расстановка участников по фразам распознавания (как в настольной версии). */
object SpeakerLabeler {
    /**
     * Каждой фразе назначается участник с максимальным пересечением по времени;
     * если пересечения нет — ближайший по середине. Участники нумеруются по первому
     * появлению в тексте (0 → «Участник 1»).
     */
    fun label(segments: List<Segment>, spans: List<SpeakerSpan>): List<Segment> {
        if (spans.isEmpty()) return segments
        val order = HashMap<Int, Int>()
        return segments.map { s ->
            var bestSpk: Int? = null
            var bestOv = 0.0
            for (d in spans) {
                val ov = min(s.end, d.end) - max(s.start, d.start)
                if (ov > bestOv) {
                    bestOv = ov
                    bestSpk = d.speaker
                }
            }
            if (bestSpk == null) {
                val mid = (s.start + s.end) / 2.0
                bestSpk = spans.minByOrNull { abs((it.start + it.end) / 2.0 - mid) }?.speaker
            }
            val spk = bestSpk
            val mapped = if (spk == null) null else order.getOrPut(spk) { order.size }
            s.copy(speaker = mapped)
        }
    }
}
