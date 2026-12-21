package com.irlstream.app.audio

import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.max

/**
 * Peak level of one audio source, per channel. The audio thread feeds 16-bit PCM; the screen takes the
 * loudest sample since its last look (about 30 times a second) and does the meter ballistics itself.
 */
class LevelMeter {
    private val lock = Any()
    private var left = 0
    private var right = 0
    @Volatile private var lastFeedMs = 0L

    /** Interleaved 16-bit little-endian PCM; a mono source shows the same level on both channels. */
    fun feedInterleaved(pcm: ByteArray, offset: Int = 0, length: Int = pcm.size - offset, channels: Int) {
        val ch = channels.coerceAtLeast(1)
        val frameBytes = 2 * ch
        var l = 0
        var r = 0
        var i = offset
        val end = offset + length - frameBytes + 1
        while (i < end) {
            l = max(l, abs(sample(pcm, i)))
            r = max(r, abs(if (ch >= 2) sample(pcm, i + 2) else sample(pcm, i)))
            i += frameBytes
        }
        store(l, r)
    }

    fun feed(leftSamples: ShortArray, rightSamples: ShortArray, count: Int) {
        var l = 0
        var r = 0
        for (i in 0 until count) {
            l = max(l, abs(leftSamples[i].toInt()))
            r = max(r, abs(rightSamples[i].toInt()))
        }
        store(l, r)
    }

    /** Loudest left and right sample since the last call, 0..1; null while nothing arrives (source off). */
    fun take(): FloatArray? {
        if (SystemClock.elapsedRealtime() - lastFeedMs > 500) return null
        synchronized(lock) {
            val out = floatArrayOf(left / 32768f, right / 32768f)
            left = 0
            right = 0
            return out
        }
    }

    private fun store(l: Int, r: Int) {
        synchronized(lock) {
            left = max(left, l)
            right = max(right, r)
        }
        lastFeedMs = SystemClock.elapsedRealtime()
    }

    private fun sample(pcm: ByteArray, i: Int): Int = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
}
