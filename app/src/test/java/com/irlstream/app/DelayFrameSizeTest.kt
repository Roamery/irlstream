package com.irlstream.app

import com.irlstream.app.scene.delayFrameSize
import com.irlstream.app.scene.delayFrameWidth
import org.junit.Assert.assertEquals
import org.junit.Test

class DelayFrameSizeTest {
    @Test
    fun neverMoreThanDrawn() {
        assertEquals(576, delayFrameWidth(0, 576f))
        assertEquals(576, delayFrameWidth(0, 639f))
    }

    @Test
    fun staysWithinLimits() {
        assertEquals(320, delayFrameWidth(0, 100f))
        assertEquals(1280, delayFrameWidth(0, 1920f))
    }

    @Test
    fun keptThroughSmallGrowth() = assertEquals(576, delayFrameWidth(576, 800f))

    @Test
    fun replacedWhenMuchLargerOrSmaller() {
        assertEquals(960, delayFrameWidth(576, 1000f))
        assertEquals(512, delayFrameWidth(576, 520f))
    }

    @Test
    fun aQuarterTurnedPictureIsStoredPortrait() {
        assertEquals(576 to 320, delayFrameSize(576, false))
        assertEquals(320 to 576, delayFrameSize(576, true))
    }

    @Test
    fun sizesSuitTheFrameRing() {
        for (drawn in 0..2000) {
            for (turned in listOf(false, true)) {
                val (width, height) = delayFrameSize(delayFrameWidth(0, drawn.toFloat()), turned)
                assertEquals(0, width % 8)
                assertEquals(0, height % 2)
            }
        }
    }
}
