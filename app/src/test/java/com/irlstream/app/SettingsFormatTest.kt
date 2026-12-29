package com.irlstream.app

import com.irlstream.app.dji.DjiModel
import com.irlstream.app.dji.DjiStabilization
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Pins the saved format: what an earlier version wrote must keep loading. All keys and addresses are made up. */
class SettingsFormatTest {
    private val saved = """
    {"profiles":[{"id":"p1","name":"Test","url":"rtmp://example.invalid/app/made-up-key"}],"selectedId":"p1",
     "resolution":"R720","fps":60,"bitrateKbps":4500,"codec":"H265","adaptiveBitrate":false,"audioBitrateKbps":96,
     "backLensId":"3","videoInput":"RTMP","rtmpServerEnabled":true,"rtmpServerPort":2000,
     "blackoutMode":"SCENE","blackoutMediaPath":"/x/images/blackout-1.png","blackoutMediaKind":"VIDEO","blackoutFill":true,
     "blackoutSceneId":"s2",
     "cameras":[{"id":"c1","name":"Action","streamKey":"abc234","djiAddress":"00:00:00:00:00:00","djiModel":"OSMO_ACTION_4",
       "customUrl":"rtmp://example.invalid/live/made-up"}],
     "activeCameraId":"c1","activeSceneId":"s2",
     "scenes":[{"id":"s1","name":"Phone","cameraId":"","audio":"","layers":[]},
       {"id":"s2","name":"Both","cameraId":"c1","audio":"phone","layers":[
         {"id":"l1","kind":"STATS","cameraId":"","imagePath":"","text":"hi","textColor":-65536,"visible":false,"mirror":true,
          "locked":true,"x":10.5,"y":20.0,"size":40.0,"cropEnabled":true,"cropLeft":1.0,"cropTop":2.0,"cropRight":3.0,
          "cropBottom":4.0,"roundedEnabled":true,"cornerRadius":25.0,"clockSeconds":false,"statItems":"RTT,VIEWERS",
          "url":"https://example.invalid/w","browserWidth":800,"browserHeight":600}]}],
     "ingestLatencyMs":500,"ingestAudio":false,"twitchChannel":"someone","twitchClientId":"made-up-client",
     "twitchViewerCount":false,"djiWifiSsid":"net","djiWifiPassword":"made-up","djiInterface":"wlan9","djiOwnNetwork":true,"djiHeight":720,
     "djiFps":30,"djiBitrateKbps":3000,"djiStabilization":"OFF"}
    """

    private val expected = AppSettings(
        profiles = listOf(StreamProfile("p1", "Test", "rtmp://example.invalid/app/made-up-key")),
        selectedId = "p1",
        resolution = Resolution.R720,
        fps = 60,
        bitrateKbps = 4500,
        codec = Codec.H265,
        adaptiveBitrate = false,
        audioBitrateKbps = 96,
        backLensId = "3",
        videoInput = VideoInput.RTMP,
        rtmpServerEnabled = true,
        rtmpServerPort = 2000,
        cameras = listOf(
            ExternalCamera("c1", "Action", "abc234", "00:00:00:00:00:00", DjiModel.OSMO_ACTION_4, "rtmp://example.invalid/live/made-up"),
        ),
        activeCameraId = "c1",
        scenes = listOf(
            Scene("s1", "Phone"),
            Scene(
                "s2", "Both", "c1",
                listOf(
                    SceneLayer(
                        id = "l1", kind = LayerKind.STATS, text = "hi", textColor = -65536, visible = false, mirror = true,
                        locked = true, x = 10.5f, y = 20f, size = 40f, cropEnabled = true, cropLeft = 1f, cropTop = 2f,
                        cropRight = 3f, cropBottom = 4f, roundedEnabled = true, cornerRadius = 25f, clockSeconds = false,
                        statItems = setOf(StatItem.RTT, StatItem.VIEWERS), url = "https://example.invalid/w",
                        browserWidth = 800, browserHeight = 600,
                    ),
                ),
                AUDIO_PHONE_MIC,
            ),
        ),
        activeSceneId = "s2",
        ingestLatencyMs = 500,
        ingestAudio = false,
        twitchChannel = "someone",
        twitchClientId = "made-up-client",
        twitchViewerCount = false,
        djiWifiSsid = "net",
        djiWifiPassword = "made-up",
        djiInterface = "wlan9",
        djiOwnNetwork = true,
        djiHeight = 720,
        djiFps = 30,
        djiBitrateKbps = 3000,
        djiStabilization = DjiStabilization.OFF,
        blackoutMode = BlackoutMode.SCENE,
        blackoutMediaPath = "/x/images/blackout-1.png",
        blackoutMediaKind = BlackoutMediaKind.VIDEO,
        blackoutFill = true,
        blackoutSceneId = "s2",
    )

    @Test
    fun loadsEveryField() = assertEquals(expected, SettingsStore.fromJson(saved))

    @Test
    fun writesTheSameKeysAndValues() =
        assertEquals(plain(JSONObject(saved)), plain(JSONObject(SettingsStore.toJson(expected))))

    /** Maps and lists, numbers as Double, so two documents compare by content. */
    private fun plain(v: Any): Any = when (v) {
        is JSONObject -> v.keys().asSequence().associateWith { plain(v.get(it)) }
        is JSONArray -> (0 until v.length()).map { plain(v.get(it)) }
        is Number -> v.toDouble()
        else -> v
    }

    @Test
    fun missingFieldsTakeTheDefaults() {
        val s = SettingsStore.fromJson(
            """{"cameras":[{"id":"c1"}],"scenes":[{"id":"s1","layers":[{"id":"l1","kind":"NOT_A_KIND"}]}]}""",
        )!!
        val d = AppSettings()
        val camera = s.cameras.single()
        assertEquals("Camera 1", camera.name)
        assertEquals(6, camera.streamKey.length)
        assertNull(camera.djiAddress)
        assertEquals("Scene 1", s.scenes.single().name)
        assertEquals(SceneLayer(id = "l1", kind = LayerKind.TEXT), s.scenes.single().layers.single())
        assertEquals("s1", s.activeSceneId)
        assertEquals(d.copy(profiles = emptyList(), cameras = s.cameras, scenes = s.scenes, activeSceneId = "s1"), s)
    }

    @Test
    fun settingsFromBeforeSeveralCamerasAndScenes() {
        val s = SettingsStore.fromJson(
            """{"profiles":[],"rtmpStreamKey":"old234","djiName":"Old","djiAddress":"00:00:00:00:00:00",
               "djiModel":"OSMO_ACTION_4","djiCustomUrl":"rtmp://example.invalid/x","videoInput":"RTMP"}""",
        )!!
        val camera = s.cameras.single()
        assertEquals(listOf("Old", "old234", "rtmp://example.invalid/x"), listOf(camera.name, camera.streamKey, camera.customUrl))
        assertEquals(listOf(null, camera.id), s.scenes.map { it.cameraId })
        assertEquals(s.scenes[1].id, s.activeSceneId)
    }

    @Test
    fun unreadableIsNull() {
        assertNull(SettingsStore.fromJson("not json"))
        assertNull(SettingsStore.fromJson("""{"profiles":[{"name":"no id"}]}"""))
    }
}
