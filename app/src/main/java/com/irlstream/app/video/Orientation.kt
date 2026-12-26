package com.irlstream.app.video

import android.content.Context
import com.pedro.encoder.input.video.CameraHelper

/** Which way round the phone is held. */
class Orientation(private val context: Context) {
    private var lastLandscape = 0

    /**
     * RootEncoder's camera orientation for the way the phone is held: 0 or 180. The app is landscape only, but behind
     * the home or lock screen the display is upright; then this is the way it was before, so the stream stays wide.
     */
    fun landscape(): Int {
        val now = CameraHelper.getCameraOrientation(context)
        if (now == 0 || now == 180) lastLandscape = now
        return lastLandscape
    }

    /** Quarter turns that stand a camera picture upright for the way the phone is held. */
    fun turns(): Int = if (landscape() == 180) 1 else 3
}
