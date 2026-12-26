package com.irlstream.app.state

import com.irlstream.app.state.BackgroundState.Command
import com.irlstream.app.state.BackgroundState.OFF
import com.irlstream.app.state.BackgroundState.RUNNING
import com.irlstream.app.state.BackgroundState.STOPPED_BY_USER
import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundStateTest {
    @Test fun followsWhatIsWanted() {
        assertEquals(RUNNING to Command.START, OFF.update(true))
        assertEquals(RUNNING to Command.NONE, RUNNING.update(true))
        assertEquals(OFF to Command.STOP, RUNNING.update(false))
        assertEquals(OFF to Command.NONE, OFF.update(false))
    }

    @Test fun triesAgainWhenAndroidRefused() {
        assertEquals(OFF, RUNNING.startFailed())
    }

    @Test fun stopInTheNotificationHoldsUntilWoundDown() {
        assertEquals(STOPPED_BY_USER to Command.NONE, STOPPED_BY_USER.update(true))
        assertEquals(OFF to Command.NONE, STOPPED_BY_USER.update(false))
    }

    @Test fun startingSomethingLiftsTheHold() {
        assertEquals(OFF, STOPPED_BY_USER.userStartedSomething())
        assertEquals(RUNNING, RUNNING.userStartedSomething())
    }
}
