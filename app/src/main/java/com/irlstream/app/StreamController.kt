package com.irlstream.app

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.irlstream.app.scene.LiveStats
import com.irlstream.app.scene.ScenePicture
import com.irlstream.app.audio.PhoneMic
import com.irlstream.app.live.LiveSession
import com.irlstream.app.video.PhoneCameras
import com.irlstream.app.video.Orientation
import com.irlstream.app.video.VideoRouter
import com.irlstream.app.chat.TwitchSession
import android.view.Surface
import com.irlstream.app.ingest.INGEST_SAMPLE_RATE
import com.irlstream.app.ingest.IngestVideoSource
import com.irlstream.app.ingest.LocalAddresses
import com.irlstream.app.ingest.RtmpServer
import com.irlstream.app.state.BackgroundState
import com.irlstream.app.state.Blackout
import com.irlstream.app.state.LiveState
import com.pedro.common.VideoCodec
import com.pedro.encoder.input.sources.audio.BufferAudioSource
import com.pedro.encoder.input.video.CameraHelper
import com.pedro.library.generic.GenericStream

private const val TAG = "stream"

/**
 * Owns the capture/encode/transport pipeline. RootEncoder's GenericStream does OpenGL preview,
 * MediaCodec encoding and RTMP/SRT with swappable video/audio sources (phone camera + mic, or the
 * RTMP ingest from an external camera); this class adds SRTLA bonding, adaptive bitrate and reconnects.
 */
