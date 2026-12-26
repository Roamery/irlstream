package com.irlstream.app.video

/**
 * Which surface each camera's decoder renders into. A surface takes only one producer at a time, so every
 * decoder that moves lets go first, and nothing attaches until all of them have. Main thread.
 */
class VideoRouter<S : Any>(
    private val cameras: () -> List<String>,
    /** Where a camera belongs right now: a surface, or null for nowhere. Asked again when attaching. */
    private val target: (camera: String) -> S?,
    /** Moves a decoder to [surface] (null = off screen). [done], when given, is called on the main thread. */
    private val move: (camera: String, surface: S?, done: (() -> Unit)?) -> Unit,
) {
    private val outputs = HashMap<String, S?>()
    private var detaching = 0
    private val waiting = mutableListOf<() -> Unit>()

    /** Brings every decoder to its target. [then] runs once all of them are there. */
    fun route(then: (() -> Unit)? = null) {
        then?.let { waiting += it }
        for (camera in cameras()) {
            val current = outputs[camera] ?: continue
            if (current === target(camera)) continue
            outputs[camera] = null
            detaching++
            move(camera, null) {
                detaching--
                if (detaching == 0) attach()
            }
        }
        if (detaching == 0) attach()
    }

    private fun attach() {
        val inUse = outputs.values.filterNotNull().toMutableSet()
        for (camera in cameras()) {
            if (outputs[camera] != null) continue
            val surface = target(camera) ?: continue
            if (surface in inUse) continue
            outputs[camera] = surface
            inUse += surface
            move(camera, surface, null)
        }
        val done = waiting.toList()
        waiting.clear()
        done.forEach { it() }
    }

    /** The decoders have already let go of [surface] on their own. */
    fun released(surface: S) {
        for (camera in outputs.keys.toList()) if (outputs[camera] === surface) outputs[camera] = null
    }

    /** Forgets cameras that no longer exist. */
    fun retain(cameras: Set<String>) {
        outputs.keys.retainAll(cameras)
    }
}
