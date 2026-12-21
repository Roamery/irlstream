package com.irlstream.app.sync

/**
 * Delays a stream of interleaved 16-bit PCM by [delayMs]: every buffer that goes in comes out as a buffer of the
 * same size, holding the sound from [delayMs] earlier (silence at first). Changing the delay inserts silence or
 * skips sound once. Used on one audio thread only, except [delayMs] which the main thread sets.
 */
class AudioDelayLine(private val sampleRate: Int = 48000) {
    @Volatile var delayMs: Int = 0

    private var buf = ByteArray(0)
    private var writePos = 0
    private var appliedDelay = -1
    private var appliedFrameBytes = 0

    fun process(input: ByteArray, channels: Int): ByteArray {
        val d = delayMs.coerceIn(0, 5000)
        if (d == 0) {
            appliedDelay = 0
            return input
        }
        val frameBytes = 2 * channels.coerceAtLeast(1)
        val delayBytes = (d.toLong() * sampleRate / 1000).toInt() * frameBytes
        val needed = delayBytes + input.size + frameBytes
        if (buf.size < needed || frameBytes != appliedFrameBytes || appliedDelay == 0 && d != 0) {
            // Fresh start: the delay is filled with silence.
            buf = ByteArray(maxOf(needed, buf.size).let { it + (frameBytes - it % frameBytes) % frameBytes })
            writePos = 0
            appliedFrameBytes = frameBytes
        }
        appliedDelay = d
        val size = buf.size
        // Write the new sound.
        var w = writePos
        var remaining = input.size
        var src = 0
        while (remaining > 0) {
            val n = minOf(remaining, size - w)
            System.arraycopy(input, src, buf, w, n)
            src += n; w = (w + n) % size; remaining -= n
        }
        // Read what was written delayBytes before this buffer.
        val out = ByteArray(input.size)
        var r = ((writePos - delayBytes) % size + size) % size
        remaining = input.size
        var dst = 0
        while (remaining > 0) {
            val n = minOf(remaining, size - r)
            System.arraycopy(buf, r, out, dst, n)
            dst += n; r = (r + n) % size; remaining -= n
        }
        writePos = w
        return out
    }
}
