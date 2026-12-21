package com.irlstream.app

import android.content.Context
import com.irlstream.app.dji.DjiModel
import com.irlstream.app.dji.DjiStabilization
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class StreamProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String,
)

enum class Resolution(val label: String, val width: Int, val height: Int) {
    R720("720p", 1280, 720),
    R1080("1080p", 1920, 1080),
}

enum class Codec(val label: String) { H264("H.264"), H265("H.265") }

enum class VideoInput { PHONE, RTMP }

/** What viewers see while the video is blacked out. */
enum class BlackoutMode(val label: String) { BLACK("Black"), MEDIA("Picture, GIF or video"), SCENE("A scene") }

enum class BlackoutMediaKind { IMAGE, VIDEO }

fun randomKey(): String = (1..6).map { "abcdefghjkmnpqrstuvwxyz23456789".random() }.joinToString("")

/**
 * A camera that publishes to the phone's RTMP server under its own stream key: a DJI camera the app controls over
 * Bluetooth ([djiAddress] set), or any other RTMP device (GoPro, drone, OBS) where the user types the URL in.
 */
data class ExternalCamera(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val streamKey: String = randomKey(),
    val djiAddress: String? = null,
    val djiModel: DjiModel = DjiModel.UNKNOWN,
    /** DJI only: send the camera straight to this RTMP URL instead of the phone. */
    val customUrl: String = "",
) {
    val isDji: Boolean get() = djiAddress != null
}

enum class LayerKind { CAMERA, FRONT_CAMERA, BACK_CAMERA, IMAGE, TEXT, CLOCK, STATS, BROWSER }

/** What a stats layer shows. */
enum class StatItem(val label: String) { BITRATE("Bitrate"), LIVE_TIME("Live time"), RTT("Latency (SRT)"), CAMERA_FPS("Camera fps"), VIEWERS("Twitch viewers") }

/**
 * Something drawn on top of a scene's background: another camera (picture in picture), an image or a text.
 * Position and size are in percent of the frame: [x], [y] = top-left corner, [size] = width.
 */
data class SceneLayer(
    val id: String = UUID.randomUUID().toString(),
    val kind: LayerKind,
    val cameraId: String? = null,
    /** IMAGE: file in the app's storage. */
    val imagePath: String? = null,
    val text: String = "",
    val textColor: Int = 0xFFFFFFFF.toInt(),
    val visible: Boolean = true,
    /** FRONT_CAMERA: show it mirrored, like a mirror instead of like others see you. */
    val mirror: Boolean = false,
    /** Editor only: cannot be moved or resized by touching the picture. */
    val locked: Boolean = false,
    val x: Float = 65f,
    val y: Float = 5f,
    val size: Float = 30f,
    /** CAMERA: cut away part of the picture (percent of each side). */
    val cropEnabled: Boolean = false,
    val cropLeft: Float = 0f,
    val cropTop: Float = 0f,
    val cropRight: Float = 0f,
    val cropBottom: Float = 0f,
    /** CAMERA: rounded corners, radius in percent of the layer's shorter side (0..50). */
    val roundedEnabled: Boolean = false,
    val cornerRadius: Float = 15f,
    /** CLOCK: show seconds. */
    val clockSeconds: Boolean = true,
    /** STATS: what to show. */
    val statItems: Set<StatItem> = setOf(StatItem.BITRATE, StatItem.LIVE_TIME),
    /** BROWSER: web page (alerts, widgets) and the size it is laid out at, in CSS pixels. */
    val url: String = "",
    val browserWidth: Int = 1920,
    val browserHeight: Int = 1080,
)

/** What goes on air: a full-frame background ([cameraId] null = phone camera) and layers on top, in drawing order. */
const val AUDIO_PHONE_MIC = "phone"

data class Scene(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val cameraId: String? = null,
    val layers: List<SceneLayer> = emptyList(),
    /** Where the sound comes from: null = follow the background, [AUDIO_PHONE_MIC], or an external camera's id. */
    val audio: String? = null,
)

