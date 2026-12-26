package com.irlstream.app.scene

/**
 * The width at which a delayed camera box keeps its frames (16:9, so the height follows), for a box whose whole
 * camera picture would be drawn [drawnWidth] pixels wide: in steps of 64, never more than it is drawn at (but at
 * least 320) and at most 1280. The [current] width is kept while it is no larger than that and not much smaller,
 * since changing it loses the stored frames.
 */
fun delayFrameWidth(current: Int, drawnWidth: Float): Int {
    val wanted = (drawnWidth.toInt() / 64 * 64).coerceIn(320, 1280)
    return if (current in (wanted * 2 / 3)..wanted) current else wanted
}

/**
 * Width and height to store those frames at, for a camera picture whose longer side is [longSide]: portrait when the
 * picture is drawn a quarter turn round ([turned]), so its stored pixels still match the box's. Multiples of 8, as
 * [FrameRing] needs.
 */
fun delayFrameSize(longSide: Int, turned: Boolean): Pair<Int, Int> {
    val short = longSide * 9 / 16 / 8 * 8
    return if (turned) short to longSide else longSide to short
}
