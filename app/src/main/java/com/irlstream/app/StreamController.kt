package com.irlstream.app

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.irlstream.app.abr.AdaptiveBitrate
import android.view.Surface
import com.irlstream.app.ingest.INGEST_SAMPLE_RATE
import com.irlstream.app.ingest.IngestVideoSource
import com.irlstream.app.ingest.LocalAddresses
import com.irlstream.app.ingest.RtmpServer
import com.irlstream.app.srtla.LinkStats
import com.irlstream.app.srtla.SrtlaClient
import com.irlstream.app.srtla.SrtlaClientListener
import com.irlstream.app.state.BackgroundState
import com.irlstream.app.state.Blackout
import com.irlstream.app.state.Connection
import com.irlstream.app.state.LiveState
import com.irlstream.app.state.attempt
import com.irlstream.app.state.canFail
import com.irlstream.app.state.liveState
import com.irlstream.app.state.retrying
import com.irlstream.app.state.succeeded
import com.irlstream.app.state.wanted
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.sources.audio.BufferAudioSource
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.video.Camera2ApiManager
import com.pedro.encoder.input.video.CameraHelper
import com.pedro.library.generic.GenericStream
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import com.pedro.encoder.input.gl.render.filters.`object`.BaseObjectFilterRender
import com.pedro.encoder.input.gl.render.filters.`object`.ImageObjectFilterRender
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.irlstream.app.scene.CameraLayerFilter
import com.irlstream.app.scene.CameraLayerLook
import com.pedro.encoder.input.gl.render.filters.`object`.TextObjectFilterRender
import com.pedro.library.util.QueueAwareBitrateAdapter

private const val TAG = "stream"
private const val TEXT_SIZE = 64f
private const val MIN_VIDEO_BITRATE = 250_000
private val ZOOM_TOKEN = Any()
/** [StreamController.twitchViewers] when the channel is not live on Twitch (yet). */
const val VIEWERS_NOT_LIVE = -1

/**
 * Owns the capture/encode/transport pipeline. RootEncoder's GenericStream does OpenGL preview,
 * MediaCodec encoding and RTMP/SRT with swappable video/audio sources (phone camera + mic, or the
 * RTMP ingest from an external camera); this class adds SRTLA bonding, adaptive bitrate and reconnects.
 */
class StreamController(private val context: Context) : ConnectChecker {
    private val main = Handler(Looper.getMainLooper())
    private var stream: GenericStream? = null
    private var previewView: SurfaceView? = null
    private val cameraSource by lazy { Camera2Source(context) }
    /** Lines the phone camera and mic up with the external cameras. */
    val sync by lazy { com.irlstream.app.sync.CameraSync(context) { cameraSlots } }
    /** Level of the phone microphone (silent while muted, like on air), for the meters on the main screen. */
    val micLevels = com.irlstream.app.audio.LevelMeter()
    private val micSource by lazy {
        MicrophoneSource().apply {
            setAudioEffect(object : com.pedro.encoder.input.audio.CustomAudioEffect() {
                override fun process(pcmBuffer: ByteArray): ByteArray {
                    micLevels.feedInterleaved(pcmBuffer, 0, if (isMuted()) 0 else pcmBuffer.size, if (isStereo) 2 else 1)
                    sync.micTrack.feedInterleaved(pcmBuffer, pcmBuffer.size, if (isStereo) 2 else 1, INGEST_SAMPLE_RATE)
                    // Delayed to line up with the external cameras (see CameraSync); the meter and the measuring use it undelayed.
                    return sync.micDelay.process(pcmBuffer, if (isStereo) 2 else 1)
                }
            })
        }
    }
    /** Takes the phone mic's sound while it is not the stream's audio, so its meter moves anyway. */
    private val discardPcm = object : com.pedro.encoder.input.audio.GetMicrophoneData {
        override fun inputPCMData(frame: com.pedro.encoder.Frame) {}
    }

    var settings by mutableStateOf(SettingsStore.load(context))
        private set
    private var connection by mutableStateOf<Connection<Attempt>>(Connection.Offline)
    val liveState: LiveState get() = connection.liveState
    var statusText by mutableStateOf("")
        private set
    var sendKbps by mutableStateOf(0L)
        private set
    var targetKbps by mutableStateOf(0L)
        private set
    var rttMs by mutableStateOf(0)
        private set
    var links by mutableStateOf<List<LinkStats>>(emptyList())
        private set
    var muted by mutableStateOf(false)
        private set
    private var blackout by mutableStateOf<Blackout>(Blackout.Off)
    /** The blackout button is on: viewers don't see the scene that was on air; everything stays connected. */
    val videoBlackedOut: Boolean get() = blackout.active
    var torch by mutableStateOf(false)
        private set
    var liveSinceMs by mutableStateOf(0L)
        private set
    /** Physical back lenses the user can lock to (empty if the phone has only one). */
    var lenses by mutableStateOf<List<Lens>>(emptyList())
        private set
    var onBackCamera by mutableStateOf(true)
        private set

    // --- Phone cameras in scenes: the back camera is the stream's own source (or a layer); the front one a layer ---
    /** True while the scene wants the front camera but it is off, because 5x (or the phone) rules it out. */
    var frontPaused by mutableStateOf(false)
        private set
    private var frontCamera: com.irlstream.app.scene.PhoneCamera? = null
    /** The back camera as a layer, while an external camera is the background. */
    private var backCamera: com.irlstream.app.scene.PhoneCamera? = null
    /** The physical lens the stream's back camera was opened with (null = the phone's own choice, by zoom). */
    private var openedLens: String? = null

    // --- External cameras: RTMP ingest, one stream key and decoder each; DJI ones also over Bluetooth ---
    /** One per camera in settings, same order. */
    var cameraSlots by mutableStateOf<List<CameraSlot>>(emptyList())
        private set
    var ingestError by mutableStateOf("")
        private set
    private var rtmpServer: RtmpServer? = null
    private var serverPort: Int? = null
    /** The stream's ingest input Surface while the ingest video source runs. */
    private var ingestSurface: Surface? = null
    /** Which Surface each camera's decoder currently renders into (null = off screen). */
    private val slotOutputs = HashMap<String, Surface?>()
    private var inflightDetaches = 0
    private val afterRoute = mutableListOf<() -> Unit>()

    // --- scenes: layers are RootEncoder object filters drawn over the background in the GL pipeline ---
    private val overlayFilters = LinkedHashMap<String, BaseFilterRender>()
    /** Content height / width of each layer, to keep its aspect ratio when sized. */
    private val overlayAspect = HashMap<String, Float>()
    /** Camera layers' input Surfaces, by layer id, once the GL side has created them. */
    private var overlaySurfaces: Map<String, Surface> = emptyMap()
    private var appliedSceneStructure: List<Any?>? = null
    /** Draws everything below in the GL pipeline; a new one each time the pipeline starts (see [prepareGl]). */
    private var sceneRender: com.irlstream.app.scene.SceneRender? = null
    /** The scene's own filters in drawing order, without the blackout and mute ones on top. */
    private var sceneFilters: List<BaseFilterRender> = emptyList()
    /** Counts up when a layer's shape may have changed, so the editor redraws its outline. */
    var layoutVersion by mutableStateOf(0)
        private set
    private var sceneGeneration = 0
    private val ingestVideoSource by lazy {
        IngestVideoSource(
            onSurface = { surface ->
                main.post {
                    ingestSurface = surface
                    routeVideo()
                }
            },
            release = { surface ->
                // Wait (briefly) until every decoder has let go of the Surface, so the phone camera can take it.
                val slots = cameraSlots
                val latch = java.util.concurrent.CountDownLatch(slots.size)
                slots.forEach { it.pipeline.leave(surface) { latch.countDown() } }
                if (!latch.await(1, java.util.concurrent.TimeUnit.SECONDS)) Log.w(TAG, "Decoders slow to leave the stream surface")
                main.post {
                    for (key in slotOutputs.keys.toList()) if (slotOutputs[key] === surface) slotOutputs[key] = null
                }
            },
        )
    }
    private val ingestAudioSource by lazy { BufferAudioSource() }

