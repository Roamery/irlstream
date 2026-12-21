package com.irlstream.app.sync

import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/** One envelope bin covers this many milliseconds; it is also the resolution of the measured offset. */
const val BIN_MS = 5
private const val HISTORY_MS = 14_000
private const val BINS = HISTORY_MS / BIN_MS

/**
 * The recent loudness of one sound source (phone mic or a camera), on the phone's clock, for lining sources up
 * by their sound. The audio thread feeds 16-bit PCM as it arrives; each 5 ms of sound becomes one loudness value.
 * When a sample was heard is worked out from when its buffer arrived: the earliest arrival of the last seconds
 * relative to the samples counted so far, which removes the scheduling jitter of the audio thread.
 */
class SoundTrack {
    private val lock = Any()
    private val bins = FloatArray(BINS)
    /** Global index of the next bin to fill. */
    private var binCount = 0L
    private var binAccum = 0.0
    private var binSamples = 0
    private var sampleRate = 48000
    private var samplesTotal = 0L
    /** (arrival uptime ms, samples counted at the end of that buffer), last [HISTORY_MS]. */
    private val arrivals = ArrayDeque<LongArray>()

    /** Interleaved 16-bit little-endian PCM. */
    fun feedInterleaved(pcm: ByteArray, length: Int, channels: Int, rate: Int) {
        val ch = channels.coerceAtLeast(1)
        val frames = length / (2 * ch)
        synchronized(lock) {
            prepare(rate)
            var i = 0
            for (f in 0 until frames) {
                var sum = 0
                for (c in 0 until ch) {
                    sum += abs(((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt())
                    i += 2
                }
                add(sum.toDouble() / ch)
            }
            arrived(frames)
        }
    }

    fun feed(left: ShortArray, right: ShortArray, count: Int, rate: Int) {
        synchronized(lock) {
            prepare(rate)
            for (f in 0 until count) add((abs(left[f].toInt()) + abs(right[f].toInt())) / 2.0)
            arrived(count)
        }
    }

    fun clear() = synchronized(lock) {
        binCount = 0
        binAccum = 0.0
        binSamples = 0
        samplesTotal = 0
        arrivals.clear()
    }

    private fun prepare(rate: Int) {
        if (rate != sampleRate && rate > 0) {
            sampleRate = rate
            binCount = 0; binAccum = 0.0; binSamples = 0; samplesTotal = 0; arrivals.clear()
        }
    }

    private fun add(v: Double) {
        binAccum += v
        if (++binSamples >= sampleRate * BIN_MS / 1000) {
            // Log loudness: two microphones hear the same sound at different volumes, but its shape over time matches.
            bins[(binCount % BINS).toInt()] = ln(1e-4 + binAccum / binSamples / 32768.0).toFloat()
            binCount++
            binAccum = 0.0
            binSamples = 0
        }
    }

    private fun arrived(frames: Int) {
        samplesTotal += frames
        val now = SystemClock.uptimeMillis()
        arrivals.addLast(longArrayOf(now, samplesTotal))
        while (arrivals.size > 2 && now - arrivals.first()[0] > HISTORY_MS) arrivals.removeFirst()
    }

    /** A copy for analysis: bins with the phone time (ms) at which the first copied bin started. */
    fun snapshot(): Snapshot? = synchronized(lock) {
        if (arrivals.size < 10 || binCount < 200) return null
        // Time of sample 0 = earliest (arrival - samples so far / rate) over the last few seconds.
        val recent = arrivals.filter { arrivals.last()[0] - it[0] < 6000 }
        val t0 = recent.minOf { it[0] - it[1] * 1000.0 / sampleRate }
        val n = minOf(binCount, BINS.toLong()).toInt()
        val first = binCount - n
        val out = FloatArray(n) { bins[((first + it) % BINS).toInt()] }
        Snapshot(out, t0 + first * BIN_MS, SystemClock.uptimeMillis())
    }

    class Snapshot(val bins: FloatArray, val startMs: Double, val takenAtMs: Long) {
        val endMs: Double get() = startMs + bins.size * BIN_MS
        /** Loudness at phone time [t] (nearest bin), or null outside what is kept. */
        fun at(t: Double): Float? {
            val i = Math.round((t - startMs) / BIN_MS).toInt()
            return if (i in bins.indices) bins[i] else null
        }
    }
}

/** Result of lining up a camera's sound with the phone mic's. */
data class SyncMeasurement(
    /** How much later the camera plays a sound than the phone mic hears it, in ms. */
    val lagMs: Int,
    /** 0..1: how alike the two sounds are at that lag. */
    val score: Float,
    val confident: Boolean,
    val reason: String = "",
)

object SoundAligner {
    private const val WINDOW_MS = 6000
    const val MIN_LAG_MS = -300
    const val MAX_LAG_MS = 3000

    /**
     * Finds the lag at which [camera] best matches [mic] (camera = mic shifted later by lag), by normalised
     * cross-correlation of the loudness changes over the last [WINDOW_MS] the camera has.
     */
    fun measure(mic: SoundTrack.Snapshot, camera: SoundTrack.Snapshot): SyncMeasurement {
        val end = minOf(camera.endMs, mic.endMs + MIN_LAG_MS) - 2 * BIN_MS
        val start = end - WINDOW_MS
        if (start < camera.startMs) return SyncMeasurement(0, 0f, false, "not enough camera sound yet")
        val n = WINDOW_MS / BIN_MS
        val cam = FloatArray(n) { camera.at(start + it * BIN_MS) ?: 0f }
        val camHp = highPass(cam)
        val camStd = std(camHp)
        if (camStd < 0.08f) return SyncMeasurement(0, 0f, false, "camera too quiet")

        val lags = (MIN_LAG_MS / BIN_MS)..(MAX_LAG_MS / BIN_MS)
        val scores = FloatArray(lags.count()) { Float.NaN }
        // The mic's loudness over the whole range needed, once.
        val micFrom = start - MAX_LAG_MS
        val micLen = n + lags.count()
        val micRaw = FloatArray(micLen) { mic.at(micFrom + it * BIN_MS) ?: Float.NaN }
        var micQuiet = true
        for ((k, lagBins) in lags.withIndex()) {
            // camera at time t matches mic at time t - lag
            val offset = (MAX_LAG_MS / BIN_MS) - lagBins
            if (offset < 0 || offset + n > micLen) continue
            val seg = FloatArray(n) { micRaw[offset + it] }
            if (seg.any { it.isNaN() }) continue
            val hp = highPass(seg)
            val sd = std(hp)
            if (sd < 0.08f) continue
            micQuiet = false
            var dot = 0.0
            for (i in 0 until n) dot += hp[i] * camHp[i]
            scores[k] = (dot / (n * sd * camStd)).toFloat()
        }
        if (micQuiet) return SyncMeasurement(0, 0f, false, "phone mic too quiet")
        var best = -1
        for (k in scores.indices) if (!scores[k].isNaN() && (best < 0 || scores[k] > scores[best])) best = k
        if (best < 0) return SyncMeasurement(0, 0f, false, "no overlap")
        // Second best peak at least 60 ms away, to judge how clear the match is.
        var second = -1f
        for (k in scores.indices) if (!scores[k].isNaN() && abs(k - best) * BIN_MS > 60) second = maxOf(second, scores[k])
        // Sub-bin refinement with a parabola through the peak and its neighbours.
        var lag = (lags.first + best) * BIN_MS.toDouble()
        if (best in 1 until scores.lastIndex && !scores[best - 1].isNaN() && !scores[best + 1].isNaN()) {
            val a = scores[best - 1]; val b = scores[best]; val c = scores[best + 1]
            val d = a - 2 * b + c
            if (d < 0) lag += (0.5 * (a - c) / d).coerceIn(-0.5, 0.5) * BIN_MS
        }
        val s = scores[best]
        val confident = s >= 0.3f && s - second >= 0.08f
        val reason = when {
            confident -> ""
            s < 0.3f -> "sounds too different (%.2f)".format(s)
            else -> "no clear match (%.2f vs %.2f)".format(s, second)
        }
        return SyncMeasurement(Math.round(lag).toInt(), s, confident, reason)
    }

    /** Removes slow loudness changes (300 ms moving average), keeping the claps, words and bumps that line up. */
    private fun highPass(x: FloatArray): FloatArray {
        val w = 30
        val out = FloatArray(x.size)
        var sum = 0.0
        val prefix = DoubleArray(x.size + 1)
        for (i in x.indices) { sum += x[i]; prefix[i + 1] = sum }
        for (i in x.indices) {
            val a = maxOf(0, i - w); val b = minOf(x.size, i + w + 1)
            out[i] = (x[i] - (prefix[b] - prefix[a]) / (b - a)).toFloat()
        }
        val mean = out.average().toFloat()
        for (i in out.indices) out[i] -= mean
        return out
    }

    private fun std(x: FloatArray): Float {
        var s = 0.0
        for (v in x) s += v * v
        return sqrt(s / x.size).toFloat()
    }
}
