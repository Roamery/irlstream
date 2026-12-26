package com.irlstream.app.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BlackoutTest {
    private val scenes = listOf("main", "break", "other")

    @Test fun startsWithTheCoverUnlessSetToAScene() {
        assertEquals(Blackout.Cover(), Blackout.start(null, "main"))
        assertEquals(Blackout.OnScene("main"), Blackout.start("break", "main"))
    }

    @Test fun theBlackoutSceneItselfStaysUncovered() {
        val state = Blackout.OnScene("main")
        assertEquals(state, state.sceneGoingOnAir("break", "break"))
    }

    @Test fun anyOtherSceneGetsTheCoverWhichThenStays() {
        val covered = Blackout.OnScene("main").sceneGoingOnAir("other", "break")
        assertEquals(Blackout.Cover("main"), covered)
        assertEquals(covered, covered.sceneGoingOnAir("break", "break"))
    }

    @Test fun offAndCoverIgnoreSceneChanges() {
        assertEquals(Blackout.Off, Blackout.Off.sceneGoingOnAir("other", "break"))
        assertEquals(Blackout.Cover(), Blackout.Cover().sceneGoingOnAir("other", "break"))
    }

    @Test fun goesBackOnlyFromTheBlackoutScene() {
        assertEquals("main", Blackout.OnScene("main").sceneToRestore("break", "break", scenes))
        assertEquals("main", Blackout.Cover("main").sceneToRestore("break", "break", scenes))
        assertNull(Blackout.Cover("main").sceneToRestore("other", "break", scenes))
    }

    @Test fun doesNotGoBackToADeletedScene() {
        assertNull(Blackout.OnScene("gone").sceneToRestore("break", "break", scenes))
        assertNull(Blackout.Cover().sceneToRestore("break", "break", scenes))
    }
}