    val activeSlot: CameraSlot? get() = settings.activeCamera?.let { cam -> cameraSlots.firstOrNull { it.id == cam.id } }
    val ingestConnected: Boolean get() = activeSlot?.connected == true
    val ingestInfo: String get() = activeSlot?.info.orEmpty()
    val usingIngest: Boolean get() = settings.videoInput == VideoInput.RTMP && settings.rtmpServerEnabled && activeSlot != null

    /** The RTMP URL a DJI camera should publish to: its custom URL, else this phone's server (hotspot address first). */
    fun djiRtmpUrl(cam: ExternalCamera, s: AppSettings = settings): String? {
        if (cam.customUrl.isNotBlank()) return cam.customUrl.trim()
        val addresses = LocalAddresses.ipv4()
        val chosen = addresses.firstOrNull { it.first == s.djiInterface }
            ?: addresses.firstOrNull { it.first != "wlan0" }
            ?: addresses.firstOrNull()
            ?: return null
        return "rtmp://${chosen.second}:${s.rtmpServerPort}/live/${cam.streamKey}"
    }

    /** URLs to type into a (non-DJI) camera, one per local network (Wi-Fi, hotspot). */
    fun ingestUrls(cam: ExternalCamera, s: AppSettings = settings): List<String> = LocalAddresses.ipv4().map { (_, ip) ->
        "rtmp://$ip:${s.rtmpServerPort}/live/${cam.streamKey}"
    }

    fun startDjiCamera(id: String) {
        val slot = cameraSlots.firstOrNull { it.id == id } ?: return
        val s = settings
        if (!slot.camera.isDji || s.djiWifiSsid.isBlank()) {
            statusText = "Set up the DJI camera's Wi-Fi in settings first"
            return
        }
        if (slot.camera.customUrl.isBlank()) {
            // The camera streams to this phone: make sure the server runs; if the phone's own scene is on air,
            // switch to this camera's scene.
            val onPhone = s.activeScene?.let { it.cameraId == null && it.layers.none { l -> l.kind == LayerKind.CAMERA } } ?: true
            val cameraScene = s.scenes.firstOrNull { it.cameraId == id }
            updateSettings(
                s.copy(
                    rtmpServerEnabled = true,
                    activeSceneId = if (onPhone && cameraScene != null) cameraScene.id else s.activeSceneId,
                ),
            )
        }
        background = background.userStartedSomething()
        slot.startDji()
    }

    fun stopDjiCamera(id: String) {
        cameraSlots.firstOrNull { it.id == id }?.stopDji()
    }

    /** The scene on air shows this camera or uses its sound. */
    fun sceneUses(cameraId: String): Boolean {
        val scene = settings.activeScene ?: return false
        return scene.cameraId == cameraId || scene.audio == cameraId ||
            scene.layers.any { it.kind == LayerKind.CAMERA && it.visible && it.cameraId == cameraId }
    }

    /** Puts a scene on air. Every camera keeps decoding, so the switch is immediate. */
    fun selectScene(id: String) {
        if (settings.activeScene?.id == id) return
        updateSettings(settings.copy(activeSceneId = id))
    }

    /** Saves an edited scene; when it is on air the change shows at once. */
    fun saveScene(scene: Scene) {
        updateSettings(settings.copy(scenes = settings.scenes.map { if (it.id == scene.id) scene else it }))
    }

    fun addScene(): Scene {
        val scene = Scene(name = "Scene ${settings.scenes.size + 1}", cameraId = settings.activeScene?.cameraId)
        updateSettings(settings.copy(scenes = settings.scenes + scene, activeSceneId = scene.id))
        return scene
    }

    /** A copy right after the original; what is on air stays. */
    fun duplicateScene(id: String) {
        val index = settings.scenes.indexOfFirst { it.id == id }
        if (index < 0) return
        val original = settings.scenes[index]
        val copy = original.copy(
            id = java.util.UUID.randomUUID().toString(),
            name = "${original.name} copy",
            layers = original.layers.map { it.copy(id = java.util.UUID.randomUUID().toString()) },
        )
        updateSettings(settings.copy(scenes = settings.scenes.toMutableList().apply { add(index + 1, copy) }))
    }

    fun moveScene(id: String, delta: Int) {
        val list = settings.scenes.toMutableList()
        val from = list.indexOfFirst { it.id == id }
        if (from < 0) return
        list.add((from + delta).coerceIn(0, list.lastIndex), list.removeAt(from))
        updateSettings(settings.copy(scenes = list))
    }

    /** Undo in the editor: puts an earlier scene list back. The scene on air stays on air if it is in that list. */
    fun restoreScenes(scenes: List<Scene>, activeId: String?) {
        val current = settings.activeScene?.id
        val active = if (scenes.any { it.id == current }) current else activeId
        updateSettings(settings.copy(scenes = scenes, activeSceneId = active))
    }

    fun deleteScene(id: String) {
        if (settings.scenes.size <= 1) return
        val rest = settings.scenes.filter { it.id != id }
        val active = if (settings.activeScene?.id == id) rest.first().id else settings.activeSceneId
        updateSettings(settings.copy(scenes = rest, activeSceneId = active))
    }

    /** Copies a picked image into app storage, so the scene keeps it. Returns the stored file's path. */
    fun importImage(uri: Uri): String? = runCatching {
        val dir = java.io.File(context.filesDir, "images").apply { mkdirs() }
        val file = java.io.File(dir, "${java.util.UUID.randomUUID()}.img")
        context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        file.absolutePath
    }.onFailure { Log.w(TAG, "Cannot import image", it) }.getOrNull()

    /**
     * Copies a picked picture, GIF or video for blackout into app storage (with the scene images, so backups
     * include it). Returns the stored path and whether it is a video.
     */
    fun importBlackoutMedia(uri: Uri): Pair<String, BlackoutMediaKind>? = runCatching {
        val type = context.contentResolver.getType(uri).orEmpty()
        val kind = if (type.startsWith("video/")) BlackoutMediaKind.VIDEO else BlackoutMediaKind.IMAGE
        val dir = java.io.File(context.filesDir, "images").apply { mkdirs() }
        val file = java.io.File(dir, "blackout-${java.util.UUID.randomUUID()}.${if (kind == BlackoutMediaKind.VIDEO) "video" else "img"}")
        context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        file.absolutePath to kind
    }.onFailure { Log.w(TAG, "Cannot import blackout media", it) }.getOrNull()

    /** Background and audio follow the scene on air: its camera (or the phone), and RTMP server on when needed. */
    private fun withSceneInput(s: AppSettings): AppSettings {
        val synced = s.withScenesSynced()
        val scene = synced.activeScene ?: return synced
        val usesCameras = scene.cameraId != null || scene.layers.any { it.kind == LayerKind.CAMERA && it.visible }
        return synced.copy(
            activeSceneId = scene.id,
            videoInput = if (scene.cameraId == null) VideoInput.PHONE else VideoInput.RTMP,
            activeCameraId = scene.cameraId ?: synced.activeCameraId,
            rtmpServerEnabled = synced.rtmpServerEnabled || usesCameras,
        )
    }

    /** Creates and releases camera slots to match settings, and tells the RTMP server which keys go where. */
    private fun syncCameras() {
        val s = settings
        val old = cameraSlots.associateBy { it.id }
        val slots = s.cameras.map { cam ->
            old[cam.id]?.also { it.camera = cam } ?: CameraSlot(
                context = context,
                camera = cam,
                latencyMs = s.ingestLatencyMs,
                settings = { settings },
                rtmpUrl = { djiRtmpUrl(it) },
                onMessage = { statusText = it },
            ).also { it.pipeline.muted = muted }
        }
        val kept = slots.map { it.id }.toSet()
        old.values.filter { it.id !in kept }.forEach { it.release() }
        slotOutputs.keys.retainAll(kept)
        slots.forEach { it.pipeline.latencyMs = s.ingestLatencyMs }
        cameraSlots = slots
        rtmpServer?.sinks = sinkMap()
    }

    private fun sinkMap() = cameraSlots.associate { it.camera.streamKey.trim() to it.pipeline }

