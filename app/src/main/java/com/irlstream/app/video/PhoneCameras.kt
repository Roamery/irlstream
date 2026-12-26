package com.irlstream.app.video

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.irlstream.app.AppSettings
import com.irlstream.app.CameraLenses
import com.irlstream.app.LayerKind
import com.irlstream.app.Lens
import com.irlstream.app.scene.PhoneCamera
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.video.Camera2ApiManager
import com.pedro.encoder.input.video.CameraHelper

private const val TAG = "stream"

/**
 * The phone's own cameras. [source] is the stream's background (the back camera whenever a scene has a phone
 * camera source); the front camera, and the back one over an external background, are extra cameras drawing
 * into their layers. Two run at once only when the back one isn't locked to a physical lens.
 */
class PhoneCameras(
    private val context: Context,
    private val settings: () -> AppSettings,
    private val usingIngest: () -> Boolean,
    private val layerSurface: (layerId: String) -> Surface?,
    private val onMessage: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    val source by lazy { Camera2Source(context) }

    /** Physical back lenses the user can lock to (empty if the phone has only one). */
    var lenses by mutableStateOf<List<Lens>>(emptyList())
        private set
    var onBackCamera by mutableStateOf(true)
        private set
    var torch by mutableStateOf(false)
        private set
    /** True while the scene wants the front camera but it is off, because 5x (or the phone) rules it out. */
    var frontPaused by mutableStateOf(false)
        private set
    private var front: PhoneCamera? = null
    /** The back camera as a layer, while an external camera is the background. */
    private var back: PhoneCamera? = null
    /** The physical lens the stream's back camera was opened with (null = the phone's own choice, by zoom). */
    private var openedLens: String? = null

    fun findLenses() {
        lenses = CameraLenses.backLenses(context)
    }

    /** The lens the back camera is locked to: the saved choice, else the main lens. */
    val activeLensId: String?
        get() = settings().backLensId?.takeIf { id -> lenses.any { it.id == id } }
            ?: CameraLenses.mainLens(lenses)?.id

    private val activeLens: Lens? get() = lenses.firstOrNull { it.id == activeLensId }

    private fun sceneHas(kind: LayerKind) = settings().activeScene?.layers?.any { it.kind == kind && it.visible } == true

    /** The scene on air has a phone camera source; the stream's own phone camera is then always the back one. */
    val hasPhoneSources: Boolean
        get() = settings().activeScene?.layers?.any { it.kind == LayerKind.FRONT_CAMERA || it.kind == LayerKind.BACK_CAMERA } == true

    /** Whether the zoom buttons have something to act on. */
    val backCameraShown: Boolean get() = if (usingIngest()) sceneHas(LayerKind.BACK_CAMERA) else onBackCamera

    /** The back camera is on screen, either as the background or as a layer. */
    private val backNeeded: Boolean get() = !usingIngest() || sceneHas(LayerKind.BACK_CAMERA)

    /**
     * The front camera runs for this scene. Two cameras only work when the back one is not locked to a lens, and
     * the telephoto is then out of reach, so choosing it switches the front camera off until another zoom.
     */
    val frontOn: Boolean
        get() = sceneHas(LayerKind.FRONT_CAMERA) && (!backNeeded || (canRunBoth && (activeLens?.zoom ?: 1f) < 2f))

    private val cameraManager by lazy { context.getSystemService(Context.CAMERA_SERVICE) as CameraManager }

    private fun cameraId(facing: Int): String? = cameraManager.cameraIdList.firstOrNull {
        cameraManager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing
    }

    private val canRunBoth: Boolean by lazy {
        val back = cameraId(CameraCharacteristics.LENS_FACING_BACK)
        val front = cameraId(CameraCharacteristics.LENS_FACING_FRONT)
        Build.VERSION.SDK_INT >= 30 && back != null && front != null &&
            runCatching { cameraManager.concurrentCameraIds.any { back in it && front in it } }.getOrDefault(false)
    }

    /** The zoom ratio standing in for the chosen lens while both cameras run. */
    private fun sharedZoom(): Float {
        val zoom = activeLens?.zoom ?: 1f
        if (zoom >= 0.99f) return 1f
        val id = cameraId(CameraCharacteristics.LENS_FACING_BACK) ?: return 1f
        val range = if (Build.VERSION.SDK_INT >= 30) {
            cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        } else {
            null
        }
        return range?.lower ?: 1f
    }

    /** RootEncoder keeps its Camera2 manager private; we need it to set the lens before the camera opens. */
    private fun apiManager(): Camera2ApiManager? = runCatching {
        Camera2Source::class.java.getDeclaredField("camera").apply { isAccessible = true }
            .get(source) as Camera2ApiManager
    }.onFailure { Log.w(TAG, "No access to camera manager", it) }.getOrNull()

    /** The lens the stream's own back camera must be opened with: locked, or free while the front one runs. */
    private fun wantedLens(): String? = if (onBackCamera && !(frontOn && backNeeded)) activeLensId else null

    /** Call before [source] opens: fixes the lens it opens with, so the phone can't switch lenses on its own. */
    fun lockLens() {
        openedLens = wantedLens()
        apiManager()?.setPhysicalCamera(openedLens)
    }

    fun beforePreview(streaming: Boolean) {
        onBackCamera = source.getCameraFacing() == CameraHelper.Facing.BACK
        if (hasPhoneSources && !onBackCamera && !streaming) {
            source.switchCamera()
            onBackCamera = true
        }
        lockLens()
    }

    fun afterPreview() {
        if (openedLens == null && onBackCamera) applyZoom(sharedZoom())
        feedLayers()
    }

    /** Closes what the scene no longer wants, before the stream's own camera or the other one opens. */
    fun closeUnwanted() {
        if (!frontOn) {
            front?.close()
            front = null
        }
        if (!usingIngest() || !sceneHas(LayerKind.BACK_CAMERA)) {
            back?.close()
            back = null
        }
        val paused = sceneHas(LayerKind.FRONT_CAMERA) && !frontOn
        if (paused && !frontPaused && !canRunBoth) onMessage("This phone cannot run both cameras at once")
        frontPaused = paused
    }

    /** Brings the stream's own phone camera in line with the scene and the chosen zoom. */
    fun applyLens(isSource: Boolean) {
        if (!isSource) return
        try {
            if (!onBackCamera && hasPhoneSources) {
                openedLens = null
                apiManager()?.setPhysicalCamera(null)
                source.switchCamera()
                onBackCamera = true
                torch = false
            }
            if (!onBackCamera) return
            val lens = wantedLens()
            if (lens != openedLens) {
                openedLens = lens
                apiManager()?.setPhysicalCamera(lens)
                if (source.isRunning()) {
                    if (lens != null) {
                        source.openPhysicalCamera(lens)
                    } else {
                        cameraId(CameraCharacteristics.LENS_FACING_BACK)?.let { source.openCameraId(it) }
                    }
                    torch = false
                }
            }
            if (lens == null) applyZoom(sharedZoom())
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open lens", e)
            onMessage("Cannot use that lens")
        }
    }

    /** A camera that is still opening drops the zoom, so it is set a few times over the first seconds. */
    private fun applyZoom(ratio: Float) {
        main.removeCallbacksAndMessages(null)
        for (delay in longArrayOf(0, 150, 400, 800, 1500, 3000)) {
            main.postAtTime(
                { if (openedLens == null && onBackCamera) runCatching { source.setZoom(ratio) } },
                SystemClock.uptimeMillis() + delay,
            )
        }
    }

    /** Points the phone camera layers' own cameras at their layer Surfaces. */
    fun feedLayers() {
        val layers = settings().activeScene?.layers.orEmpty()
        fun surfaceOf(kind: LayerKind) = layers.firstOrNull { it.kind == kind && it.visible }?.let { layerSurface(it.id) }
        val fps = settings().fps

        val frontSurface = surfaceOf(LayerKind.FRONT_CAMERA)
        if (frontOn && frontSurface != null) {
            val id = cameraId(CameraCharacteristics.LENS_FACING_FRONT) ?: return
            val camera = front ?: PhoneCamera(context, id) { onMessage("Cannot open the front camera") }.also { front = it }
            camera.show(frontSurface, null, 1f, fps)
        } else {
            front?.show(null, null, 1f, fps)
        }

        val backSurface = surfaceOf(LayerKind.BACK_CAMERA)
        if (usingIngest() && backSurface != null) {
            val id = cameraId(CameraCharacteristics.LENS_FACING_BACK) ?: return
            val camera = back ?: PhoneCamera(context, id) { onMessage("Cannot open the back camera") }.also { back = it }
            val shared = frontOn
            camera.show(backSurface, if (shared) null else activeLensId, if (shared) sharedZoom() else 1f, fps)
        } else {
            back?.show(null, null, 1f, fps)
        }
    }

    /** Closes the extra cameras. */
    fun release() {
        front?.close()
        front = null
        back?.close()
        back = null
    }

    fun switchCamera() {
        if (usingIngest() || hasPhoneSources) return
        try {
            val toBack = source.getCameraFacing() != CameraHelper.Facing.BACK
            openedLens = if (toBack) activeLensId else null
            apiManager()?.setPhysicalCamera(openedLens)
            source.switchCamera()
            onBackCamera = source.getCameraFacing() == CameraHelper.Facing.BACK
            torch = false
        } catch (e: Exception) {
            onMessage("Cannot switch camera")
        }
    }

    fun toggleTorch() {
        if (usingIngest()) return
        try {
            if (source.isLanternEnabled()) source.disableLantern() else source.enableLantern()
            torch = source.isLanternEnabled()
        } catch (e: Exception) {
            onMessage("No torch on this camera")
        }
    }

    /** The stream's source changed away from the phone camera. */
    fun torchWentOut() {
        torch = false
    }
}
