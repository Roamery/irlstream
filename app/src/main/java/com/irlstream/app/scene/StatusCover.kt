package com.irlstream.app.scene

import android.os.Handler
import android.os.Looper
import com.irlstream.app.AppSettings
import com.irlstream.app.BlackoutMediaKind
import com.irlstream.app.BlackoutMode
import com.irlstream.app.state.Blackout
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.input.gl.render.filters.`object`.ImageObjectFilterRender

/**
 * What viewers see on top of the scene for blackout and mute, as the last filters of the chain: the user's
 * picture, GIF or video, else a black picture with the blackout symbol (and the muted-mic symbol when muted
 * too). A blackout done with a scene covers nothing. Mic muted alone: a badge in the top-left corner.
 */
class StatusCover(private val onMessage: (String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    /** The user's blackout picture/GIF/video while it is on air. */
    private var media: BlackoutMedia? = null

    /** New filters every time: one that was in a stopped GL pipeline is not reused. */
    fun filters(settings: AppSettings, blackout: Blackout, muted: Boolean): List<BaseFilterRender> {
        release()
        if (!blackout.active && !muted) return emptyList()
        val frameW = settings.resolution.width.coerceAtLeast(1).toFloat()
        val frameH = settings.resolution.height.coerceAtLeast(1).toFloat()
        val badge = if (muted) listOf(mutedBadge(frameW, frameH)) else emptyList()
        if (!blackout.active || blackout is Blackout.OnScene) return badge
        val height = (1280 * frameH / frameW).toInt()
        val path = settings.blackoutMediaPath
        if (settings.blackoutMode == BlackoutMode.MEDIA && path != null) {
            val shown = BlackoutMedia.create(
                path,
                video = settings.blackoutMediaKind == BlackoutMediaKind.VIDEO,
                frameW = 1280,
                frameH = height,
                fill = settings.blackoutFill,
                onError = { main.post { onMessage("Cannot play the blackout video") } },
            )
            if (shown != null) {
                media = shown
                return shown.filters + badge
            }
            onMessage("Cannot show the blackout picture")
        }
        return listOf(
            ImageObjectFilterRender().apply {
                setImage(StatusSymbols.blackout(1280, height, muted))
                setScale(100f, 100f)
                setPosition(0f, 0f)
            },
        )
    }

    private fun mutedBadge(frameW: Float, frameH: Float) = ImageObjectFilterRender().apply {
        setImage(StatusSymbols.mutedBadge(256))
        val width = 7f
        setScale(width, width * frameW / frameH)
        setPosition(2f, 3f)
    }

    fun release() {
        media?.release()
        media = null
    }
}
