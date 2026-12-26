package com.irlstream.app.state

/**
 * What the blackout button is doing. [Cover]: a black picture (or the user's picture/video) lies over everything.
 * [OnScene]: the blackout scene is on air instead, uncovered. `returnTo` is the scene to go back to afterwards.
 */
sealed interface Blackout {
    data object Off : Blackout
    data class Cover(val returnTo: String? = null) : Blackout
    data class OnScene(val returnTo: String?) : Blackout

    val active: Boolean get() = this != Off

    /**
     * [sceneId] is going on air. While the blackout scene stands in for the cover, any other scene gets the cover
     * before it can be seen. The cover then stays until blackout ends, even if the blackout scene is picked again:
     * lifting it would show the old picture while that scene is being built.
     */
    fun sceneGoingOnAir(sceneId: String?, blackoutSceneId: String?): Blackout =
        if (this is OnScene && sceneId != blackoutSceneId) Cover(returnTo) else this

    /** The scene to put back on air when blackout ends: only if the blackout scene is still the one on air. */
    fun sceneToRestore(onAir: String?, blackoutSceneId: String?, existing: Collection<String>): String? {
        val back = when (this) {
            Off -> null
            is Cover -> returnTo
            is OnScene -> returnTo
        }
        return back?.takeIf { onAir == blackoutSceneId && it in existing }
    }

    companion object {
        /** [blackoutSceneId] is null unless blackout is set to a scene that exists. */
        fun start(blackoutSceneId: String?, onAir: String?): Blackout =
            if (blackoutSceneId != null) OnScene(returnTo = onAir) else Cover()
    }
}
