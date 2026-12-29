package com.irlstream.app.state

import com.irlstream.app.dji.DjiState
import com.irlstream.app.state.DjiReconnect.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DjiReconnectTest {
    private fun started() = DjiReconnect.Stopped.userStart(0).state

    private fun DjiReconnect.lostAt(now: Long, device: DjiState = DjiState.IDLE, ended: Boolean = false, battery: Int? = 80) =
        tick(now, videoOk = false, device = device, cameraEndedLive = ended, battery = battery)

    private fun DjiReconnect.videoAt(now: Long) =
        tick(now, videoOk = true, device = DjiState.STREAMING, cameraEndedLive = false, battery = 80).state

    private val DjiReconnect.Step.attempts get() = Action.Attempt in actions

    @Test fun startingAttemptsAtOnceAndIsWanted() {
        val step = DjiReconnect.Stopped.userStart(0)
        assertEquals(listOf<Action>(Action.Attempt), step.actions)
        assertTrue(step.state.wanted)
        assertEquals("", step.state.text)
    }

    @Test fun backsOffThreeFiveTenThenTwentySeconds() {
        var state = started()
        val times = mutableListOf<Long>()
        for (now in 1000L..80_000L step 1000) {
            val step = state.lostAt(now)
            if (step.attempts) times += now
            state = step.state
        }
        assertEquals(listOf(3_000L, 8_000L, 18_000L, 38_000L, 58_000L, 78_000L), times)
    }

    @Test fun waitsSeventySecondsForAHandshake() {
        assertFalse(started().lostAt(70_000, DjiState.CONNECTING).attempts)
        assertTrue(started().lostAt(71_000, DjiState.CONNECTING).attempts)
    }

    @Test fun streamingWithoutVideoRestartsAfterTenSecondsOrThirtyIfTheCameraEndedIt() {
        val state = started().videoAt(5_000)
        assertFalse(state.lostAt(15_000, DjiState.STREAMING).attempts)
        assertTrue(state.lostAt(16_000, DjiState.STREAMING).attempts)
        assertFalse(state.lostAt(35_000, DjiState.STREAMING, ended = true).attempts)
        assertTrue(state.lostAt(36_000, DjiState.STREAMING, ended = true).attempts)
    }

    @Test fun aCameraThatStartsSlowlyStillGetsTimeToConnect() {
        val state = started().lostAt(30_000, DjiState.STREAMING).state
        assertFalse(state.lostAt(39_000, DjiState.STREAMING).attempts)
        assertTrue(state.lostAt(40_000, DjiState.STREAMING).attempts)
    }

    @Test fun showsReconnectingOnlyAfterVideoHadArrived() {
        assertEquals("", started().lostAt(2_000).state.text)
        assertEquals("Reconnecting… (7 s)", started().videoAt(5_000).lostAt(12_000).state.text)
    }

    @Test fun videoResetsTheBackOff() {
        var state = started()
        for (now in 1000L..20_000L step 1000) state = state.lostAt(now).state
        state = state.videoAt(21_000)
        assertEquals(0, (state as DjiReconnect.Running).attempts)
    }

    @Test fun givesUpAfterThreeMinutesOrFifteenOnALowBattery() {
        assertEquals(DjiReconnect.GaveUp, started().lostAt(181_000).state)
        assertTrue(started().lostAt(181_000, battery = 10).state.wanted)
        val step = started().lostAt(15 * 60_000 + 1_000, battery = 10)
        assertEquals(DjiReconnect.GaveUp, step.state)
        assertTrue(Action.StopDevice in step.actions)
        val message = step.actions.filterIsInstance<Action.Message>().single()
        assertEquals("Cam stopped responding (turned off?). Tap it to try again.", message.text("Cam"))
    }

    @Test fun aCleanLinkDropWithBatteryMeansSwitchedOff() {
        assertEquals(DjiReconnect.SwitchedOff, started().linkLost(19, 50).state)
        assertEquals(DjiReconnect.SwitchedOff, started().linkLost(19, null).state)
        assertTrue(started().linkLost(19, 10).state.wanted)
        assertTrue(started().linkLost(8, 50).state.wanted)
    }

    @Test fun poweredOffDisconnectsUnlessTheBatteryWasNearlyEmpty() {
        val step = started().poweredOff(50)
        assertEquals(DjiReconnect.SwitchedOff, step.state)
        assertEquals(Action.DisconnectDevice, step.actions.first())
        assertTrue(started().poweredOff(10).state.wanted)
    }

    @Test fun saysWhenThereIsNoNetwork() {
        assertEquals("Waiting for Wi-Fi or hotspot…", started().noNetwork().text)
        assertEquals("", started().noNetwork().videoAt(1_000).text)
    }

    @Test fun stoppingEndsIt() {
        val step = started().userStop()
        assertEquals(DjiReconnect.Stopped, step.state)
        assertEquals(listOf<Action>(Action.StopDevice), step.actions)
        assertEquals(DjiReconnect.Stopped, step.state.lostAt(5_000).state)
    }
}
