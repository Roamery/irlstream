package com.irlstream.app.abr

import org.junit.Assert.assertEquals
import org.junit.Test

class CalmBitrateTest {
    private val sent = mutableListOf<Int>()
    private val calm = CalmBitrate { sent += it }.apply { setTarget(6_000_000) }

    @Test
    fun aMovingPictureKeepsTheFullBitrate() {
        repeat(5) { calm.onMeasured(5_800_000) }
        calm.onMeasured(100_000) // one odd second is not a calm scene
        calm.onMeasured(5_800_000)
        calm.onMeasured(100_000)
        assertEquals(listOf(6_000_000), sent)
    }

    @Test
    fun fullBitrateComesBackOnceTheSavingsAreSpent() {
        repeat(5) { calm.onMeasured(60_000) }
        assertEquals(listOf(6_000_000, 1_200_000), sent)
        calm.onMeasured(1_800_000) // moving again, for part of this second
        repeat(4) { calm.onMeasured(6_100_000) } // the encoder spends what it saved
        assertEquals(listOf(6_000_000, 1_200_000), sent)
        calm.onMeasured(1_300_000)
        assertEquals(listOf(6_000_000, 1_200_000, 6_000_000), sent)
    }

    @Test
    fun aNewTargetWhileCalmStaysLow() {
        repeat(3) { calm.onMeasured(60_000) }
        calm.setTarget(3_000_000)
        assertEquals(600_000, sent.last())
    }

    @Test
    fun connectingSendsTheFullBitrateAgain() {
        calm.onConnected()
        assertEquals(listOf(6_000_000, 6_000_000), sent)
        repeat(3) { calm.onMeasured(60_000) }
        calm.onConnected()
        assertEquals(6_000_000, sent.last())
    }
}
