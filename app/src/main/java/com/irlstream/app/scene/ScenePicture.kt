package com.irlstream.app.scene

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.irlstream.app.AppSettings
import com.irlstream.app.LayerKind
import com.irlstream.app.SceneLayer
import com.irlstream.app.StatItem
import com.irlstream.app.state.Blackout
import com.irlstream.app.sync.CameraSync
import com.irlstream.app.video.Orientation
import com.irlstream.app.video.PhoneCameras
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.input.gl.render.filters.`object`.BaseObjectFilterRender
import com.pedro.encoder.input.gl.render.filters.`object`.ImageObjectFilterRender
import com.pedro.encoder.input.gl.render.filters.`object`.TextObjectFilterRender
import com.pedro.library.view.GlStreamInterface

private const val TAG = "stream"
private const val TEXT_SIZE = 64f

/** What a stats layer can show. */
data class LiveStats(
    val offline: Boolean,
    val liveSinceMs: Long,
    val sendKbps: Long,
    val rttMs: Int,
    val viewers: Int?,
    val cameraInfo: String,
)

/**
 * The picture that goes on air, as filters in the GL pipeline: the scene's layers over the background, and the
 * blackout and mute cover on top. Two rules hold here: a pipeline that (re)starts is empty, so [rebuild] has to
 * run right before every start, cover first; and after a stop, [glStopped] drops everything that drew into it.
 * Main thread.
 */
class ScenePicture(
    private val context: Context,
    /** The stream's GL pipeline, once there is a stream. */
    private val gl: () -> GlStreamInterface?,
    private val settings: () -> AppSettings,
    private val usingIngest: () -> Boolean,
    private val blackout: () -> Blackout,
    private val muted: () -> Boolean,
    private val stats: () -> LiveStats,
    private val phone: PhoneCameras,
    private val orientation: Orientation,
    private val sync: CameraSync,
    /** Moves the cameras to where they belong now, then runs the block. */
    private val route: (() -> Unit) -> Unit,
    /** A layer got its Surface: cameras can move into it. */
    private val onSurface: () -> Unit,
    private val onMessage: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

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
    /**
     * Draws the scene on air. Adding, removing or changing a layer's content rebuilds the filters (cameras
     * leave their old layer Surfaces first); moving, resizing, cropping or rounding just updates the existing ones.
     */
    fun apply() {
        if (gl() == null) return
        val scene = settings().activeScene
        val layers = scene?.layers?.filter { it.visible }.orEmpty().filter {
            // While the front camera is off, a back camera box over the phone background would just repeat it.
            when (it.kind) {
                LayerKind.FRONT_CAMERA -> phone.frontOn
                LayerKind.BACK_CAMERA -> usingIngest() || !phone.frontPaused
                else -> true
            }
        }
        val structure = listOf<Any?>(scene?.id, usingIngest()) + layers.map {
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
        route {
            if (generation != sceneGeneration) return@route
            releaseBrowsers() // before their Surfaces go away with the filters
            overlayFilters.clear()
            liveTexts.clear()
            val filters = mutableListOf<BaseFilterRender>()
            // Phone camera as background: delay it first (before the layers) to match the external cameras.
            sync.videoDelay = if (!usingIngest()) DelayFilter(settings().fps).also { filters += it } else null
            val tap = if (!usingIngest() && layers.any { it.kind == LayerKind.BACK_CAMERA }) {
                BackgroundTap().also { filters += it }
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
            main.removeCallbacks(liveTextTick)
            if (layers.any { it.kind == LayerKind.CLOCK || it.kind == LayerKind.STATS }) main.post(liveTextTick)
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
    fun rebuild() {
        val gl = gl() ?: return
        val render = SceneRender()
        sceneRender = render
        gl.setFilter(render)
        gl.addFilter(render.preview)
        sceneFilters = emptyList()
        appliedSceneStructure = null
        applyCover()
        apply()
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
                            onSurface()
                        }
                    }
                }
                // The phone's own cameras wait for the external ones. (A back camera box over the phone background
                // repeats that picture, which is delayed already.)
                if (layer.kind == LayerKind.FRONT_CAMERA || (layer.kind == LayerKind.BACK_CAMERA && usingIngest())) {
                    filter.delayMs = { sync.phoneDelayMs }
                    filter.delayFps = settings().fps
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
                                browserSources[layer.id] = BrowserSource(context, url, w, h, surface)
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
        inSampleSize = imageSampleSize(outWidth, outHeight)
        inJustDecodeBounds = false
        BitmapFactory.decodeFile(path, this)
    }

    /** Web pages of browser layers, by layer id; they draw into their layer's Surface. */
    private val browserSources = HashMap<String, BrowserSource>()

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
            val now = stats()
            if (StatItem.BITRATE in items) add("%.1f Mbps".format(now.sendKbps / 1000.0))
            if (StatItem.LIVE_TIME in items) {
                val s = if (now.liveSinceMs > 0) (System.currentTimeMillis() - now.liveSinceMs) / 1000 else 0
                add(if (now.offline) "OFFLINE" else "LIVE %d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60))
            }
            if (StatItem.RTT in items && now.rttMs > 0) add("${now.rttMs} ms")
            if (StatItem.VIEWERS in items) now.viewers?.takeIf { it >= 0 }?.let { add(if (it == 1) "1 viewer" else "$it viewers") }
            if (StatItem.CAMERA_FPS in items) {
                Regex("(\\d+) fps").find(now.cameraInfo)?.let { add("${it.groupValues[1]} fps") }
            }
        }.joinToString("  ·  ").ifEmpty { " " }
        else -> layer.text
    }

    private fun updateLiveText() {
        val layers = settings().activeScene?.layers.orEmpty()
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
            main.postDelayed(this, 500)
        }
    }

    /**
     * Where a layer of the scene on air is drawn, as fractions of the frame; null while it is not drawn. Position
     * and size are percent of the frame; height follows from the content's aspect ratio.
     */
    fun layerRect(layer: SceneLayer): RectF? {
        val filter = overlayFilters[layer.id] ?: return null
        val frameAspect = settings().resolution.width.toFloat() / settings().resolution.height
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
                    layer.kind == LayerKind.FRONT_CAMERA -> orientation.turns() + 2
                    layer.kind == LayerKind.BACK_CAMERA && usingIngest() -> orientation.turns()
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

    /** Last filters of the chain: what viewers see for blackout and mute (see [applyBlackout]). */
    private var statusFilters: List<BaseFilterRender> = emptyList()
    private val statusCover = StatusCover(onMessage)

    /**
     * Puts the blackout and mute cover on air (see [StatusCover]; a blackout scene is switched by the
     * controller). The preview shows the same as the stream. The old cover stays until the new one takes its
     * place, so nothing shows in between.
     */
    fun applyCover() {
        if (gl() == null) return
        statusFilters = statusCover.filters(settings(), blackout(), muted())
        showFilters()
    }

    /** A camera layer's input Surface, once the GL side has created it. */
    fun surface(layerId: String): Surface? = overlaySurfaces[layerId]

    /** Sizes and places every layer again (the phone was turned, or a layer moved). */
    fun placeAll() {
        for (layer in settings().activeScene?.layers.orEmpty()) overlayFilters[layer.id]?.let { place(it, layer) }
    }

    /** The GL pipeline stopped: its Surfaces are gone, and ones still on their way no longer count. */
    fun glStopped() {
        releaseBrowsers()
        statusCover.release()
        sceneGeneration++
        overlaySurfaces = emptyMap()
    }

    fun release() {
        main.removeCallbacks(liveTextTick)
        releaseBrowsers()
        statusCover.release()
    }
}
