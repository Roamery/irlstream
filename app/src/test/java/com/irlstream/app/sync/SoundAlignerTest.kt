package com.irlstream.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln
import kotlin.random.Random

class SoundAlignerTest {
    /** Loudness of a room: background noise with random bursts (speech, steps, claps). */
    private fun room(seconds: Int, seed: Int): FloatArray {
        val r = Random(seed)
        val n = seconds * 1000 / BIN_MS
        val amp = DoubleArray(n) { 0.002 }
        var i = 0
        while (i < n) {
            i += r.nextInt(20, 120)
            val len = r.nextInt(10, 60)
            val level = r.nextDouble(0.02, 0.3)
            for (k in i until minOf(n, i + len)) amp[k] += level
        }
        return FloatArray(n) { ln(1e-4 + amp[it]).toFloat() }
    }

    private fun noisy(x: FloatArray, seed: Int, gain: Float) = Random(seed).let { r ->
        FloatArray(x.size) { x[it] + gain + (r.nextFloat() - 0.5f) * 0.6f }
    }

    @Test
    fun findsCameraLag() {
        for (lagMs in listOf(0, 120, 455, 1340, 2200)) {
            val truth = room(14, lagMs)
            val start = 100_000.0
            val mic = SoundTrack.Snapshot(noisy(truth, 1, 0f), start, 0)
            // The camera plays the same sound lagMs later, and its kept history ends lagMs later too.
            val cam = SoundTrack.Snapshot(noisy(truth, 2, -1.5f), start + lagMs, 0)
            val m = SoundAligner.measure(mic, cam)
            assertTrue("lag $lagMs: $m", m.confident)
            assertEquals("lag $lagMs: $m", lagMs.toDouble(), m.lagMs.toDouble(), 6.0)
        }
    }

    @Test
    fun unrelatedSoundIsNotConfident() {
        val mic = SoundTrack.Snapshot(room(14, 7), 100_000.0, 0)
        val cam = SoundTrack.Snapshot(room(14, 8), 100_000.0, 0)
        assertFalse(SoundAligner.measure(mic, cam).confident)
    }

    @Test
    fun delayLineDelays() {
        val line = AudioDelayLine(1000)
        line.delayMs = 10 // 10 frames of stereo = 40 bytes
        val input = ByteArray(400) { (it / 4).toByte() }
        val out = line.process(input, 2)
        for (i in 0 until 40) assertEquals(0.toByte(), out[i])
        assertEquals(input[0], out[40])
        assertEquals(input[400 - 41], out[399])
    }
}
