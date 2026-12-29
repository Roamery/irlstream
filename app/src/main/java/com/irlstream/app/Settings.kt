package com.irlstream.app

import com.irlstream.app.dji.DjiModel
import com.irlstream.app.dji.DjiStabilization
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

/** A scene's sound source: the phone microphone. */
const val AUDIO_PHONE_MIC = "phone"

/** What goes on air: a full-frame background ([cameraId] null = phone camera) and layers on top, in drawing order. */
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
    /** DJI cameras join a network the app opens itself (dji/CameraNetwork) instead of the one above. */
    val djiOwnNetwork: Boolean = false,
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