class StreamController(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var stream: GenericStream? = null
    private var previewView: SurfaceView? = null
    /** Lines the phone camera and mic up with the external cameras. */
    val sync by lazy { com.irlstream.app.sync.CameraSync(context) { cameraSlots } }
    val mic = PhoneMic(sync)

    var settings by mutableStateOf(SettingsStore.load(context))
        private set
    var statusText by mutableStateOf("")
        private set
    /** The connection to the receiver. */
    val live: LiveSession = LiveSession(
        context,
        stream = { stream },
        settings = { settings },
        prepare = { prepare() },
        startStream = { startStream(it) },
        afterStop = {
            releaseIfGlStopped()
            syncMicMeter()
        },
        onStatus = { statusText = it },
    )
    var muted by mutableStateOf(false)
        private set
    private var blackout by mutableStateOf<Blackout>(Blackout.Off)
    /** The blackout button is on: viewers don't see the scene that was on air; everything stays connected. */
    val videoBlackedOut: Boolean get() = blackout.active
    private val orientation = Orientation(context)
    /** The phone's own cameras: which run, the lens, zoom and torch. */
    val phone = PhoneCameras(
        context,
        settings = { settings },
        usingIngest = { usingIngest },
        layerSurface = { picture.surface(it) },
        onMessage = { statusText = it },
    )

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
    private val router = VideoRouter<Surface>(
        cameras = { cameraSlots.map { it.id } },
        target = { id -> cameraSlots.firstOrNull { it.id == id }?.let(::targetSurface) },
        move = { id, surface, done ->
            cameraSlots.firstOrNull { it.id == id }?.pipeline?.setOutput(surface, done?.let { { main.post(it) } })
                ?: done?.invoke()
        },
    )

    /** Draws the scene on air, with the blackout and mute cover. */
    val picture: ScenePicture by lazy {
        ScenePicture(
            context,
            gl = { stream?.getGlInterface() },
            settings = { settings },
            usingIngest = { usingIngest },
            blackout = { blackout },
            muted = { muted },
            stats = { LiveStats(live.state == LiveState.OFFLINE, live.sinceMs, live.sendKbps, live.rttMs, twitch.viewers, ingestInfo) },
            phone = phone,
            orientation = orientation,
            sync = sync,
            route = { routeVideo(it) },
            onSurface = {
                routeVideo()
                phone.feedLayers()
            },
            onMessage = { statusText = it },
        )
    }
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
                main.post { router.released(surface) }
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
        val (next, scene) = settings.addScene()
        updateSettings(next)
        return scene
    }

    fun duplicateScene(id: String) = updateIfChanged(settings.duplicateScene(id))

    fun moveScene(id: String, delta: Int) = updateIfChanged(settings.moveScene(id, delta))

    fun restoreScenes(scenes: List<Scene>, activeId: String?) = updateSettings(settings.restoreScenes(scenes, activeId))

    fun deleteScene(id: String) = updateIfChanged(settings.deleteScene(id))

    /** A scene edit that could not apply returns the settings unchanged: nothing to save then. */
    private fun updateIfChanged(next: AppSettings) {
        if (next !== settings) updateSettings(next)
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
        router.retain(kept)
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

    private fun syncMicMeter() {
        stream?.let { mic.syncMeter(it) }
    }

    /** Where a camera's decoder should render: the background, a picture-in-picture layer, or nowhere. */
    private fun targetSurface(slot: CameraSlot): Surface? {
        if (usingIngest && slot === activeSlot) return ingestSurface
        val layer = settings.activeScene?.layers?.firstOrNull {
            it.kind == LayerKind.CAMERA && it.visible && it.cameraId == slot.id
        } ?: return null
        return picture.surface(layer.id)
    }

    /** Hands the on-air camera's sound to the stream and points every decoder at its Surface; then [then]. */
    private fun routeVideo(then: (() -> Unit)? = null) {
        val audio = audioSlot()
        for (slot in cameraSlots) {
            slot.pipeline.audioOut = if (slot === audio) { pcm -> ingestAudioSource.setBuffer(pcm) } else null
        }
        router.route(then)
    }

    /** After something that may have stopped the GL pipeline: lets go of everything that drew into its Surfaces. */
    private fun releaseIfGlStopped() {
        if (stream?.getGlInterface()?.isRunning != false) return
        phone.release()
        picture.glStopped()
        routeVideo()
    }

    fun attachView(view: SurfaceView) {
        previewView = view
        if (stream == null) {
            stream = GenericStream(context, live, phone.source, mic.source).apply {
                getGlInterface().autoHandleOrientation = true
                // Keep drawing when the background has no new frames, so layers (other cameras) stay live.
                getGlInterface().setForceRender(true, 30)
                // Show the whole frame (black bars on wider screens), so layers are placed where the stream has them.
                getGlInterface().setAspectRatioMode(com.pedro.encoder.utils.gl.AspectRatioMode.Adjust)
            }
            phone.findLenses()
            settings = settings.withSceneInput()
            (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, main)
            syncCameras()
            applyServer()
            phone.closeUnwanted()
            applyInput()
            picture.apply()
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
            phone.beforePreview(streaming = s.isStreaming)
            // A stopped GL pipeline drops its filters, so draw the scene's layers again.
            if (!s.getGlInterface().isRunning) picture.rebuild()
            s.startPreview(view)
            previewedView = view
            phone.afterPreview()
            syncMicMeter()
        } else {
            statusText = "Camera/encoder setup failed"
        }
    }

    fun selectLens(id: String) {
        if (id == phone.activeLensId) return
        updateSettings(settings.copy(backLensId = id))
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            orientation.landscape() // remember it for when the display is upright
            picture.placeAll()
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
        get() = live.wanted || cameraSlots.any { it.djiWanted || it.connected }

    private val keepAlive = Handler(Looper.getMainLooper())
    private var background = BackgroundState.OFF

    /** Twitch chat on the phone screen, sign-in and the viewer count. */
    val twitch = TwitchSession(context, settings = { settings }, live = { live.wanted })

    private val keepAliveTick = object : Runnable {
        override fun run() {
            updateBackgroundService()
            sync.tick(mic.running)
            twitch.tickViewers()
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
        live.stop()
        cameraSlots.filter { it.djiWanted }.forEach { stopDjiCamera(it.id) }
        background = BackgroundState.STOPPED_BY_USER
    }

    fun updateSettings(requested: AppSettings) {
        val newSettings = requested.withSceneInput()
        val old = settings
        val needsRestart = newSettings.resolution != old.resolution ||
            newSettings.fps != old.fps || newSettings.codec != old.codec
        settings = newSettings
        SettingsStore.save(context, newSettings)
        // Blacked out with a scene, and another scene is going on air: cover it before anything switches.
        val covered = blackout.sceneGoingOnAir(newSettings.activeScene?.id, newSettings.blackoutSceneId)
        if (covered != blackout) {
            blackout = covered
            picture.applyCover()
        }
        // A replaced blackout file is no longer needed.
        old.blackoutMediaPath?.takeIf { it != newSettings.blackoutMediaPath }?.let { runCatching { java.io.File(it).delete() } }
        val blackoutChanged = newSettings.blackoutMode != old.blackoutMode ||
            newSettings.blackoutMediaPath != old.blackoutMediaPath || newSettings.blackoutFill != old.blackoutFill
        twitch.settingsChanged(old)
        val s = stream ?: return
        syncCameras()
        applyServer()
        phone.closeUnwanted()
        applyInput()
        phone.applyLens(isSource = s.videoSource === phone.source)
        routeVideo()
        picture.apply()
        phone.feedLayers()
        if (blackoutChanged && videoBlackedOut) picture.applyCover()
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
                phone.torchWentOut()
            } else if (s.videoSource !== phone.source) {
                phone.lockLens()
                s.changeVideoSource(phone.source)
            }
            val audio = if (audioSlot() != null) ingestAudioSource else mic.source
            if (s.audioSource !== audio) {
                if (audio === mic.source || !s.isStreaming) mic.stopMeter() // see PhoneMic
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
        if (!s.isStreaming) mic.stopMeter() // prepareAudio re-creates the audio source
        return try {
            s.setVideoCodec(if (st.codec == Codec.H265) VideoCodec.H265 else VideoCodec.H264)
            val rotation = orientation.landscape()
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
        if (live.wanted) live.stop() else goLive()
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
        live.start(url)
    }

    /** With the screen off, connecting again also starts the GL pipeline again, so the scene has to come back. */
    private fun startStream(url: String) {
        val s = stream ?: return
        val gl = s.getGlInterface()
        val starts = !gl.isRunning
        if (starts) picture.rebuild()
        s.startStream(url)
        val display = CameraHelper.getCameraOrientation(context)
        if (starts && !usingIngest && (display == 90 || display == 270)) {
            // Starting took over the upright home or lock screen; keep the picture the way the app shows it.
            gl.setIsPortrait(false)
            gl.setCameraOrientation(if (orientation.landscape() == 0) 270 else 90)
        }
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
        picture.applyCover()
    }

    fun toggleMute() {
        muted = !muted
        mic.setMuted(muted)
        cameraSlots.forEach { it.pipeline.muted = muted }
        picture.applyCover()
    }

    fun release() {
        live.stop()
        stopPreview()
        phone.release()
        picture.release()
        (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        rtmpServer?.stop()
        rtmpServer = null
        serverPort = null
        stream?.release()
        stream = null
        cameraSlots.forEach { it.release() }
        cameraSlots = emptyList()
    }
}
