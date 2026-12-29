package com.frozen12.transcriber.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri

/**
 * Декодирование аудио из выбранного файла (content:// или file://) в PCM 16 кГц моно float.
 * WAV разбираем сами; остальное (mp3, m4a/aac, ogg/opus, flac, mp4/mkv/webm/… — аудиодорожка) —
 * через MediaExtractor + MediaCodec (системные кодеки Android).
 */
object AudioDecoder {

    private fun openStream(ctx: Context, uri: Uri): java.io.InputStream? =
        if (uri.scheme == "file" && uri.path != null) java.io.File(uri.path!!).inputStream()
        else ctx.contentResolver.openInputStream(uri)

    fun decode(ctx: Context, uri: Uri): FloatArray {
        val head = ByteArray(12)
        var hn = 0
        openStream(ctx, uri)?.use { ins ->
            while (hn < 12) {
                val r = ins.read(head, hn, 12 - hn)
                if (r < 0) break
                hn += r
            }
        } ?: throw RuntimeException("Не удалось открыть файл")
        if (hn >= 12 && WavParser.looksLikeWav(head)) {
            val bytes = openStream(ctx, uri)!!.use { it.readBytes() }
            val (mono, rate) = WavParser.parse(bytes)
            return PcmUtils.resampleTo16k(mono, rate)
        }
        return decodeWithCodec(ctx, uri)
    }

    private fun decodeWithCodec(ctx: Context, uri: Uri): FloatArray {
        val extractor = MediaExtractor()
        try {
            var opened = false
            val filePath: String? = if (uri.scheme == "file") uri.path else null
            if (filePath != null) {
                extractor.setDataSource(filePath)
                opened = true
            }
            if (!opened) {
                try {
                    ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        extractor.setDataSource(pfd.fileDescriptor)
                        opened = true
                    }
                } catch (_: Exception) {
                }
            }
            if (!opened) extractor.setDataSource(ctx, uri, null)

            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) throw RuntimeException("В файле нет звуковой дорожки")
            extractor.selectTrack(trackIndex)

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val codec = MediaCodec.createDecoderByType(mime)
            var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            codec.configure(format, null, null, 0)
            codec.start()

            var resampler = StreamingResampler16k(srcRate)
            val result = FloatBuilder()
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            try {
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)
                            val sz = if (buf != null) extractor.readSampleData(buf, 0) else -1
                            if (sz < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    if (outIdx >= 0) {
                        if (info.size > 0) {
                            val buf = codec.getOutputBuffer(outIdx)
                            if (buf != null) {
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                val shorts = ShortArray(info.size / 2)
                                buf.asShortBuffer().get(shorts)
                                if (shorts.isNotEmpty()) {
                                    val mono = FloatArray(shorts.size / channels)
                                    for (i in mono.indices) {
                                        var s = 0f
                                        for (c in 0 until channels) s += shorts[i * channels + c] / 32768f
                                        mono[i] = s / channels
                                    }
                                    val res = resampler.feed(mono)
                                    if (res.isNotEmpty()) result.add(res)
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val of = codec.outputFormat
                        val nr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val nc = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (nc > 0) channels = nc
                        if (nr > 0 && nr != srcRate) {
                            val tail = resampler.finish()
                            if (tail.isNotEmpty()) result.add(tail)
                            srcRate = nr
                            resampler = StreamingResampler16k(nr)
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }
            val tail = resampler.finish()
            if (tail.isNotEmpty()) result.add(tail)
            return result.toArray()
        } finally {
            runCatching { extractor.release() }
        }
    }

    /** Простой растущий список float-массивов. */
    private class FloatBuilder {
        private var buf = FloatArray(16000 * 30)
        private var len = 0

        fun add(a: FloatArray) {
            if (len + a.size > buf.size) {
                var cap = buf.size
                while (cap < len + a.size) cap *= 2
                buf = buf.copyOf(cap)
            }
            System.arraycopy(a, 0, buf, len, a.size)
            len += a.size
        }

        fun toArray(): FloatArray = buf.copyOf(len)
    }
}
