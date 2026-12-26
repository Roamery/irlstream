package com.irlstream.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SceneEditsTest {
    private val camera = ExternalCamera(id = "c", name = "Camera", streamKey = "abc")
    private val phone = Scene("p", "Phone", layers = listOf(SceneLayer(id = "l", kind = LayerKind.TEXT)))
    private val other = Scene("o", "Camera", cameraId = "c")
    private val settings = AppSettings(cameras = listOf(camera), scenes = listOf(phone, other), activeSceneId = "o")

    @Test
    fun aNewSceneKeepsTheBackgroundAndGoesOnAir() {
        val (next, scene) = settings.addScene()
        assertEquals(listOf("Scene 3", "c"), listOf(scene.name, scene.cameraId))
        assertEquals(scene.id, next.activeSceneId)
    }

    @Test
    fun aCopyFollowsTheOriginalWithNewIds() {
        val next = settings.duplicateScene("p")
        assertEquals(listOf("Phone", "Phone copy", "Camera"), next.scenes.map { it.name })
        assertNotEquals("l", next.scenes[1].layers.single().id)
        assertEquals("o", next.activeSceneId)
    }

    @Test
    fun movingStaysInsideTheList() =
        assertEquals(listOf("o", "p"), settings.moveScene("o", -5).scenes.map { it.id })

    @Test
    fun undoKeepsTheSceneOnAirWhenItStillExists() {
        assertEquals("o", settings.restoreScenes(listOf(other, phone), "p").activeSceneId)
        assertEquals("p", settings.restoreScenes(listOf(phone), "p").activeSceneId)
    }

    @Test
    fun deleting() {
        assertEquals("p", settings.deleteScene("o").activeSceneId)
        assertEquals("o", settings.deleteScene("p").activeSceneId)
        val one = settings.deleteScene("p")
        assertSame(one, one.deleteScene("o"))
    }

    @Test
    fun theInputFollowsTheSceneOnAir() {
        val onCamera = settings.withSceneInput()
        assertEquals(listOf(VideoInput.RTMP, "c", true), listOf(onCamera.videoInput, onCamera.activeCameraId, onCamera.rtmpServerEnabled))
        val onPhone = settings.copy(activeSceneId = "p").withSceneInput()
        assertEquals(listOf(VideoInput.PHONE, false), listOf(onPhone.videoInput, onPhone.rtmpServerEnabled))
    }
}
