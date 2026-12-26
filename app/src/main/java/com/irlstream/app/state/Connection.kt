package com.irlstream.app.state

enum class LiveState { OFFLINE, CONNECTING, LIVE, RECONNECTING }

/**
 * Where the stream to the receiver is. [A] is one full connection attempt with everything it owns. RootEncoder's
 * callbacks don't say which attempt they belong to, so they are judged by the state they arrive in.
 */
sealed interface Connection<out A> {
    data object Offline : Connection<Nothing>
    /** [again]: this attempt follows a failure, so the screen still says it is reconnecting. */
    data class Connecting<A>(val attempt: A, val again: Boolean = false) : Connection<A>
    data class Live<A>(val attempt: A) : Connection<A>
    /** RootEncoder is retrying by itself (RTMP). */
    data class Retrying<A>(val attempt: A) : Connection<A>
    /** The attempt is closed; a new one starts after a pause. */
    data object WaitingToRestart : Connection<Nothing>
}

/** The user wants to be live, whether or not it works at the moment. */
val Connection<*>.wanted: Boolean get() = this != Connection.Offline

/** The attempt that is running, if any. */
val <A> Connection<A>.attempt: A?
    get() = when (this) {
        is Connection.Connecting -> attempt
        is Connection.Live -> attempt
        is Connection.Retrying -> attempt
        Connection.Offline, Connection.WaitingToRestart -> null
    }

val Connection<*>.liveState: LiveState
    get() = when (this) {
        Connection.Offline -> LiveState.OFFLINE
        is Connection.Connecting -> if (again) LiveState.RECONNECTING else LiveState.CONNECTING
        is Connection.Live -> LiveState.LIVE
        is Connection.Retrying, Connection.WaitingToRestart -> LiveState.RECONNECTING
    }

/** The receiver accepted the stream. Late news from an attempt that was closed changes nothing. */
fun <A> Connection<A>.succeeded(): Connection<A> = attempt?.let { Connection.Live(it) } ?: this

/** A failure only counts while an attempt is running: not after END, nor while already waiting to restart. */
val Connection<*>.canFail: Boolean get() = attempt != null

/** RootEncoder took over retrying. */
fun <A> Connection<A>.retrying(): Connection<A> = attempt?.let { Connection.Retrying(it) } ?: this
