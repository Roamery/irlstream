package com.irlstream.app.ingest

import org.junit.Assert.assertEquals
import org.junit.Test

class JitterClockTest {
    private val clock = JitterClock()

    /** A frame every 100 ms, arriving [late] ms behind the camera clock. */
    private fun run(frames: IntRange, late: Long, target: Int = 500): Long {
        var due = 0L
        for (i in frames) due = clock.due(i * 100L, 10_000 + i * 100L + late, target)
        return due
    }

    @Test
    fun theFirstFrameWaitsTheTarget() {
        assertEquals(10_500, clock.due(0, 10_000, 500))
        assertEquals(500, clock.appliedMs)
    }

    @Test
    fun aLateFirstFrameAddsNoLagForGood() {
        run(0..0, late = 300)
        run(1..100, late = 0)
        assertEquals(true, clock.appliedMs in 500..508)
    }

    @Test
    fun aLargerTargetIsReachedFiveMillisecondsAtATime() {
        run(0..0, late = 0)
        run(1..1, late = 0, target = 700)
        assertEquals(505, clock.appliedMs)
        run(2..60, late = 0, target = 700)
        assertEquals(true, clock.appliedMs in 692..700)
    }

    @Test
    fun aCameraClockJumpAnchorsAfresh() {
        run(0..10, late = 0)
        assertEquals(11_600, clock.due(900_000, 11_100, 500))
    }
}
