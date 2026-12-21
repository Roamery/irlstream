package com.irlstream.app.scene

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Range
import android.view.Surface

private const val TAG = "scene"

/**
 * A phone camera feeding a scene layer: the front camera, or the back camera while an external camera is the
 * background. The device stays open while the scene's filters are rebuilt; only its session moves to the new
 * Surface. Main thread only.
 *
 * [lensId] locks a physical lens; [zoom] sets a zoom ratio instead (the only choice while two cameras run).
 */
class PhoneCamera(
    context: Context,
    private val cameraId: String,
    private val onError: () -> Unit,
) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val main = Handler(Looper.getMainLooper())
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var request: CaptureRequest.Builder? = null
    private var surface: Surface? = null
    private var lensId: String? = null
    private var zoom = 1f
    private var fps = 30
    private var opening = false
    private var closed = false
    private var failures = 0

    /** Shows the camera on [target] (null = nowhere, the camera stays open). */
    fun show(target: Surface?, lensId: String?, zoom: Float, fps: Int) {
        val rebuild = target !== surface || lensId != this.lensId || fps != this.fps
        val zoomChanged = zoom != this.zoom
        surface = target
        this.lensId = lensId
        this.zoom = zoom
        this.fps = fps
        if (rebuild) {
            failures = 0
            startSession()
        } else if (zoomChanged) {
            repeat()
        }
    }

    fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        stopSession()
        runCatching { device?.close() }
        device = null
    }

    @SuppressLint("MissingPermission")
    private fun open() {
        if (opening || closed || device != null) return
        opening = true
        try {
            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        opening = false
                        if (closed) {
                            camera.close()
                        } else {
                            device = camera
                            startSession()
                        }
                    }

                    override fun onDisconnected(camera: CameraDevice) = lost(camera, "disconnected")

                    override fun onError(camera: CameraDevice, error: Int) = lost(camera, "error $error")
                },
                main,
            )
        } catch (e: Exception) {
            opening = false
            retry("cannot open: $e")
        }
    }

    private fun lost(camera: CameraDevice, why: String) {
        opening = false
        camera.close()
        if (closed) return
        device = null
        session = null
        retry(why)
    }

    /** The other camera may still be switching its lens, so a few tries, a little apart. */
    private fun retry(why: String) {
        Log.w(TAG, "Camera $cameraId $why")
        if (closed) return
        if (++failures > 5) {
            onError()
            return
        }
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ startSession() }, 700)
    }

    private fun stopSession() {
        runCatching { session?.stopRepeating() }
        runCatching { session?.close() }
        session = null
    }

    @Suppress("DEPRECATION")
    private fun startSession() {
        if (closed) return
        stopSession()
        val target = surface?.takeIf { it.isValid } ?: return
        val camera = device ?: return open()
        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            builder.addTarget(target)
            val ranges = manager.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
            val range = ranges.filter { it.upper == fps }.maxByOrNull { it.lower }
                ?: ranges.firstOrNull { it.contains(Range(fps, fps)) }
            if (range != null) builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
            request = builder
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (closed || target !== surface) return
                    session = configured
                    repeat()
                }

                override fun onConfigureFailed(failed: CameraCaptureSession) = retry("session refused")
            }
            if (Build.VERSION.SDK_INT >= 28) {
                val output = OutputConfiguration(target)
                lensId?.let { output.setPhysicalCameraId(it) }
                // Viewers see the front camera as others see you; the mirror switch is applied when drawing.
                if (Build.VERSION.SDK_INT >= 33) output.mirrorMode = OutputConfiguration.MIRROR_MODE_NONE
                camera.createCaptureSession(
                    SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(output), { main.post(it) }, callback),
                )
            } else {
                camera.createCaptureSession(listOf(target), callback, main)
            }
        } catch (e: Exception) {
            retry("cannot start: $e")
        }
    }

    private fun repeat() {
        val builder = request ?: return
        val current = session ?: return
        try {
            if (Build.VERSION.SDK_INT >= 30) builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
            current.setRepeatingRequest(builder.build(), null, main)
        } catch (e: Exception) {
            Log.w(TAG, "Camera $cameraId request failed", e)
        }
    }
}
