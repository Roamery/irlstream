package com.irlstream.app.state

import com.irlstream.app.dji.DjiState

/**
 * Keeps a DJI camera streaming until the user taps Stop or switches the camera off. Video arriving at the phone's
 * RTMP server is the health signal. Without video, or when Bluetooth setup fails, the whole Bluetooth start
 * sequence runs again, with back-off. Gives up after 3 minutes without the camera, or 15 minutes when its battery
 * was at 10 % or less (time for a battery swap).
 *
 * Pure: every step takes what happened and returns the new state with what to do about it.
 */
sealed interface DjiReconnect {
    data object Stopped : DjiReconnect
    data object SwitchedOff : DjiReconnect
    data object GaveUp : DjiReconnect

    data class Running(
        val video: Video,
        /** Start attempts since the last time video arrived; sets the back-off. */
        val attempts: Int,
        val attemptStartedAt: Long,
        val nextAttemptAt: Long,
        /** The last attempt found no network to stream over. */
        val noNetwork: Boolean = false,
        /** Since when this attempt's camera has said it is streaming; it needs a moment to connect. */
        val streamingSince: Long? = null,
    ) : DjiReconnect

    sealed interface Video {
        /** Started, nothing has arrived yet. */
        data class Starting(val since: Long) : Video
        data class Arriving(val lastAt: Long) : Video
        /** It was arriving and stopped. */
        data class Lost(val since: Long, val forMs: Long) : Video
    }

    sealed interface Action {
        data object Attempt : Action
        data object StopDevice : Action
        data object DisconnectDevice : Action
        data class Message(val text: (camera: String) -> String) : Action
    }

    data class Step(val state: DjiReconnect, val actions: List<Action> = emptyList())

    val wanted: Boolean get() = this is Running

    /** Non-empty while the app is bringing the camera back after it was lost. */
    val text: String
        get() {
            if (this !is Running) return ""
            return when {
                noNetwork -> "Waiting for Wi-Fi or hotspot…"
                video is Video.Lost -> "Reconnecting… (${video.forMs / 1000} s)"
                else -> ""
            }
        }

    fun userStart(now: Long): Step = attempt(Running(Video.Starting(now), 0, now, now), now)

    fun userStop(): Step = Step(Stopped, listOf(Action.StopDevice))

    /** The attempt asked for could not run: the phone has no usable network. */
    fun noNetwork(): DjiReconnect = if (this is Running) copy(noNetwork = true) else this

    /** Once a second while running. */
    fun tick(now: Long, videoOk: Boolean, device: DjiState, cameraEndedLive: Boolean, battery: Int?): Step {
        if (this !is Running) return Step(this)
        val streamingAt = if (device == DjiState.STREAMING) streamingSince ?: now else null
        if (videoOk) return Step(copy(video = Video.Arriving(now), attempts = 0, noNetwork = false, streamingSince = streamingAt))
        val since = when (val v = video) {
            is Video.Starting -> v.since
            is Video.Arriving -> v.lastAt
            is Video.Lost -> v.since
        }
        val lostFor = now - since
        val giveUpAfter = if (battery != null && battery <= LOW_BATTERY) 15 * 60_000L else 3 * 60_000L
        if (lostFor > giveUpAfter) {
            return Step(GaveUp, listOf(Action.StopDevice, Action.Message { "$it stopped responding (turned off?). Tap it to try again." }))
        }
        val handshaking = device.busy && device != DjiState.STREAMING && device != DjiState.STOPPING_STREAM
        val stalled = when {
            handshaking -> now - attemptStartedAt > 70_000 // DjiDevice gives up after 60 s itself
            // Camera ended its stream itself: give it time to go silent (switched off) before reconnecting.
            device == DjiState.STREAMING && cameraEndedLive -> lostFor > 30_000
            // Camera says streaming, but no video arrives. Counted from when it said so too: the Bluetooth
            // start alone can take longer than this.
            device == DjiState.STREAMING -> lostFor > 10_000 && now - (streamingAt ?: now) >= 10_000
            else -> true // idle, timed out, Wi-Fi failed, Bluetooth unavailable
        }
        // A camera that never sent video is still just starting; one that did is now lost.
        val stillLost = copy(
            video = if (video is Video.Starting) video else Video.Lost(since, lostFor),
            noNetwork = noNetwork && video is Video.Starting,
            streamingSince = streamingAt,
        )
        return if (stalled && now >= nextAttemptAt) attempt(stillLost, now) else Step(stillLost)
    }

    /** Bluetooth dropped cleanly (GATT status 19) with battery left: the camera was switched off. */
    fun linkLost(status: Int, battery: Int?): Step =
        if (this is Running && status == 19 && (battery == null || battery > LOW_BATTERY)) switchedOff() else Step(this)

    /** The camera ended its stream and went silent (power button). Keeps going if the battery was nearly empty. */
    fun poweredOff(battery: Int?): Step {
        if (this !is Running) return Step(this)
        if (battery != null && battery <= LOW_BATTERY) return Step(this) // could be a low-battery shutdown
        return switchedOff(Action.DisconnectDevice)
    }

    private fun switchedOff(vararg first: Action): Step =
        Step(SwitchedOff, first.toList() + Action.Message { "$it was switched off" })

    private fun attempt(from: Running, now: Long): Step {
        val n = from.attempts + 1
        // Back off 3 s, 5 s, 10 s, then every 20 s while the camera stays away.
        val wait = when (n) { 1 -> 3_000L; 2 -> 5_000L; 3 -> 10_000L; else -> 20_000L }
        return Step(from.copy(attempts = n, attemptStartedAt = now, nextAttemptAt = now + wait, noNetwork = false, streamingSince = null), listOf(Action.Attempt))
    }

    private companion object {
        const val LOW_BATTERY = 10
    }
}