data class AppSettings(
    val profiles: List<StreamProfile> = listOf(
        StreamProfile(name = "Twitch", url = "rtmp://live.twitch.tv/app/YOUR_STREAM_KEY"),
        StreamProfile(name = "OBS (SRT)", url = "srt://192.168.1.10:9000?streamid=phone"),
        StreamProfile(name = "BELABOX cloud (SRTLA)", url = "srtla://YOUR_INGEST:5000?streamid=YOUR_KEY"),
    ),
    val selectedId: String? = null,
    val resolution: Resolution = Resolution.R1080,
    val fps: Int = 30,
    val bitrateKbps: Int = 6000,
    val codec: Codec = Codec.H264,
    val adaptiveBitrate: Boolean = true,
    val audioBitrateKbps: Int = 128,
    /** Physical back lens to lock to (Camera2 physical camera id); null = main lens. */
    val backLensId: String? = null,
    /** Where the stream's picture comes from. */
    val videoInput: VideoInput = VideoInput.PHONE,
    /** RTMP server on the phone that a camera (DJI Osmo Action, GoPro, drone) can publish to. */
    val rtmpServerEnabled: Boolean = false,
    val rtmpServerPort: Int = 1935,
    /** External cameras, each with its own stream key; [activeCameraId] is the one shown and streamed. */
    val cameras: List<ExternalCamera> = listOf(ExternalCamera(name = "Camera 1")),
    val activeCameraId: String? = null,
    val scenes: List<Scene> = listOf(Scene(name = "Phone")),
    val activeSceneId: String? = null,
    /** Jitter buffer between camera and phone; more absorbs Wi-Fi hiccups, less is snappier. */
    val ingestLatencyMs: Int = 1000,
    /** Use the camera's own audio while streaming from it (else the phone microphone). */
    val ingestAudio: Boolean = true,
    /** Twitch chat on screen: the channel to show, and the Client ID of the user's own Twitch app (for sending). */
    val twitchChannel: String = "",
    val twitchClientId: String = "",
    /** Ask Twitch for the viewer count while live. */
    val twitchViewerCount: Boolean = true,
    /** Shared by all DJI cameras. */
    val djiWifiSsid: String = "",
    val djiWifiPassword: String = "",
    /** Network interface whose IP goes into the camera's RTMP URL; empty = automatic (hotspot first). */
    val djiInterface: String = "",
    val djiHeight: Int = 1080,
    val djiFps: Int = 30,
    val djiBitrateKbps: Int = 6000,
    val djiStabilization: DjiStabilization = DjiStabilization.ROCK_STEADY,
    /** Blackout button: plain black (with the symbol), a picture/GIF/video file in app storage, or a scene. */
    val blackoutMode: BlackoutMode = BlackoutMode.BLACK,
    val blackoutMediaPath: String? = null,
    val blackoutMediaKind: BlackoutMediaKind = BlackoutMediaKind.IMAGE,
    /** Fill the frame (cut the edges) instead of fitting the whole picture with black bars. */
    val blackoutFill: Boolean = false,
    val blackoutSceneId: String? = null,
) {
    val selected: StreamProfile? get() = profiles.firstOrNull { it.id == selectedId } ?: profiles.firstOrNull()
    val activeCamera: ExternalCamera? get() = cameras.firstOrNull { it.id == activeCameraId } ?: cameras.firstOrNull()
    val activeScene: Scene? get() = scenes.firstOrNull { it.id == activeSceneId } ?: scenes.firstOrNull()

    /**
     * Keeps scenes consistent with the camera list: layers and backgrounds of removed cameras go away, and there
     * is always at least the phone scene. Cameras get no scene of their own; the user puts them into scenes.
     */
    fun withScenesSynced(): AppSettings {
        val ids = cameras.map { it.id }.toSet()
        var list = scenes.map { scene ->
            scene.copy(
                cameraId = scene.cameraId?.takeIf { it in ids },
                layers = scene.layers.filter { it.kind != LayerKind.CAMERA || it.cameraId in ids },
            )
        }
        if (list.isEmpty()) list = listOf(Scene(name = "Phone"))
        return if (list == scenes) this else copy(scenes = list)
    }
}

