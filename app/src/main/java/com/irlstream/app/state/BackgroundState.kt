package com.irlstream.app.state

/** The foreground service that keeps streaming and cameras alive with the screen off. */
enum class BackgroundState {
    OFF,
    RUNNING,
    /** Stop was tapped in the notification: stays off until everything has wound down or the user starts something. */
    STOPPED_BY_USER;

    enum class Command { NONE, START, STOP }

    /** What to do when something [wanted] (or no longer does) keep running in the background. */
    fun update(wanted: Boolean): Pair<BackgroundState, Command> = when {
        wanted && this == OFF -> RUNNING to Command.START // Android may refuse: see [startFailed]
        wanted -> this to Command.NONE
        this == RUNNING -> OFF to Command.STOP
        else -> OFF to Command.NONE
    }

    /** Android only allows starting it while the app is on screen; try again at the next update. */
    fun startFailed(): BackgroundState = if (this == RUNNING) OFF else this

    /** GO LIVE or a camera's Start button. */
    fun userStartedSomething(): BackgroundState = if (this == STOPPED_BY_USER) OFF else this
}
