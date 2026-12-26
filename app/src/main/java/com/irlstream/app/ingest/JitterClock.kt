package com.irlstream.app.ingest

/**
 * The jitter buffer's clock: when a frame with camera timestamp `ts` is due, on the phone's clock. Frames are due
 * `target` ms after the quickest arrival of the last ten seconds, so a late first frame (a burst at connect) adds
 * no lag for good, and a changed target is reached gently (at most 5 ms per 100 ms, so frames stay in order).
 */
class JitterClock {
    /** Earliest arrival relative to the camera clock (now - timestamp), per second of the last ten. */
    private val arrivalMins = ArrayDeque<LongArray>()
    private var base: Long? = null
    private var lastAdjust = 0L

    /** The wait in effect right now, over the quickest arrival (it moves towards the target gently). */
    @Volatile var appliedMs: Int = 0
        private set

    /** Call for every frame as it arrives; returns when it is due. */
    fun due(ts: Long, now: Long, target: Int): Long {
        val offset = now - ts
        val second = now / 1000
        val last = arrivalMins.lastOrNull()
        if (last != null && last[0] == second) last[1] = minOf(last[1], offset) else arrivalMins.addLast(longArrayOf(second, offset))
        while (arrivalMins.size > 10) arrivalMins.removeFirst()
        var at = base
        // (Re)anchor on the first frame, and when the camera's clock jumps or we fall far behind.
        if (at == null || at + ts < now - 1000 || at + ts > now + target + 3000) {
            at = now + target - ts
            arrivalMins.clear()
            arrivalMins.addLast(longArrayOf(second, offset))
        } else if (now - lastAdjust >= 100) {
            lastAdjust = now
            val diff = arrivalMins.minOf { it[1] } + target - at
            if (kotlin.math.abs(diff) > 8) at += diff.coerceIn(-5, 5)
        }
        base = at
        appliedMs = (at - arrivalMins.minOf { it[1] }).toInt()
        return at + ts
    }

    /** A new stream: anchor afresh. */
    fun reset() {
        base = null
        arrivalMins.clear()
    }
}
