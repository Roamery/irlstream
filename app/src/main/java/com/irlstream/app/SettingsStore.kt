package com.irlstream.app

import android.content.Context
import com.irlstream.app.dji.DjiModel
import com.irlstream.app.dji.DjiStabilization
import org.json.JSONArray
import org.json.JSONObject

/**
 * The saved form of [AppSettings], in preferences and in backups. Each type's writer and reader sit next to
 * each other; a missing field takes the data class's own default. SettingsFormatTest pins the format.
 */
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

    fun toJson(settings: AppSettings): String = settings.toJsonObject().toString()

    /** Settings from their JSON form, or null when it cannot be read. */
    fun fromJson(json: String): AppSettings? =
        try {
            readSettings(JSONObject(json))
        } catch (e: Exception) {
            null
        }

    private fun AppSettings.toJsonObject(): JSONObject = JSONObject()
        .put("profiles", profiles.toJsonArray { it.toJsonObject() })
        .put("selectedId", selectedId.orEmpty())
        .put("resolution", resolution.name)
        .put("fps", fps)
        .put("bitrateKbps", bitrateKbps)
        .put("codec", codec.name)
        .put("adaptiveBitrate", adaptiveBitrate)
        .put("audioBitrateKbps", audioBitrateKbps)
        .put("backLensId", backLensId.orEmpty())
        .put("videoInput", videoInput.name)
        .put("rtmpServerEnabled", rtmpServerEnabled)
        .put("rtmpServerPort", rtmpServerPort)
        .put("cameras", cameras.toJsonArray { it.toJsonObject() })
        .put("activeCameraId", activeCameraId.orEmpty())
        .put("scenes", scenes.toJsonArray { it.toJsonObject() })
        .put("activeSceneId", activeSceneId.orEmpty())
        .put("ingestLatencyMs", ingestLatencyMs)
        .put("ingestAudio", ingestAudio)
        .put("twitchChannel", twitchChannel)
        .put("twitchClientId", twitchClientId)
        .put("twitchViewerCount", twitchViewerCount)
        .put("djiWifiSsid", djiWifiSsid)
        .put("djiWifiPassword", djiWifiPassword)
        .put("djiInterface", djiInterface)
        .put("djiOwnNetwork", djiOwnNetwork)
        .put("djiHeight", djiHeight)
        .put("djiFps", djiFps)
        .put("djiBitrateKbps", djiBitrateKbps)
        .put("djiStabilization", djiStabilization.name)
        .put("blackoutMode", blackoutMode.name)
        .put("blackoutMediaPath", blackoutMediaPath.orEmpty())
        .put("blackoutMediaKind", blackoutMediaKind.name)
        .put("blackoutFill", blackoutFill)
        .put("blackoutSceneId", blackoutSceneId.orEmpty())

    private fun readSettings(o: JSONObject): AppSettings {
        val d = AppSettings()
        val cameras = o.optJSONArray("cameras")?.objects(::readCamera) ?: listOf(readOnlyCamera(o))
        val videoInput = o.enum("videoInput", d.videoInput)
        val scenes = o.optJSONArray("scenes")?.objects(::readScene)
            // Before scenes: one scene for the phone and one per camera.
            ?: (listOf(Scene(name = "Phone")) + cameras.map { Scene(name = it.name, cameraId = it.id) })
        return AppSettings(
            profiles = o.optJSONArray("profiles")?.objects { p, _ -> readProfile(p) } ?: emptyList(),
            selectedId = o.text("selectedId"),
            resolution = o.enum("resolution", d.resolution),
            fps = o.optInt("fps", d.fps),
            bitrateKbps = o.optInt("bitrateKbps", d.bitrateKbps),
            codec = o.enum("codec", d.codec),
            adaptiveBitrate = o.optBoolean("adaptiveBitrate", d.adaptiveBitrate),
            audioBitrateKbps = o.optInt("audioBitrateKbps", d.audioBitrateKbps),
            backLensId = o.text("backLensId"),
            videoInput = videoInput,
            rtmpServerEnabled = o.optBoolean("rtmpServerEnabled", d.rtmpServerEnabled),
            rtmpServerPort = o.optInt("rtmpServerPort", d.rtmpServerPort),
            cameras = cameras,
            activeCameraId = o.text("activeCameraId"),
            scenes = scenes,
            activeSceneId = o.text("activeSceneId") ?: sceneOnAirBefore(o, videoInput, cameras, scenes),
            ingestLatencyMs = o.optInt("ingestLatencyMs", d.ingestLatencyMs),
            ingestAudio = o.optBoolean("ingestAudio", d.ingestAudio),
            twitchChannel = o.optString("twitchChannel", d.twitchChannel),
            twitchClientId = o.optString("twitchClientId", d.twitchClientId),
            twitchViewerCount = o.optBoolean("twitchViewerCount", d.twitchViewerCount),
            djiWifiSsid = o.optString("djiWifiSsid", d.djiWifiSsid),
            djiWifiPassword = o.optString("djiWifiPassword", d.djiWifiPassword),
            djiInterface = o.optString("djiInterface", d.djiInterface),
            djiOwnNetwork = o.optBoolean("djiOwnNetwork", d.djiOwnNetwork),
            djiHeight = o.optInt("djiHeight", d.djiHeight),
            djiFps = 30, // DJI live streams are capped at 30 fps
            djiBitrateKbps = o.optInt("djiBitrateKbps", d.djiBitrateKbps),
            djiStabilization = o.enum("djiStabilization", d.djiStabilization),
            blackoutMode = o.enum("blackoutMode", d.blackoutMode),
            blackoutMediaPath = o.text("blackoutMediaPath"),
            blackoutMediaKind = o.enum("blackoutMediaKind", d.blackoutMediaKind),
            blackoutFill = o.optBoolean("blackoutFill", d.blackoutFill),
            blackoutSceneId = o.text("blackoutSceneId"),
        ).withScenesSynced()
    }

    /** Settings from before the active scene was saved: what the input choice had on air. */
    private fun sceneOnAirBefore(o: JSONObject, input: VideoInput, cameras: List<ExternalCamera>, scenes: List<Scene>): String? {
        val camera = o.text("activeCameraId") ?: cameras.firstOrNull()?.id
        val external = if (input == VideoInput.RTMP) scenes.firstOrNull { it.cameraId == camera } else null
        return (external ?: scenes.firstOrNull())?.id
    }

    private fun StreamProfile.toJsonObject() = JSONObject().put("id", id).put("name", name).put("url", url)

    private fun readProfile(o: JSONObject) = StreamProfile(o.getString("id"), o.getString("name"), o.getString("url"))

    private fun ExternalCamera.toJsonObject() = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("streamKey", streamKey)
        .put("djiAddress", djiAddress.orEmpty())
        .put("djiModel", djiModel.name)
        .put("customUrl", customUrl)

    private fun readCamera(o: JSONObject, index: Int) = ExternalCamera(
        id = o.getString("id"),
        name = o.optString("name", "Camera ${index + 1}"),
        streamKey = o.text("streamKey") ?: randomKey(),
        djiAddress = o.text("djiAddress"),
        djiModel = o.enum("djiModel", DjiModel.UNKNOWN),
        customUrl = o.optString("customUrl"),
    )

    /** Settings from before several cameras: one camera with the old stream key and DJI camera. */
    private fun readOnlyCamera(o: JSONObject) = ExternalCamera(
        name = o.text("djiName") ?: "Camera 1",
        streamKey = o.text("rtmpStreamKey") ?: randomKey(),
        djiAddress = o.text("djiAddress"),
        djiModel = o.enum("djiModel", DjiModel.UNKNOWN),
        customUrl = o.optString("djiCustomUrl"),
    )

    private fun Scene.toJsonObject() = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("cameraId", cameraId.orEmpty())
        .put("audio", audio.orEmpty())
        .put("layers", layers.toJsonArray { it.toJsonObject() })

    private fun readScene(o: JSONObject, index: Int) = Scene(
        id = o.getString("id"),
        name = o.optString("name", "Scene ${index + 1}"),
        cameraId = o.text("cameraId"),
        audio = o.text("audio"),
        layers = o.optJSONArray("layers")?.objects { l, _ -> readLayer(l) } ?: emptyList(),
    )

    private fun SceneLayer.toJsonObject() = JSONObject()
        .put("id", id)
        .put("kind", kind.name)
        .put("cameraId", cameraId.orEmpty())
        .put("imagePath", imagePath.orEmpty())
        .put("text", text)
        .put("textColor", textColor)
        .put("visible", visible)
        .put("mirror", mirror)
        .put("locked", locked)
        .put("x", x.toDouble())
        .put("y", y.toDouble())
        .put("size", size.toDouble())
        .put("cropEnabled", cropEnabled)
        .put("cropLeft", cropLeft.toDouble())
        .put("cropTop", cropTop.toDouble())
        .put("cropRight", cropRight.toDouble())
        .put("cropBottom", cropBottom.toDouble())
        .put("roundedEnabled", roundedEnabled)
        .put("cornerRadius", cornerRadius.toDouble())
        .put("clockSeconds", clockSeconds)
        .put("statItems", statItems.joinToString(",") { it.name })
        .put("url", url)
        .put("browserWidth", browserWidth)
        .put("browserHeight", browserHeight)

    private fun readLayer(o: JSONObject): SceneLayer {
        val kind = o.enum("kind", LayerKind.TEXT)
        val d = SceneLayer(kind = kind)
        return SceneLayer(
            id = o.getString("id"),
            kind = kind,
            cameraId = o.text("cameraId"),
            imagePath = o.text("imagePath"),
            text = o.optString("text", d.text),
            textColor = o.optInt("textColor", d.textColor),
            visible = o.optBoolean("visible", d.visible),
            mirror = o.optBoolean("mirror", d.mirror),
            locked = o.optBoolean("locked", d.locked),
            x = o.float("x", d.x),
            y = o.float("y", d.y),
            size = o.float("size", d.size),
            cropEnabled = o.optBoolean("cropEnabled", d.cropEnabled),
            cropLeft = o.float("cropLeft", d.cropLeft),
            cropTop = o.float("cropTop", d.cropTop),
            cropRight = o.float("cropRight", d.cropRight),
            cropBottom = o.float("cropBottom", d.cropBottom),
            roundedEnabled = o.optBoolean("roundedEnabled", d.roundedEnabled),
            cornerRadius = o.float("cornerRadius", d.cornerRadius),
            clockSeconds = o.optBoolean("clockSeconds", d.clockSeconds),
            statItems = if (o.has("statItems")) readStatItems(o.optString("statItems")) else d.statItems,
            url = o.optString("url", d.url),
            browserWidth = o.optInt("browserWidth", d.browserWidth),
            browserHeight = o.optInt("browserHeight", d.browserHeight),
        )
    }

    private fun readStatItems(list: String): Set<StatItem> =
        list.split(',').mapNotNull { name -> StatItem.entries.firstOrNull { it.name == name } }.toSet()

    private fun <T> List<T>.toJsonArray(write: (T) -> JSONObject): JSONArray =
        JSONArray().also { array -> forEach { array.put(write(it)) } }

    private fun <T> JSONArray.objects(read: (JSONObject, Int) -> T): List<T> =
        (0 until length()).map { read(getJSONObject(it), it) }

    /** A string field, or null when it is missing or empty. */
    private fun JSONObject.text(name: String): String? = optString(name).ifEmpty { null }

    private fun JSONObject.float(name: String, default: Float): Float = optDouble(name, default.toDouble()).toFloat()

    private inline fun <reified E : Enum<E>> JSONObject.enum(name: String, default: E): E =
        enumValues<E>().firstOrNull { it.name == optString(name) } ?: default
}
