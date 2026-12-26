package com.irlstream.app.video

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoRouterTest {
    private val background = Any()
    private val box = Any()
    private var targets = mapOf("a" to background, "b" to box)
    private val log = mutableListOf<String>()
    private val pending = mutableListOf<() -> Unit>()
    private val router = VideoRouter<Any>({ listOf("a", "b") }, { targets[it] }) { camera, surface, done ->
        log += "$camera ${name(surface)}"
        done?.let { pending += it }
    }

    private fun name(surface: Any?) = when {
        surface === background -> "background"
        surface === box -> "box"
        else -> "off"
    }

    private fun finish() = pending.removeAt(0)()

    @Test
    fun swappingCamerasDetachesBothBeforeEitherAttaches() {
        router.route()
        log.clear()
        targets = mapOf("a" to box, "b" to background)
        router.route { log += "then" }
        assertEquals(listOf("a off", "b off"), log)
        finish()
        assertEquals(2, log.size)
        finish()
        assertEquals(listOf("a off", "b off", "a box", "b background", "then"), log)
    }

    @Test
    fun aSurfaceNeverGetsTwoCameras() {
        targets = mapOf("a" to background, "b" to background)
        router.route()
        assertEquals(listOf("a background"), log)
    }

    @Test
    fun aReleasedSurfaceNeedsNoDetach() {
        router.route()
        log.clear()
        router.released(background)
        targets = mapOf("b" to box)
        router.route { log += "then" }
        assertEquals(listOf("then"), log)
    }
}
