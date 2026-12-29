package com.frozen12.transcriber.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Приведение звука к 16 кГц моно float [-1..1] для движков распознавания.
 * Потоковый ресемплер: целочисленные коэффициенты (48k/32k/8k → 16k) — усреднение (box-фильтр),
 * остальные (44.1k и т.п.) — полифазный windowed-sinc (16 отводов, 256 фаз).
 */
class StreamingResampler16k(private val srcRate: Int) {
    private val ratio = srcRate / 16000.0
    private val intFactor = if (srcRate % 16000 == 0) srcRate / 16000 else 0
    private val taps = 16
    private val half = taps / 2
    private val phases = 256
    private val table: Array<FloatArray>? = if (intFactor == 0) buildTable() else null

    private var pending = FloatArray(65536)
    private var plen = 0
    private var startIdx = 0L
    private var nextOut = 0L
    private var totalIn = 0L
    private var outBuf = FloatArray(65536)
    private var outLen = 0

    private fun buildTable(): Array<FloatArray> {
        val cutoff = 0.90 * 16000.0 / srcRate
        return Array(phases) { p ->
            val frac = p.toDouble() / phases
            val h = DoubleArray(taps)
            var sum = 0.0
            for (t in 0 until taps) {
                val x = (t - (half - 1)) - frac
                val a = PI * cutoff * x
                val sinc = if (abs(x) < 1e-9) 1.0 else sin(a) / a
                val w = if (abs(x) <= half) 0.5 + 0.5 * cos(PI * x / half) else 0.0
                val c = sinc * w
                h[t] = c
                sum += c
            }
            FloatArray(taps) { (h[it] / sum).toFloat() }
        }
    }

    private fun append(chunk: FloatArray, count: Int) {
        if (count <= 0) return
        if (plen + count > pending.size) {
            var cap = pending.size
            while (cap < plen + count) cap *= 2
            pending = pending.copyOf(cap)
        }
        System.arraycopy(chunk, 0, pending, plen, count)
        plen += count
        totalIn += count
    }

    private fun sampleAt(absIdx: Long): Float {
        if (absIdx < 0 || absIdx >= totalIn) return 0f
        val rel = (absIdx - startIdx).toInt()
        return if (rel in 0 until plen) pending[rel] else 0f
    }

    private fun pushOut(v: Float) {
        if (outLen == outBuf.size) outBuf = outBuf.copyOf(outBuf.size * 2)
        outBuf[outLen++] = v
    }

    private fun trimPending() {
        val base = if (intFactor > 0) nextOut * intFactor
        else floor(nextOut * ratio).toLong() - (half - 1)
        val drop = (base - startIdx).coerceIn(0L, plen.toLong()).toInt()
        if (drop > 0) {
            System.arraycopy(pending, drop, pending, 0, plen - drop)
            plen -= drop
            startIdx += drop
        }
    }

    private fun emit(all: Boolean) {
        val totalOut = if (all) totalIn * 16000L / srcRate else Long.MAX_VALUE
        while (nextOut < totalOut) {
            val o = nextOut
            if (intFactor > 0) {
                val s = o * intFactor
                if (s + intFactor > totalIn) break
                var sum = 0f
                for (j in 0 until intFactor) sum += sampleAt(s + j)
                pushOut(sum / intFactor)
            } else {
                val pos = o * ratio
                val idx = floor(pos).toLong()
                if (!all && idx + half > totalIn - 1) break
                if (!all && idx - (half - 1) < startIdx) {
                    // нужно больше истории слева — не должно случаться при монотонном trim
                }
                val frac = (pos - idx).toFloat()
                val p = ((frac * phases).toInt()).coerceIn(0, phases - 1)
                val h = table!![p]
                var acc = 0f
                val base = idx - (half - 1)
                for (t in 0 until taps) acc += sampleAt(base + t) * h[t]
                pushOut(acc)
            }
            nextOut++
        }
        trimPending()
    }

    private fun drain(): FloatArray {
        val res = outBuf.copyOf(outLen)
        outLen = 0
        return res
    }

    fun feed(chunk: FloatArray, count: Int = chunk.size): FloatArray {
        append(chunk, count)
        emit(false)
        return drain()
    }

    fun finish(): FloatArray {
        emit(true)
        return drain()
    }
}

object PcmUtils {
    const val TARGET_RATE = 16000

    fun resampleTo16k(input: FloatArray, srcRate: Int): FloatArray {
        if (srcRate == TARGET_RATE || input.isEmpty()) return input
        if (srcRate <= 0) throw IllegalArgumentException("bad sample rate: $srcRate")
        val r = StreamingResampler16k(srcRate)
        val a = r.feed(input)
        val b = r.finish()
        val out = FloatArray(a.size + b.size)
        System.arraycopy(a, 0, out, 0, a.size)
        System.arraycopy(b, 0, out, a.size, b.size)
        return out
    }
}