    /**
     * The camera whose sound goes on air, or null for the phone microphone. A scene follows its background
     * unless it picks the phone mic or a camera; a camera that no longer exists falls back to the background.
     */
    private fun audioSlot(): CameraSlot? {
        val choice = settings.activeScene?.audio
        if (choice == AUDIO_PHONE_MIC) return null
        cameraSlots.firstOrNull { it.id == choice }?.let { return it }
        return if (usingIngest && settings.ingestAudio) activeSlot else null
    }

    /** Id of the camera whose sound is on air, or null for the phone microphone. */
    val audioOnAirId: String? get() = audioSlot()?.id

    /**
     * Keeps the phone mic running while the preview is on, so its meter moves before going live and while a
     * camera's sound is on air. When the mic is the stream's audio, RootEncoder owns it: starting the stream
     * only swaps the mic's receiver (MicrophoneSource.start on a running mic), so nothing restarts.
     */
    private fun syncMicMeter() {
        val s = stream ?: return
        if (s.isStreaming && s.audioSource === micSource) return
        try {
            if (s.isOnPreview) {
                if (!micSource.isRunning()) {
                    if (!micSource.created) micSource.init(INGEST_SAMPLE_RATE, true, false, false)
                    micSource.start(discardPcm)
                }
            } else if (micSource.isRunning()) {
                micSource.stop()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Mic meter unavailable", e)
        }
    }

    /** Where a camera's decoder should render: the background, a picture-in-picture layer, or nowhere. */
    private fun targetSurface(slot: CameraSlot): Surface? {
        if (usingIngest && slot === activeSlot) return ingestSurface
        val layer = settings.activeScene?.layers?.firstOrNull {
            it.kind == LayerKind.CAMERA && it.visible && it.cameraId == slot.id
        } ?: return null
        return overlaySurfaces[layer.id]
    }

    /**
     * Points every camera's decoder at its Surface. A Surface takes only one producer at a time, so decoders
     * that move let go first, and attaching waits until every pending let-go is done. [then] runs after that.
     */
    private fun routeVideo(then: (() -> Unit)? = null) {
        then?.let { afterRoute += it }
        val audio = audioSlot()
        for (slot in cameraSlots) {
            slot.pipeline.audioOut = if (slot === audio) { pcm -> ingestAudioSource.setBuffer(pcm) } else null
        }
        for (slot in cameraSlots) {
            val current = slotOutputs[slot.id] ?: continue
            if (current === targetSurface(slot)) continue
            slotOutputs[slot.id] = null
            inflightDetaches++
            slot.pipeline.setOutput(null) {
                main.post {
                    inflightDetaches--
                    if (inflightDetaches == 0) attachOutputs()
                }
            }
        }
        if (inflightDetaches == 0) attachOutputs()
    }

    private fun attachOutputs() {
        val inUse = slotOutputs.values.filterNotNull().toMutableSet()
        for (slot in cameraSlots) {
            if (slotOutputs[slot.id] != null) continue
            val target = targetSurface(slot) ?: continue
            if (target in inUse) continue
            slotOutputs[slot.id] = target
            inUse += target
            slot.pipeline.setOutput(target)
        }
        val done = afterRoute.toList()
        afterRoute.clear()
        done.forEach { it() }
    }

    /**
     * Draws the scene on air. Adding, removing or changing a layer's content rebuilds the filters (cameras
     * leave their old layer Surfaces first); moving, resizing, cropping or rounding just updates the existing ones.
     */
    private fun applyScene() {
        if (stream == null) return
        val scene = settings.activeScene
        val layers = scene?.layers?.filter { it.visible }.orEmpty().filter {
            // While the front camera is off, a back camera box over the phone background would just repeat it.
            when (it.kind) {
                LayerKind.FRONT_CAMERA -> frontOn
                LayerKind.BACK_CAMERA -> usingIngest || !frontPaused
                else -> true
            }
        }
        val structure = listOf<Any?>(scene?.id, usingIngest) + layers.map {
            listOf(it.id, it.kind, it.cameraId, it.imagePath, it.text, it.textColor, it.url, it.browserWidth, it.browserHeight)
        }
        if (structure == appliedSceneStructure) {
            for (layer in layers) overlayFilters[layer.id]?.let { place(it, layer) }
            updateLiveText()
            return
        }
        appliedSceneStructure = structure
        val generation = ++sceneGeneration
        overlaySurfaces = emptyMap()
        routeVideo {
            if (generation != sceneGeneration) return@routeVideo
            releaseBrowsers() // before their Surfaces go away with the filters
            overlayFilters.clear()
            liveTexts.clear()
            val filters = mutableListOf<BaseFilterRender>()
            // Phone camera as background: delay it first (before the layers) to match the external cameras.
            sync.videoDelay = if (!usingIngest) com.irlstream.app.scene.DelayFilter(settings.fps).also { filters += it } else null
            val tap = if (!usingIngest && layers.any { it.kind == LayerKind.BACK_CAMERA }) {
                com.irlstream.app.scene.BackgroundTap().also { filters += it }
            } else {
                null
            }
            for (layer in layers) {
                val filter = createFilter(layer, generation) ?: continue
                if (layer.kind == LayerKind.BACK_CAMERA) (filter as CameraLayerFilter).background = tap
                overlayFilters[layer.id] = filter
                place(filter, layer)
                filters += filter
            }
            sceneFilters = filters
            showFilters() // the mute/blackout symbols (or the blackout picture) stay on top
            layoutVersion++
            keepAlive.removeCallbacks(liveTextTick)
            if (layers.any { it.kind == LayerKind.CLOCK || it.kind == LayerKind.STATS }) keepAlive.post(liveTextTick)
        }
    }

    /** Puts the scene and what covers it on air together, between two frames. */
    private fun showFilters() {
        sceneRender?.filters = sceneFilters + statusFilters
    }

    /**
     * Call right before the GL pipeline starts: it starts empty, so the scene is built again. The blackout or mute
     * cover is there from the very first frame; layers follow once the cameras have left their old Surfaces.
     */
    private fun prepareGl() {
        val gl = stream?.getGlInterface() ?: return
        val render = com.irlstream.app.scene.SceneRender()
        sceneRender = render
        gl.setFilter(render)
        gl.addFilter(render.preview)
        sceneFilters = emptyList()
        appliedSceneStructure = null
        applyBlackout()
        applyScene()
    }

    /** After something that may have stopped the GL pipeline: lets go of everything that drew into its Surfaces. */
    private fun releaseIfGlStopped() {
        if (stream?.getGlInterface()?.isRunning != false) return
        releasePhoneCameras()
        releaseBrowsers()
        releaseBlackoutMedia()
        sceneGeneration++ // Surfaces still on their way from the old pipeline no longer count
        overlaySurfaces = emptyMap()
        routeVideo()
    }

    private fun createFilter(layer: SceneLayer, generation: Int): BaseFilterRender? = try {
        when (layer.kind) {
            LayerKind.CAMERA, LayerKind.FRONT_CAMERA, LayerKind.BACK_CAMERA -> {
                overlayAspect[layer.id] = 9f / 16f
                lateinit var filter: CameraLayerFilter
                filter = CameraLayerFilter { surface ->
                    main.post {
                        if (generation == sceneGeneration && overlayFilters[layer.id] === filter) {
                            overlaySurfaces = overlaySurfaces + (layer.id to surface)
                            routeVideo()
                            feedPhoneCameras()
                        }
                    }
                }
                filter
            }
            LayerKind.BROWSER -> {
                val url = layer.url.trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    null
                } else {
                    val w = layer.browserWidth.coerceIn(16, 3840)
                    val h = layer.browserHeight.coerceIn(16, 2160)
                    overlayAspect[layer.id] = h.toFloat() / w
                    lateinit var filter: CameraLayerFilter
                    filter = CameraLayerFilter(w, h, useAlpha = true) { surface ->
                        main.post {
                            if (generation == sceneGeneration && overlayFilters[layer.id] === filter) {
                                browserSources.remove(layer.id)?.release()
                                browserSources[layer.id] = com.irlstream.app.scene.BrowserSource(context, url, w, h, surface)
                            }
                        }
                    }
                    filter
                }
            }
            LayerKind.IMAGE -> {
                val bitmap = layer.imagePath?.let { decodeImage(it) }
                if (bitmap == null) {
                    null
                } else {
                    overlayAspect[layer.id] = bitmap.height.toFloat() / bitmap.width.coerceAtLeast(1)
                    ImageObjectFilterRender().apply { setImage(bitmap) }
                }
            }
            LayerKind.TEXT -> {
                val text = layer.text.ifBlank { " " }
                setTextAspect(layer.id, text, text)
                TextObjectFilterRender().apply { setText(text, TEXT_SIZE, layer.textColor) }
            }
            LayerKind.CLOCK, LayerKind.STATS -> {
                val text = liveText(layer)
                setTextAspect(layer.id, text, referenceText(layer))
                liveTexts[layer.id] = text
                TextObjectFilterRender().apply { setText(text, TEXT_SIZE, layer.textColor) }
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Cannot create layer ${layer.kind}", e)
        null
    }

    /** A picture for a layer, a large photo scaled down (by halves) to about what the stream can show. */
    private fun decodeImage(path: String) = BitmapFactory.Options().run {
        inJustDecodeBounds = true
        BitmapFactory.decodeFile(path, this)
        inSampleSize = com.irlstream.app.scene.imageSampleSize(outWidth, outHeight)
        inJustDecodeBounds = false
        BitmapFactory.decodeFile(path, this)
    }

    /** Web pages of browser layers, by layer id; they draw into their layer's Surface. */
    private val browserSources = HashMap<String, com.irlstream.app.scene.BrowserSource>()

    private fun releaseBrowsers() {
        browserSources.values.forEach { it.release() }
        browserSources.clear()
    }

    /** Text layers keep their font size: [reference] sets the scale, [text] the actual width. */
    private fun setTextAspect(id: String, text: String, reference: String) {
        val paint = Paint().apply { textSize = TEXT_SIZE }
        val ref = paint.measureText(reference).coerceAtLeast(1f)
        val h = paint.fontMetrics.let { it.descent - it.ascent }
        overlayAspect[id] = h / ref
        textWidthFactor[id] = paint.measureText(text).coerceAtLeast(1f) / ref
    }

    private val textWidthFactor = HashMap<String, Float>()
    /** Current text of each clock/stats layer, to update only when it changes. */
    private val liveTexts = HashMap<String, String>()

    private fun referenceText(layer: SceneLayer): String = when (layer.kind) {
        LayerKind.CLOCK -> if (layer.clockSeconds) "00:00:00" else "00:00"
        else -> "6.0 Mbps · LIVE 0:00:00"
    }

    private fun liveText(layer: SceneLayer): String = when (layer.kind) {
        LayerKind.CLOCK -> java.text.SimpleDateFormat(if (layer.clockSeconds) "HH:mm:ss" else "HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date())
        LayerKind.STATS -> buildList {
            val items = layer.statItems
            if (StatItem.BITRATE in items) add("%.1f Mbps".format(sendKbps / 1000.0))
            if (StatItem.LIVE_TIME in items) {
                val s = if (liveSinceMs > 0) (System.currentTimeMillis() - liveSinceMs) / 1000 else 0
                add(if (liveState == LiveState.OFFLINE) "OFFLINE" else "LIVE %d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60))
            }
            if (StatItem.RTT in items && rttMs > 0) add("$rttMs ms")
            if (StatItem.VIEWERS in items) twitchViewers?.takeIf { it >= 0 }?.let { add(if (it == 1) "1 viewer" else "$it viewers") }
            if (StatItem.CAMERA_FPS in items) {
                Regex("(\\d+) fps").find(ingestInfo)?.let { add("${it.groupValues[1]} fps") }
            }
        }.joinToString("  ·  ").ifEmpty { " " }
        else -> layer.text
    }

    private fun updateLiveText() {
        val layers = settings.activeScene?.layers.orEmpty()
        for (layer in layers) {
            if (layer.kind != LayerKind.CLOCK && layer.kind != LayerKind.STATS) continue
            val filter = overlayFilters[layer.id] as? TextObjectFilterRender ?: continue
            val text = liveText(layer)
            if (text == liveTexts[layer.id]) continue
            liveTexts[layer.id] = text
            setTextAspect(layer.id, text, referenceText(layer))
            filter.setText(text, TEXT_SIZE, layer.textColor)
            place(filter, layer)
            layoutVersion++
        }
    }

    private val liveTextTick = object : Runnable {
        override fun run() {
            updateLiveText()
            keepAlive.postDelayed(this, 500)
        }
    }

    /**
     * Where a layer of the scene on air is drawn, as fractions of the frame; null while it is not drawn. Position
     * and size are percent of the frame; height follows from the content's aspect ratio.
     */
    fun layerRect(layer: SceneLayer): RectF? {
        val filter = overlayFilters[layer.id] ?: return null
        val frameAspect = settings.resolution.width.toFloat() / settings.resolution.height
        val left = layer.x / 100f
        val top = layer.y / 100f
        var width = layer.size / 100f
        var height = width * (overlayAspect[layer.id] ?: 1f) * frameAspect
        if (filter is CameraLayerFilter && layer.cropEnabled) {
            val visibleW = (1f - (layer.cropLeft + layer.cropRight) / 100f).coerceAtLeast(0.05f)
            val visibleH = (1f - (layer.cropTop + layer.cropBottom) / 100f).coerceAtLeast(0.05f)
            height *= visibleH / visibleW
        }
        // Text keeps its font size, so its width follows the text.
        if (layer.kind != LayerKind.IMAGE && filter !is CameraLayerFilter) width *= textWidthFactor[layer.id] ?: 1f
        return RectF(left, top, left + width, top + height)
    }

    private fun place(filter: BaseFilterRender, layer: SceneLayer) {
        val rect = layerRect(layer) ?: return
        if (filter is CameraLayerFilter) {
            val crop = if (layer.cropEnabled) layer else null
            filter.look = CameraLayerLook(
                left = rect.left,
                top = rect.top,
                width = rect.width(),
                height = rect.height(),
                cropLeft = (crop?.cropLeft ?: 0f) / 100f,
                cropTop = (crop?.cropTop ?: 0f) / 100f,
                cropRight = (crop?.cropRight ?: 0f) / 100f,
                cropBottom = (crop?.cropBottom ?: 0f) / 100f,
                radius = if (layer.roundedEnabled) layer.cornerRadius / 100f else 0f,
                // The back camera shown again is the finished background, already upright.
                turns = when {
                    // Unmirrored, the front sensor's picture arrives half a turn from the back one's.
                    layer.kind == LayerKind.FRONT_CAMERA -> displayTurns() + 2
                    layer.kind == LayerKind.BACK_CAMERA && usingIngest -> displayTurns()
                    else -> 0
                },
                mirror = layer.kind == LayerKind.FRONT_CAMERA && layer.mirror,
            )
            return
        }
        if (filter !is BaseObjectFilterRender) return
        filter.setScale(rect.width() * 100f, rect.height() * 100f)
        filter.setPosition(layer.x, layer.y)
    }

    /** The lens the back camera is locked to: the saved choice, else the main lens. */
    val activeLensId: String?
        get() = settings.backLensId?.takeIf { id -> lenses.any { it.id == id } }
            ?: CameraLenses.mainLens(lenses)?.id

    /** One full try at reaching the receiver, with everything that exists only for it. */
    private inner class Attempt : SrtlaClientListener {
        /** Between adaptive bitrate and the encoder. */
        val calmBitrate = com.irlstream.app.abr.CalmBitrate { stream?.setVideoBitrateOnFly(it) }
            .apply { setTarget(settings.bitrateKbps * 1000) }
        /** RTMP only. */
        var rtmpAdapter: QueueAwareBitrateAdapter? = null
        /** SRT and SRTLA only: the tunnel RootEncoder sends through, and what it needs once that is up. */
        private var srtla: SrtlaClient? = null
        private var srtUri: Uri? = null
        private var abr: AdaptiveBitrate? = null
        val tunnelled: Boolean get() = srtla != null

        private val current: Boolean get() = connection.attempt === this

        fun startSrt(uri: Uri, host: String, port: Int, bonded: Boolean) {
            srtUri = uri
            srtla = SrtlaClient(context, passThrough = !bonded, listener = this).also { it.start(host, port) }
        }

        private val abrTick = object : Runnable {
            override fun run() {
                val client = srtla ?: return
                val rtt = client.rttMs()
                abr?.update(rtt, client.packetsInFlight().toDouble())
                rttMs = rtt.toInt()
                links = client.links()
                main.postDelayed(this, 200)
            }
        }

        override fun onSrtlaReady(localPort: Int) {
            main.post {
                if (!current || stream == null) return@post
                val uri = srtUri ?: return@post
                val path = uri.encodedPath.orEmpty()
                val query = uri.encodedQuery?.let { "?$it" }.orEmpty()
                val localUrl = "srt://127.0.0.1:$localPort$path$query"
                Log.i(TAG, "SRT via local tunnel $localUrl")
                if (settings.adaptiveBitrate) {
                    abr = AdaptiveBitrate(settings.bitrateKbps * 1000) { bitrate ->
                        main.post {
                            if (!current) return@post
                            calmBitrate.setTarget(bitrate)
                            targetKbps = bitrate / 1000L
                        }
                    }
                }
                main.removeCallbacks(abrTick)
                main.post(abrTick)
                startStream(localUrl)
            }
        }

        override fun onSrtlaError(message: String) {
            main.post { if (current) handleFailure(message) }
        }

        fun close() {
            main.removeCallbacks(abrTick)
            srtla?.stop()
            srtla = null
        }
    }

    fun attachView(view: SurfaceView) {
        previewView = view
        if (stream == null) {
            stream = GenericStream(context, this, cameraSource, micSource).apply {
                getGlInterface().autoHandleOrientation = true
                // Keep drawing when the background has no new frames, so layers (other cameras) stay live.
                getGlInterface().setForceRender(true, 30)
                // Show the whole frame (black bars on wider screens), so layers are placed where the stream has them.
                getGlInterface().setAspectRatioMode(com.pedro.encoder.utils.gl.AspectRatioMode.Adjust)
            }
            lenses = CameraLenses.backLenses(context)
            settings = withSceneInput(settings)
            (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, main)
            syncCameras()
            applyServer()
            closeUnwantedPhoneCameras()
            applyInput()
            applyScene()
        }
    }

    /** The SurfaceView the preview is drawn into right now. */
    private var previewedView: SurfaceView? = null

    /**
     * [view] is the screen's SurfaceView whose surface just became ready. With a second app window (the app
     * launched again while open), the preview moves to the newest view instead of staying on a hidden one.
     */
    fun startPreview(view: SurfaceView) {
        previewView = view
        val s = stream
        if (s != null && s.isOnPreview && previewedView !== view) s.stopPreview()
        startPreview()
    }

    /** The preview's view changed size (the scene editor shrinks it). */
    fun previewResized(view: SurfaceView, width: Int, height: Int) {
        if (view === previewedView) stream?.getGlInterface()?.setPreviewResolution(width, height)
    }

    /** A view's surface went away; only the one showing the preview stops it. */
    fun stopPreview(view: SurfaceView) {
        if (view === previewedView) stopPreview()
    }

    fun startPreview() {
        val s = stream ?: return
        val view = previewView ?: return
        if (s.isOnPreview) return
        if (s.isStreaming || prepare()) {
            onBackCamera = cameraSource.getCameraFacing() == CameraHelper.Facing.BACK
            if (hasPhoneSources && !onBackCamera && !s.isStreaming) {
                cameraSource.switchCamera()
                onBackCamera = true
            }
            // Lock the back camera to one physical lens so the phone can't switch lenses on its own.
            openedLens = wantedLens()
            apiManager()?.setPhysicalCamera(openedLens)
            // A stopped GL pipeline drops its filters, so draw the scene's layers again.
            if (!s.getGlInterface().isRunning) prepareGl()
            s.startPreview(view)
            previewedView = view
            if (openedLens == null && onBackCamera) applyZoom(sharedZoom())
            feedPhoneCameras()
            syncMicMeter()
        } else {
            statusText = "Camera/encoder setup failed"
        }
    }

    /** RootEncoder keeps its Camera2 manager private; we need it to set the lens before the camera opens. */
    private fun apiManager(): Camera2ApiManager? = runCatching {
        Camera2Source::class.java.getDeclaredField("camera").apply { isAccessible = true }
            .get(cameraSource) as Camera2ApiManager
    }.onFailure { Log.w(TAG, "No access to camera manager", it) }.getOrNull()

    fun selectLens(id: String) {
        if (id == activeLensId) return
        updateSettings(settings.copy(backLensId = id))
    }

    // --- Which phone cameras run, and how ---

    private fun sceneHas(kind: LayerKind) = settings.activeScene?.layers?.any { it.kind == kind && it.visible } == true

    /** The scene on air has a phone camera source; the stream's own phone camera is then always the back one. */
    val hasPhoneSources: Boolean
        get() = settings.activeScene?.layers?.any { it.kind == LayerKind.FRONT_CAMERA || it.kind == LayerKind.BACK_CAMERA } == true

    /** Whether the zoom buttons have something to act on. */
    val backCameraShown: Boolean get() = if (usingIngest) sceneHas(LayerKind.BACK_CAMERA) else onBackCamera

    private val cameraManager by lazy { context.getSystemService(Context.CAMERA_SERVICE) as CameraManager }

    private fun phoneCameraId(facing: Int): String? = cameraManager.cameraIdList.firstOrNull {
        cameraManager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing
    }

    private val canRunBoth: Boolean by lazy {
        val back = phoneCameraId(CameraCharacteristics.LENS_FACING_BACK)
        val front = phoneCameraId(CameraCharacteristics.LENS_FACING_FRONT)
        Build.VERSION.SDK_INT >= 30 && back != null && front != null &&
            runCatching { cameraManager.concurrentCameraIds.any { back in it && front in it } }.getOrDefault(false)
    }

    private val activeLens: Lens? get() = lenses.firstOrNull { it.id == activeLensId }

    /** The back camera is on screen, either as the background or as a layer. */
    private val backNeeded: Boolean get() = !usingIngest || sceneHas(LayerKind.BACK_CAMERA)

    /**
     * The front camera runs for this scene. Two cameras only work when the back one is not locked to a lens, and
     * the telephoto is then out of reach, so choosing it switches the front camera off until another zoom.
     */
    private val frontOn: Boolean
        get() = sceneHas(LayerKind.FRONT_CAMERA) && (!backNeeded || (canRunBoth && (activeLens?.zoom ?: 1f) < 2f))

    /** The zoom ratio standing in for the chosen lens while both cameras run. */
    private fun sharedZoom(): Float {
        val zoom = activeLens?.zoom ?: 1f
        if (zoom >= 0.99f) return 1f
        val id = phoneCameraId(CameraCharacteristics.LENS_FACING_BACK) ?: return 1f
        val range = if (Build.VERSION.SDK_INT >= 30) {
            cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        } else {
            null
        }
        return range?.lower ?: 1f
    }

    /** Closes what the scene no longer wants, before the stream's own camera or the other one opens. */
    private fun closeUnwantedPhoneCameras() {
        if (!frontOn) {
            frontCamera?.close()
            frontCamera = null
        }
        if (!usingIngest || !sceneHas(LayerKind.BACK_CAMERA)) {
            backCamera?.close()
            backCamera = null
        }
        val paused = sceneHas(LayerKind.FRONT_CAMERA) && !frontOn
        if (paused && !frontPaused && !canRunBoth) statusText = "This phone cannot run both cameras at once"
        frontPaused = paused
    }

    /** The lens the stream's own back camera must be opened with: locked, or free while the front one runs. */
    private fun wantedLens(): String? = if (onBackCamera && !(frontOn && backNeeded)) activeLensId else null

    /** Brings the stream's own phone camera in line with the scene and the chosen zoom. */
    private fun applyBackLens() {
        val s = stream ?: return
        if (s.videoSource !== cameraSource) return
        try {
            if (!onBackCamera && hasPhoneSources) {
                openedLens = null
                apiManager()?.setPhysicalCamera(null)
                cameraSource.switchCamera()
                onBackCamera = true
                torch = false
            }
            if (!onBackCamera) return
            val lens = wantedLens()
            if (lens != openedLens) {
                openedLens = lens
                apiManager()?.setPhysicalCamera(lens)
                if (cameraSource.isRunning()) {
                    if (lens != null) {
                        cameraSource.openPhysicalCamera(lens)
                    } else {
                        phoneCameraId(CameraCharacteristics.LENS_FACING_BACK)?.let { cameraSource.openCameraId(it) }
                    }
                    torch = false
                }
            }
            if (lens == null) applyZoom(sharedZoom())
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open lens", e)
            statusText = "Cannot use that lens"
        }
    }

    /** A camera that is still opening drops the zoom, so it is set a few times over the first seconds. */
    private fun applyZoom(ratio: Float) {
        main.removeCallbacksAndMessages(ZOOM_TOKEN)
        for (delay in longArrayOf(0, 150, 400, 800, 1500, 3000)) {
            main.postAtTime(
                { if (openedLens == null && onBackCamera) runCatching { cameraSource.setZoom(ratio) } },
                ZOOM_TOKEN,
                SystemClock.uptimeMillis() + delay,
            )
        }
    }

    /** Points the phone camera layers' own cameras at their layer Surfaces. */
    private fun feedPhoneCameras() {
        val layers = settings.activeScene?.layers.orEmpty()
        fun surfaceOf(kind: LayerKind) = layers.firstOrNull { it.kind == kind && it.visible }?.let { overlaySurfaces[it.id] }

        val front = surfaceOf(LayerKind.FRONT_CAMERA)
        if (frontOn && front != null) {
            val id = phoneCameraId(CameraCharacteristics.LENS_FACING_FRONT) ?: return
            val camera = frontCamera ?: com.irlstream.app.scene.PhoneCamera(context, id) {
                statusText = "Cannot open the front camera"
            }.also { frontCamera = it }
            camera.show(front, null, 1f, settings.fps)
        } else {
            frontCamera?.show(null, null, 1f, settings.fps)
        }

        val back = surfaceOf(LayerKind.BACK_CAMERA)
        if (usingIngest && back != null) {
            val id = phoneCameraId(CameraCharacteristics.LENS_FACING_BACK) ?: return
            val camera = backCamera ?: com.irlstream.app.scene.PhoneCamera(context, id) {
                statusText = "Cannot open the back camera"
            }.also { backCamera = it }
            val shared = frontOn
            camera.show(back, if (shared) null else activeLensId, if (shared) sharedZoom() else 1f, settings.fps)
        } else {
            backCamera?.show(null, null, 1f, settings.fps)
        }
    }

    private fun releasePhoneCameras() {
        frontCamera?.close()
        frontCamera = null
        backCamera?.close()
        backCamera = null
    }

    /** Quarter turns that stand a camera picture upright for the way the phone is held. */
    private fun displayTurns(): Int {
        return if (landscapeOrientation() == 180) 1 else 3
    }

    private var lastLandscape = 0

    /**
     * RootEncoder's camera orientation for the way the phone is held: 0 or 180. The app is landscape only, but behind
     * the home or lock screen the display is upright; then this is the way it was before, so the stream stays wide.
     */
    private fun landscapeOrientation(): Int {
        val now = CameraHelper.getCameraOrientation(context)
        if (now == 0 || now == 180) lastLandscape = now
        return lastLandscape
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            landscapeOrientation() // remember it for when the display is upright
            for (layer in settings.activeScene?.layers.orEmpty()) overlayFilters[layer.id]?.let { place(it, layer) }
        }
    }

    /** The screen went away. While live, RootEncoder only lets go of the preview and keeps encoding. */
    fun stopPreview() {
        val s = stream ?: return
        if (s.isOnPreview) s.stopPreview()
        previewedView = null
        syncMicMeter()
        // Not live: the GL pipeline (and the layers' Surfaces) stopped; startPreview builds the scene again.
        releaseIfGlStopped()
    }

    // --- Running in the background (StreamService) ---

    /** Something that must keep going when the phone is locked or the app is left. */
    val needsBackground: Boolean
        get() = connection.wanted || cameraSlots.any { it.djiWanted || it.connected }

    private val keepAlive = Handler(Looper.getMainLooper())
    private var background = BackgroundState.OFF

    private val keepAliveTick = object : Runnable {
        override fun run() {
            updateBackgroundService()
            sync.tick(micSource.isRunning())
            tickTwitchViewers()
            keepAlive.postDelayed(this, 1000)
        }
    }

    init {
        keepAlive.post(keepAliveTick)
    }

    /** Starts or stops the background service to match [needsBackground]. */
    fun updateBackgroundService() {
        val (next, command) = background.update(needsBackground)
        background = next
        when (command) {
            BackgroundState.Command.START ->
                if (StreamService.start(context)) Log.i(TAG, "Background service on") else background = background.startFailed()
            BackgroundState.Command.STOP -> {
                StreamService.stop(context)
                Log.i(TAG, "Background service off")
            }
            BackgroundState.Command.NONE -> {}
        }
    }

    /** Stop in the notification: end the stream and every camera. The service stops itself. */
    fun stopEverything() {
        goOffline()
        cameraSlots.filter { it.djiWanted }.forEach { stopDjiCamera(it.id) }
        background = BackgroundState.STOPPED_BY_USER
    }

    fun updateSettings(requested: AppSettings) {
        val newSettings = withSceneInput(requested)
        val old = settings
        val needsRestart = newSettings.resolution != old.resolution ||
            newSettings.fps != old.fps || newSettings.codec != old.codec
        settings = newSettings
        SettingsStore.save(context, newSettings)
        // Blacked out with a scene, and another scene is going on air: cover it before anything switches.
        val covered = blackout.sceneGoingOnAir(newSettings.activeScene?.id, newSettings.blackoutSceneId)
        if (covered != blackout) {
            blackout = covered
            applyBlackout()
        }
        // A replaced blackout file is no longer needed.
        old.blackoutMediaPath?.takeIf { it != newSettings.blackoutMediaPath }?.let { runCatching { java.io.File(it).delete() } }
        val blackoutChanged = newSettings.blackoutMode != old.blackoutMode ||
            newSettings.blackoutMediaPath != old.blackoutMediaPath || newSettings.blackoutFill != old.blackoutFill
        if (chatVisible && (newSettings.twitchChannel != old.twitchChannel || newSettings.twitchClientId != old.twitchClientId)) {
            refreshChat()
        }
        val s = stream ?: return
        syncCameras()
        applyServer()
        closeUnwantedPhoneCameras()
        applyInput()
        applyBackLens()
        routeVideo()
        applyScene()
        feedPhoneCameras()
        if (blackoutChanged && videoBlackedOut) applyBlackout()
        if (needsRestart && !s.isStreaming && s.isOnPreview) {
            s.stopPreview()
            startPreview()
        }
    }

    /** Runs the RTMP server while it is enabled; restarts it when the port changes. */
    private fun applyServer() {
        val wanted = if (settings.rtmpServerEnabled) settings.rtmpServerPort else null
        if (wanted == serverPort) return
        rtmpServer?.stop()
        rtmpServer = null
        serverPort = null
        ingestError = ""
        if (wanted == null) return
        try {
            rtmpServer = RtmpServer(wanted, sinkMap()).also { it.start() }
            serverPort = wanted
        } catch (e: Exception) {
            Log.w(TAG, "Cannot start RTMP server", e)
            ingestError = "RTMP server cannot use port $wanted"
        }
    }

    /** Points the stream at the phone camera + mic or at the ingest's decoded video + audio. */
    private fun applyInput() {
        val s = stream ?: return
        try {
            if (usingIngest) {
                if (s.videoSource !== ingestVideoSource) s.changeVideoSource(ingestVideoSource)
                torch = false
            } else {
                if (s.videoSource !== cameraSource) {
                    openedLens = wantedLens()
                    apiManager()?.setPhysicalCamera(openedLens)
                    s.changeVideoSource(cameraSource)
                }
            }
            val audio = if (audioSlot() != null) ingestAudioSource else micSource
            if (s.audioSource !== audio) {
                // changeAudioSource re-creates the new source's recorder (init), which breaks a mic that is
                // running for its meter; and offline, a running mic would make RootEncoder start the new source.
                if (micSource.isRunning() && (audio === micSource || !s.isStreaming)) micSource.stop()
                s.changeAudioSource(audio)
                Log.i(TAG, "Audio: ${audioSlot()?.camera?.name ?: "phone mic"}")
            }
            syncMicMeter()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot switch input", e)
            statusText = "Cannot switch video input"
        }
    }

    private fun prepare(): Boolean {
        val s = stream ?: return false
        val st = settings
        // prepareAudio re-creates the audio source; the mic must not be running just for its meter then.
        if (!s.isStreaming && micSource.isRunning()) micSource.stop()
        return try {
            s.setVideoCodec(if (st.codec == Codec.H265) VideoCodec.H265 else VideoCodec.H264)
            val rotation = landscapeOrientation()
            val videoOk = s.prepareVideo(
                width = st.resolution.width,
                height = st.resolution.height,
                bitrate = st.bitrateKbps * 1000,
                fps = st.fps,
                rotation = rotation,
            )
            val audioOk = s.prepareAudio(INGEST_SAMPLE_RATE, true, st.audioBitrateKbps * 1000)
            videoOk && audioOk
        } catch (e: Exception) {
            Log.w(TAG, "Prepare failed", e)
            false
        }
    }

    fun toggleLive() {
        if (connection.wanted) goOffline() else goLive()
    }

    private fun goLive() {
        val url = settings.selected?.url?.trim().orEmpty()
        if (url.isEmpty()) {
            statusText = "No stream URL configured"
            return
        }
        if (stream == null) {
            statusText = "Allow the camera and microphone first"
            return
        }
        background = background.userStartedSomething()
        statusText = "Connecting…"
        connect(url, again = false)
    }

    private fun connect(url: String, again: Boolean) {
        val s = stream ?: return
        val attempt = Attempt()
        connection = Connection.Connecting(attempt, again)
        if (!s.isStreaming && !s.isOnPreview && !prepare()) {
            abortLive("Encoder setup failed")
            return
        }
        val uri = Uri.parse(url)
        when (uri.scheme?.lowercase()) {
            "rtmp", "rtmps" -> {
                // Follows the send queue, not the measured bitrate: a calm (or blacked out) picture needs little, and
                // taking that for a slow connection would leave it blurry when things start moving again.
                val audio = settings.audioBitrateKbps * 1000
                if (settings.adaptiveBitrate) {
                    attempt.rtmpAdapter = QueueAwareBitrateAdapter(settings.bitrateKbps * 1000 + audio) { bitrate ->
                        attempt.calmBitrate.setTarget((bitrate - audio).coerceAtLeast(MIN_VIDEO_BITRATE))
                    }
                }
                s.getStreamClient().setReTries(1000)
                startStream(url)
            }
            "srt", "srtla" -> startSrt(attempt, uri, bonded = uri.scheme.equals("srtla", true))
            else -> abortLive("Unsupported URL. Use rtmp://, rtmps://, srt:// or srtla://")
        }
    }

    private fun startSrt(attempt: Attempt, uri: Uri, bonded: Boolean) {
        val host = uri.host
        val port = uri.port
        if (host.isNullOrEmpty() || port <= 0) {
            abortLive("SRT URL needs host and port, like srt://host:9000")
            return
        }
        statusText = if (bonded) "Bonding networks…" else "Connecting SRT…"
        attempt.startSrt(uri, host, port, bonded)
    }

    /** With the screen off, connecting again also starts the GL pipeline again, so the scene has to come back. */
    private fun startStream(url: String) {
        val s = stream ?: return
        val gl = s.getGlInterface()
        val starts = !gl.isRunning
        if (starts) prepareGl()
        s.startStream(url)
        val display = CameraHelper.getCameraOrientation(context)
        if (starts && !usingIngest && (display == 90 || display == 270)) {
            // Starting took over the upright home or lock screen; keep the picture the way the app shows it.
            gl.setIsPortrait(false)
            gl.setCameraOrientation(if (landscapeOrientation() == 0) 270 else 90)
        }
    }

    /** Going live cannot work as set up: back to offline with the reason shown (not stuck on "Connecting"). */
    private fun abortLive(reason: String) {
        Log.w(TAG, "Cannot go live: $reason")
        goOffline()
        statusText = reason
    }

    /** Stops sending and closes the attempt; [next] says whether another one follows. */
    private fun closeAttempt(next: Connection<Attempt>) {
        val attempt = connection.attempt
        connection = next // first, so anything the closing sets off is recognised as old news
        stream?.let { if (it.isStreaming) it.stopStream() }
        releaseIfGlStopped()
        syncMicMeter()
        attempt?.close()
    }

    private fun goOffline() {
        // Only what belongs to being live: camera routing and other work also waits in this handler.
        main.removeCallbacks(reconnect)
        closeAttempt(Connection.Offline)
        statusText = ""
        links = emptyList()
        sendKbps = 0
        targetKbps = 0
        liveSinceMs = 0
    }

    private fun handleFailure(reason: String) {
        Log.w(TAG, "Failure: $reason")
        if (!connection.canFail) return
        val url = settings.selected?.url?.trim().orEmpty()
        val isRtmp = url.startsWith("rtmp", ignoreCase = true)
        if (isRtmp && stream?.getStreamClient()?.reTry(5000, reason, null) == true) {
            connection = connection.retrying()
            statusText = "Reconnecting: $reason"
            return
        }
        closeAttempt(Connection.WaitingToRestart)
        statusText = "Reconnecting in 5 s: $reason"
        main.removeCallbacks(reconnect)
        main.postDelayed(reconnect, 5000)
    }

    private val reconnect: Runnable = Runnable {
        if (connection == Connection.WaitingToRestart) connect(settings.selected?.url?.trim().orEmpty(), again = true)
    }

    // --- Twitch chat (screen only) ---

    val chat = com.irlstream.app.chat.TwitchChat()
    private val twitchAuth = com.irlstream.app.chat.TwitchAuth(context)
    var chatVisible by mutableStateOf(false)
        private set
    /** Signed-in Twitch account, or null. */
    var twitchLogin by mutableStateOf(twitchAuth.login)
        private set
    /** Progress of signing in: the code to enter, or an error. Empty when idle. */
    var twitchSignInText by mutableStateOf("")
        private set
    /** Where to enter the code; the settings screen opens it in the browser. */
    var twitchSignInUrl by mutableStateOf<String?>(null)
        private set
    @Volatile private var signInGeneration = 0

    /**
     * Viewers on the Twitch channel (Settings › Chat, else the signed-in account) while live: null = unknown
     * (offline here, not signed in, or not checked yet), [VIEWERS_NOT_LIVE] = Twitch doesn't show the stream yet.
     */
    var twitchViewers by mutableStateOf<Int?>(null)
        private set
    private var viewersCheckedAt = 0L
    private var viewersBusy = false

    /** Every 30 s while live (Twitch updates the number about once a minute). Called from the 1 s tick. */
    private fun tickTwitchViewers() {
        val clientId = settings.twitchClientId.trim()
        val channel = settings.twitchChannel.trim().ifBlank { twitchLogin.orEmpty() }
        if (!settings.twitchViewerCount || !connection.wanted || twitchLogin == null || clientId.isEmpty() || channel.isEmpty()) {
            twitchViewers = null
            viewersCheckedAt = 0L
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (viewersBusy || (viewersCheckedAt != 0L && now - viewersCheckedAt < 30_000)) return
        viewersBusy = true
        viewersCheckedAt = now
        Thread {
            val result = runCatching {
                twitchAuth.ensureValid(clientId) // refreshes an expired token
                twitchAuth.viewerCount(clientId, channel)
            }
            main.post {
                viewersBusy = false
                if (!connection.wanted) return@post
                result.onSuccess { twitchViewers = it ?: VIEWERS_NOT_LIVE }
                    .onFailure { Log.w(TAG, "Twitch viewer count: ${it.message}") }
            }
        }.start()
    }

    fun toggleChat() {
        chatVisible = !chatVisible
        if (chatVisible) refreshChat()
    }

    /** (Re)connects chat to the configured channel, signed in when possible. */
    fun refreshChat() {
        val s = settings
        Thread {
            val login = twitchAuth.ensureValid(s.twitchClientId.trim())
            val token = if (login != null) twitchAuth.accessToken else null
            main.post {
                twitchLogin = login ?: twitchAuth.login.takeIf { twitchAuth.accessToken != null }
                chat.connect(s.twitchChannel.ifBlank { login.orEmpty() }, token, login)
            }
        }.start()
    }

    fun startTwitchSignIn(clientId: String) {
        val id = clientId.trim()
        if (id.isEmpty()) {
            twitchSignInText = "Enter your Twitch app's Client ID first."
            return
        }
        val generation = ++signInGeneration
        twitchSignInText = "Asking Twitch for a code…"
        Thread {
            try {
                val code = twitchAuth.startDeviceFlow(id)
                main.post {
                    twitchSignInText = "Enter the code ${code.userCode} at ${code.verificationUri.removePrefix("https://")}"
                    twitchSignInUrl = code.verificationUri
                }
                val login = twitchAuth.waitForSignIn(id, code) { generation != signInGeneration }
                main.post {
                    if (generation != signInGeneration) return@post
                    twitchSignInUrl = null
                    if (login != null) {
                        twitchLogin = login
                        twitchSignInText = ""
                        chat.disconnect()
                        refreshChat()
                    } else {
                        twitchSignInText = "The code expired. Try again."
                    }
                }
            } catch (e: Exception) {
                main.post { twitchSignInText = "Twitch sign-in failed: ${e.message}" }
            }
        }.start()
    }

    fun signOutOfTwitch() {
        signInGeneration++
        twitchAuth.signOut()
        twitchLogin = null
        twitchSignInText = ""
        twitchSignInUrl = null
        chat.disconnect()
        if (chatVisible) refreshChat()
    }

    /** The scene blackout puts on air, if that is the setting and the scene still exists. */
    private val blackoutScene: Scene?
        get() = if (settings.blackoutMode == BlackoutMode.SCENE) settings.scenes.firstOrNull { it.id == settings.blackoutSceneId } else null

    fun toggleBlackout() {
        val before = blackout
        if (!before.active) {
            val scene = blackoutScene
            blackout = Blackout.start(scene?.id, settings.activeScene?.id) // before the scene switches
            scene?.let { selectScene(it.id) }
        } else {
            val back = before.sceneToRestore(settings.activeScene?.id, settings.blackoutSceneId, settings.scenes.map { it.id })
            blackout = Blackout.Off // the cover stays on screen until applyBlackout below
            back?.let { selectScene(it) }
        }
        applyBlackout()
    }

    /** Last filters of the chain: what viewers see for blackout and mute (see [applyBlackout]). */
    private var statusFilters: List<BaseFilterRender> = emptyList()
    /** The user's blackout picture/GIF/video while it is on air. */
    private var blackoutMedia: com.irlstream.app.scene.BlackoutMedia? = null

    private fun releaseBlackoutMedia() {
        blackoutMedia?.release()
        blackoutMedia = null
    }

    /**
     * Blackout: the user's picture, GIF or video, or a scene of theirs (switched in [toggleBlackout]), else a
     * black picture with the blackout symbol (and the muted-mic symbol when muted too). Mic muted alone: the
     * picture stays, with a muted-mic badge in the top-left corner. The preview shows the same as the stream.
     * New filters every time: one that was in a stopped GL pipeline is not reused. The old cover stays until the new
     * one takes its place, so nothing shows in between.
     */
    private fun applyBlackout() {
        if (stream == null) return
        releaseBlackoutMedia()
        statusFilters = newStatusFilters()
        showFilters()
    }

    private fun newStatusFilters(): List<BaseFilterRender> {
        if (!videoBlackedOut && !muted) return emptyList()
        val frameW = settings.resolution.width.coerceAtLeast(1).toFloat()
        val frameH = settings.resolution.height.coerceAtLeast(1).toFloat()
        val badge = {
            ImageObjectFilterRender().apply {
                setImage(com.irlstream.app.scene.StatusSymbols.mutedBadge(256))
                val w = 7f
                setScale(w, w * frameW / frameH)
                setPosition(2f, 3f)
            }
        }
        if (!videoBlackedOut) return listOf(badge())
        if (blackout is Blackout.OnScene) return if (muted) listOf(badge()) else emptyList()
        val path = settings.blackoutMediaPath
        if (settings.blackoutMode == BlackoutMode.MEDIA && path != null) {
            val media = com.irlstream.app.scene.BlackoutMedia.create(
                path,
                video = settings.blackoutMediaKind == BlackoutMediaKind.VIDEO,
                frameW = 1280,
                frameH = (1280 * frameH / frameW).toInt(),
                fill = settings.blackoutFill,
                onError = { main.post { statusText = "Cannot play the blackout video" } },
            )
            if (media != null) {
                blackoutMedia = media
                return media.filters + if (muted) listOf(badge()) else emptyList()
            }
            statusText = "Cannot show the blackout picture"
        }
        return listOf(
            ImageObjectFilterRender().apply {
                setImage(com.irlstream.app.scene.StatusSymbols.blackout(1280, (1280 * frameH / frameW).toInt(), muted))
                setScale(100f, 100f)
                setPosition(0f, 0f)
            },
        )
    }
    fun toggleMute() {
        muted = !muted
        if (muted) micSource.mute() else micSource.unMute()
        cameraSlots.forEach { it.pipeline.muted = muted }
        applyBlackout()
    }

    fun switchCamera() {
        if (usingIngest || hasPhoneSources) return
        try {
            val toBack = cameraSource.getCameraFacing() != CameraHelper.Facing.BACK
            openedLens = if (toBack) activeLensId else null
            apiManager()?.setPhysicalCamera(openedLens)
            cameraSource.switchCamera()
            onBackCamera = cameraSource.getCameraFacing() == CameraHelper.Facing.BACK
            torch = false
        } catch (e: Exception) {
            statusText = "Cannot switch camera"
        }
    }

    fun toggleTorch() {
        if (usingIngest) return
        try {
            if (cameraSource.isLanternEnabled()) cameraSource.disableLantern() else cameraSource.enableLantern()
            torch = cameraSource.isLanternEnabled()
        } catch (e: Exception) {
            statusText = "No torch on this camera"
        }
    }

    fun release() {
        goOffline()
        stopPreview()
        releasePhoneCameras()
        releaseBrowsers()
        releaseBlackoutMedia()
        (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        rtmpServer?.stop()
        rtmpServer = null
        serverPort = null
        stream?.release()
        stream = null
        cameraSlots.forEach { it.release() }
        cameraSlots = emptyList()
    }

    override fun onConnectionStarted(url: String) {}

    override fun onConnectionSuccess() {
        main.post {
            connection = connection.succeeded()
            val live = connection as? Connection.Live ?: return@post
            live.attempt.calmBitrate.onConnected()
            statusText = ""
            if (liveSinceMs == 0L) liveSinceMs = System.currentTimeMillis()
        }
    }

    override fun onConnectionFailed(reason: String) {
        main.post { handleFailure(reason) }
    }

    override fun onNewBitrate(bitrate: Long) {
        main.post {
            if (!connection.wanted) return@post
            sendKbps = bitrate / 1000
            connection.attempt?.calmBitrate?.onMeasured((bitrate.toInt() - settings.audioBitrateKbps * 1000).coerceAtLeast(0))
        }
    }

    override fun onStreamingStats(report: com.pedro.common.StreamingStatsReport) {
        main.post { connection.attempt?.takeIf { !it.tunnelled }?.rtmpAdapter?.onStreamingStats(report) }
    }

    override fun onDisconnect() {
        main.post {
            if (connection is Connection.Live) handleFailure("Disconnected")
        }
    }

    override fun onAuthError() {
        main.post {
            goOffline() // clears the text, so the reason goes after it
            statusText = "Authentication failed: check the stream key"
        }
    }

    override fun onAuthSuccess() {}
}