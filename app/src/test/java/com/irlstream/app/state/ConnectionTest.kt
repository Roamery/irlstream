package com.irlstream.app.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionTest {
    private val offline: Connection<Int> = Connection.Offline
    private val waiting: Connection<Int> = Connection.WaitingToRestart

    @Test fun successMakesARunningAttemptLive() {
        assertEquals(Connection.Live(1), Connection.Connecting(1).succeeded())
        assertEquals(Connection.Live(1), Connection.Retrying(1).succeeded())
    }

    @Test fun lateCallbacksChangeNothing() {
        for (state in listOf(offline, waiting)) {
            assertEquals(state, state.succeeded())
            assertEquals(state, state.retrying())
            assertFalse(state.canFail)
        }
    }

    @Test fun wantedUnlessOffline() {
        assertFalse(offline.wanted)
        assertTrue(waiting.wanted)
        assertTrue(Connection.Connecting(1).wanted)
    }

    @Test fun whatTheScreenShows() {
        assertEquals(LiveState.OFFLINE, offline.liveState)
        assertEquals(LiveState.CONNECTING, Connection.Connecting(1).liveState)
        assertEquals(LiveState.RECONNECTING, Connection.Connecting(1, again = true).liveState)
        assertEquals(LiveState.LIVE, Connection.Live(1).liveState)
        assertEquals(LiveState.RECONNECTING, Connection.Retrying(1).liveState)
        assertEquals(LiveState.RECONNECTING, waiting.liveState)
    }
}