object SettingsStore {
    private const val PREFS = "settings"
    private const val KEY = "settings_json"

    fun load(context: Context): AppSettings {
        val json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return AppSettings()
        return fromJson(json) ?: AppSettings()
    }

    fun save(context: Context, settings: AppSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, toJson(settings)).apply()
    }

    /** Settings from their JSON form, or null when it cannot be read. */
    fun fromJson(json: String): AppSettings? {
        return try {
            val o = JSONObject(json)
            val profilesJson = o.optJSONArray("profiles") ?: JSONArray()
            val profiles = (0 until profilesJson.length()).map {
                val p = profilesJson.getJSONObject(it)
                StreamProfile(p.getString("id"), p.getString("name"), p.getString("url"))
            }
            val defaults = AppSettings()
            val camerasJson = o.optJSONArray("cameras")
            val cameras = if (camerasJson != null) {
                (0 until camerasJson.length()).map {
                    val j = camerasJson.getJSONObject(it)
                    ExternalCamera(
                        id = j.getString("id"),
                        name = j.optString("name", "Camera ${it + 1}"),
                        streamKey = j.optString("streamKey").ifEmpty { randomKey() },
                        djiAddress = j.optString("djiAddress").ifEmpty { null },
                        djiModel = runCatching { DjiModel.valueOf(j.getString("djiModel")) }.getOrDefault(DjiModel.UNKNOWN),
                        customUrl = j.optString("customUrl"),
                    )
                }
            } else {
                // Settings from before several cameras: one camera with the old stream key and DJI camera.
                listOf(
                    ExternalCamera(
                        name = o.optString("djiName").ifEmpty { "Camera 1" },
                        streamKey = o.optString("rtmpStreamKey").ifEmpty { randomKey() },
                        djiAddress = o.optString("djiAddress").ifEmpty { null },
                        djiModel = runCatching { DjiModel.valueOf(o.getString("djiModel")) }.getOrDefault(DjiModel.UNKNOWN),
                        customUrl = o.optString("djiCustomUrl"),
                    ),
                )
            }
            val scenesJson = o.optJSONArray("scenes")
            val scenes = if (scenesJson != null) {
                (0 until scenesJson.length()).map { i ->
                    val j = scenesJson.getJSONObject(i)
                    val layersJson = j.optJSONArray("layers") ?: JSONArray()
                    Scene(
                        id = j.getString("id"),
                        name = j.optString("name", "Scene ${i + 1}"),
                        cameraId = j.optString("cameraId").ifEmpty { null },
                        audio = j.optString("audio").ifEmpty { null },
                        layers = (0 until layersJson.length()).map { k ->
                            val l = layersJson.getJSONObject(k)
                            SceneLayer(
                                id = l.getString("id"),
                                kind = runCatching { LayerKind.valueOf(l.getString("kind")) }.getOrDefault(LayerKind.TEXT),
                                cameraId = l.optString("cameraId").ifEmpty { null },
                                imagePath = l.optString("imagePath").ifEmpty { null },
                                text = l.optString("text"),
                                textColor = l.optInt("textColor", 0xFFFFFFFF.toInt()),
                                visible = l.optBoolean("visible", true),
                                mirror = l.optBoolean("mirror", false),
                                locked = l.optBoolean("locked", false),
                                x = l.optDouble("x", 65.0).toFloat(),
                                y = l.optDouble("y", 5.0).toFloat(),
                                size = l.optDouble("size", 30.0).toFloat(),
                                cropEnabled = l.optBoolean("cropEnabled", false),
                                cropLeft = l.optDouble("cropLeft", 0.0).toFloat(),
                                cropTop = l.optDouble("cropTop", 0.0).toFloat(),
                                cropRight = l.optDouble("cropRight", 0.0).toFloat(),
                                cropBottom = l.optDouble("cropBottom", 0.0).toFloat(),
                                roundedEnabled = l.optBoolean("roundedEnabled", false),
                                cornerRadius = l.optDouble("cornerRadius", 15.0).toFloat(),
                                clockSeconds = l.optBoolean("clockSeconds", true),
                                url = l.optString("url", ""),
                                browserWidth = l.optInt("browserWidth", 1920),
                                browserHeight = l.optInt("browserHeight", 1080),
                                statItems = l.optString("statItems", "BITRATE,LIVE_TIME").split(',')
                                    .mapNotNull { n -> runCatching { StatItem.valueOf(n) }.getOrNull() }.toSet(),
                            )
                        },
                    )
                }
            } else {
                // Before scenes: one scene for the phone and one per camera, on air as the input was.
                val phone = Scene(name = "Phone")
                listOf(phone) + cameras.map { Scene(name = it.name, cameraId = it.id) }
            }
            val wasInput = runCatching { VideoInput.valueOf(o.getString("videoInput")) }.getOrDefault(defaults.videoInput)
            val wasCamera = o.optString("activeCameraId").ifEmpty { null } ?: cameras.firstOrNull()?.id
            val activeScene = o.optString("activeSceneId").ifEmpty { null }
                ?: (if (wasInput == VideoInput.RTMP) scenes.firstOrNull { it.cameraId == wasCamera } else null)?.id
                ?: scenes.firstOrNull()?.id
            AppSettings(
                scenes = scenes,
                activeSceneId = activeScene,
                profiles = profiles,
                selectedId = o.optString("selectedId").ifEmpty { null },
                resolution = runCatching { Resolution.valueOf(o.getString("resolution")) }.getOrDefault(defaults.resolution),
                fps = o.optInt("fps", defaults.fps),
                bitrateKbps = o.optInt("bitrateKbps", defaults.bitrateKbps),
                codec = runCatching { Codec.valueOf(o.getString("codec")) }.getOrDefault(defaults.codec),
                adaptiveBitrate = o.optBoolean("adaptiveBitrate", defaults.adaptiveBitrate),
                audioBitrateKbps = o.optInt("audioBitrateKbps", defaults.audioBitrateKbps),
                backLensId = o.optString("backLensId").ifEmpty { null },
                videoInput = runCatching { VideoInput.valueOf(o.getString("videoInput")) }.getOrDefault(defaults.videoInput),
                rtmpServerEnabled = o.optBoolean("rtmpServerEnabled", defaults.rtmpServerEnabled),
                rtmpServerPort = o.optInt("rtmpServerPort", defaults.rtmpServerPort),
                cameras = cameras,
                activeCameraId = o.optString("activeCameraId").ifEmpty { null },
                ingestLatencyMs = o.optInt("ingestLatencyMs", defaults.ingestLatencyMs),
                ingestAudio = o.optBoolean("ingestAudio", defaults.ingestAudio),
                twitchChannel = o.optString("twitchChannel", ""),
                twitchClientId = o.optString("twitchClientId", ""),
                twitchViewerCount = o.optBoolean("twitchViewerCount", defaults.twitchViewerCount),

                djiWifiSsid = o.optString("djiWifiSsid", defaults.djiWifiSsid),
                djiWifiPassword = o.optString("djiWifiPassword", defaults.djiWifiPassword),
                djiInterface = o.optString("djiInterface", defaults.djiInterface),

                djiHeight = o.optInt("djiHeight", defaults.djiHeight),
                djiFps = 30, // DJI live streams are capped at 30 fps
                djiBitrateKbps = o.optInt("djiBitrateKbps", defaults.djiBitrateKbps),
                djiStabilization = runCatching { DjiStabilization.valueOf(o.getString("djiStabilization")) }.getOrDefault(defaults.djiStabilization),
                blackoutMode = runCatching { BlackoutMode.valueOf(o.getString("blackoutMode")) }.getOrDefault(defaults.blackoutMode),
                blackoutMediaPath = o.optString("blackoutMediaPath").ifEmpty { null },
                blackoutMediaKind = runCatching { BlackoutMediaKind.valueOf(o.getString("blackoutMediaKind")) }
                    .getOrDefault(defaults.blackoutMediaKind),
                blackoutFill = o.optBoolean("blackoutFill", defaults.blackoutFill),
                blackoutSceneId = o.optString("blackoutSceneId").ifEmpty { null },
            ).withScenesSynced()
        } catch (e: Exception) {
            null
        }
    }

    fun toJson(settings: AppSettings): String {
        val profiles = JSONArray()
        settings.profiles.forEach {
            profiles.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url))
        }
        val cameras = JSONArray()
        settings.cameras.forEach {
            cameras.put(
                JSONObject().put("id", it.id).put("name", it.name).put("streamKey", it.streamKey)
                    .put("djiAddress", it.djiAddress ?: "").put("djiModel", it.djiModel.name).put("customUrl", it.customUrl),
            )
        }
        val o = JSONObject()
            .put("profiles", profiles)
            .put("selectedId", settings.selectedId ?: "")
            .put("resolution", settings.resolution.name)
            .put("fps", settings.fps)
            .put("bitrateKbps", settings.bitrateKbps)
            .put("codec", settings.codec.name)
            .put("adaptiveBitrate", settings.adaptiveBitrate)
            .put("audioBitrateKbps", settings.audioBitrateKbps)
            .put("backLensId", settings.backLensId ?: "")
            .put("videoInput", settings.videoInput.name)
            .put("rtmpServerEnabled", settings.rtmpServerEnabled)
            .put("rtmpServerPort", settings.rtmpServerPort)
            .put("blackoutMode", settings.blackoutMode.name)
            .put("blackoutMediaPath", settings.blackoutMediaPath ?: "")
            .put("blackoutMediaKind", settings.blackoutMediaKind.name)
            .put("blackoutFill", settings.blackoutFill)
            .put("blackoutSceneId", settings.blackoutSceneId ?: "")
            .put("cameras", cameras)
            .put("activeCameraId", settings.activeCameraId ?: "")
            .put("activeSceneId", settings.activeSceneId ?: "")
            .put("scenes", JSONArray().apply {
                settings.scenes.forEach { scene ->
                    put(
                        JSONObject().put("id", scene.id).put("name", scene.name).put("cameraId", scene.cameraId ?: "").put("audio", scene.audio ?: "")
                            .put("layers", JSONArray().apply {
                                scene.layers.forEach { l ->
                                    put(
                                        JSONObject().put("id", l.id).put("kind", l.kind.name).put("cameraId", l.cameraId ?: "")
                                            .put("imagePath", l.imagePath ?: "").put("text", l.text).put("textColor", l.textColor)
                                            .put("visible", l.visible).put("mirror", l.mirror).put("locked", l.locked).put("x", l.x.toDouble()).put("y", l.y.toDouble())
                                            .put("size", l.size.toDouble())
                                            .put("cropEnabled", l.cropEnabled).put("cropLeft", l.cropLeft.toDouble())
                                            .put("cropTop", l.cropTop.toDouble()).put("cropRight", l.cropRight.toDouble())
                                            .put("cropBottom", l.cropBottom.toDouble()).put("roundedEnabled", l.roundedEnabled)
                                            .put("cornerRadius", l.cornerRadius.toDouble()).put("clockSeconds", l.clockSeconds)
                                            .put("statItems", l.statItems.joinToString(",") { it.name })
                                            .put("url", l.url).put("browserWidth", l.browserWidth).put("browserHeight", l.browserHeight),
                                    )
                                }
                            }),
                    )
                }
            })
            .put("ingestLatencyMs", settings.ingestLatencyMs)
            .put("ingestAudio", settings.ingestAudio)
            .put("twitchChannel", settings.twitchChannel)
            .put("twitchClientId", settings.twitchClientId)
            .put("twitchViewerCount", settings.twitchViewerCount)

            .put("djiWifiSsid", settings.djiWifiSsid)
            .put("djiWifiPassword", settings.djiWifiPassword)
            .put("djiInterface", settings.djiInterface)

            .put("djiHeight", settings.djiHeight)
            .put("djiFps", settings.djiFps)
            .put("djiBitrateKbps", settings.djiBitrateKbps)
            .put("djiStabilization", settings.djiStabilization.name)
        return o.toString()
    }
}
