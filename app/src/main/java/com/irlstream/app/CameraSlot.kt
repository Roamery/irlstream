package com.irlstream.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.irlstream.app.dji.DjiDevice
import com.irlstream.app.dji.DjiStartConfig
import com.irlstream.app.dji.DjiState
import com.irlstream.app.ingest.IngestPipeline

private const val TAG = "stream"

/**
 * One external camera at run time: its RTMP ingest pipeline (always decoding, so switching to it is instant)
 * and, for a DJI camera, its Bluetooth control with automatic reconnect.
 */
class CameraSlot(
    private val context: Context,
    camera: ExternalCamera,
    latencyMs: Int,
    private val settings: () -> AppSettings,
    /** The RTMP URL this camera should publish to, or null while the phone has no usable network. */
    private val rtmpUrl: (ExternalCamera) -> String?,
    private val onMessage: (String) -> Unit,
) {
    /** Own handler, so the stream controller clearing its handler never stops this camera's watchdog. */
    private val main = Handler(Looper.getMainLooper())

    var camera by mutableStateOf(camera)
    val id: String get() = camera.id

    // --- RTMP ingest ---
    var connected by mutableStateOf(false)
        private set
    var info by mutableStateOf("")
        private set
    val pipeline = IngestPipeline(latencyMs, camera.name) { c, i ->
        main.post {
            connected = c
            info = i
        }
    }

    // --- DJI over Bluetooth, with automatic reconnect ---
    var djiState by mutableStateOf(DjiState.IDLE)
        private set
    var djiBattery by mutableStateOf<Int?>(null)
        private set
    /** True from tapping Start until tapping Stop (or the camera is judged to be switched off). */
    var djiWanted by mutableStateOf(false)
        private set
    /** Non-empty while the app is bringing the camera back after it was lost. */
    var reconnectText by mutableStateOf("")
        private set
    private var lastBattery: Int? = null
    private var attempts = 0
    private var attemptStartedAt = 0L
    private var nextAttemptAt = 0L
    private var lastVideoAt = 0L
    private var everStreamed = false
    private var device: DjiDevice? = null

    private fun dji(): DjiDevice = device ?: DjiDevice(
        context,
        onUpdate = { state, battery ->
            djiState = state
            djiBattery = battery
            if (battery != null) lastBattery = battery
        },
        onLinkLost = { status -> onLinkLost(status) },
        onPoweredOff = { onPoweredOff() },
    ).also { device = it }

    private val name: String get() = camera.name

    fun startDji() {
        if (!camera.isDji) return
        djiWanted = true
        attempts = 0
        everStreamed = false
        reconnectText = ""
        lastVideoAt = System.currentTimeMillis()
        attempt()
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, 1000)
    }

    fun stopDji() {
        djiWanted = false
        reconnectText = ""
        main.removeCallbacks(watchdog)
        device?.stop()
    }

    fun release() {
        djiWanted = false
        main.removeCallbacksAndMessages(null)
        device?.let { if (djiState.busy) it.stop() else it.disconnect() }
        pipeline.release()
    }

    /** Bluetooth dropped cleanly (GATT status 19) with battery left: the camera was switched off. */
    private fun onLinkLost(status: Int) {
        val battery = lastBattery
        Log.i(TAG, "$name: DJI link lost, status $status, battery $battery %")
        if (!djiWanted) return
        if (status == 19 && (battery == null || battery > 10)) switchedOff()
    }

    /** The camera ended its stream and went silent (power button). Keep going if the battery was nearly empty. */
    private fun onPoweredOff() {
        val battery = lastBattery
        Log.i(TAG, "$name: DJI camera switched off, battery $battery %")
        if (!djiWanted) return
        if (battery != null && battery <= 10) return // could be a low-battery shutdown: keep reconnecting
        device?.disconnect()
        switchedOff()
    }

    private fun switchedOff() {
        djiWanted = false
        reconnectText = ""
        main.removeCallbacks(watchdog)
        onMessage("$name was switched off")
    }

    private fun attempt() {
        val s = settings()
        val address = camera.djiAddress ?: return
        val url = rtmpUrl(camera)
        val now = System.currentTimeMillis()
        attempts++
        attemptStartedAt = now
        // Back off 3 s, 5 s, 10 s, then every 20 s while the camera stays away.
        nextAttemptAt = now + when (attempts) { 1 -> 3_000L; 2 -> 5_000L; 3 -> 10_000L; else -> 20_000L }
        if (url == null) {
            reconnectText = "Waiting for Wi-Fi or hotspot…"
            return
        }
        Log.i(TAG, "$name: DJI start attempt $attempts")
        dji().start(
            DjiStartConfig(
                address = address,
                model = camera.djiModel,
                wifiSsid = s.djiWifiSsid,
                wifiPassword = s.djiWifiPassword,
                rtmpUrl = url,
                height = s.djiHeight,
                fps = s.djiFps,
                bitrateKbps = s.djiBitrateKbps,
                stabilization = s.djiStabilization,
            ),
        )
    }

    /**
     * Keeps the DJI camera streaming until the user taps Stop or switches the camera off. Video arriving at the
     * phone's RTMP server is the health signal. Without video for 10 s, or when Bluetooth setup fails, the whole
     * Bluetooth start sequence runs again, with back-off. Gives up after 3 minutes without the camera, or
     * 15 minutes when its battery was at 10 % or less (time for a battery swap).
     */
    private val watchdog = object : Runnable {
        override fun run() {
            if (!djiWanted) return
            main.postDelayed(this, 1000)
            val now = System.currentTimeMillis()
            val state = djiState
            val toPhone = camera.customUrl.isBlank()
            val videoOk = if (toPhone) connected else state == DjiState.STREAMING
            if (videoOk) {
                lastVideoAt = now
                everStreamed = true
                attempts = 0
                reconnectText = ""
                return
            }
            val lostFor = now - lastVideoAt
            val battery = lastBattery
            val giveUpAfter = if (battery != null && battery <= 10) 15 * 60_000L else 3 * 60_000L
            if (lostFor > giveUpAfter) {
                Log.i(TAG, "$name: DJI camera gone for ${lostFor / 1000} s, giving up")
                djiWanted = false
                reconnectText = ""
                device?.stop()
                onMessage("$name stopped responding (turned off?). Tap it to try again.")
                return
            }
            val dev = device
            val handshaking = state.busy && state != DjiState.STREAMING && state != DjiState.STOPPING_STREAM
            val stalled = when {
                handshaking -> now - attemptStartedAt > 70_000 // DjiDevice gives up after 60 s itself
                // Camera ended its stream itself: give it time to go silent (switched off) before reconnecting.
                state == DjiState.STREAMING && dev?.cameraEndedLive == true -> lostFor > 30_000
                state == DjiState.STREAMING -> lostFor > 10_000 // camera says streaming, but no video arrives
                else -> true // idle, timed out, Wi-Fi failed, Bluetooth unavailable
            }
            if (everStreamed) reconnectText = "Reconnecting… (${lostFor / 1000} s)"
            if (stalled && now >= nextAttemptAt) {
                Log.i(TAG, "$name: DJI watchdog: state=$state, no video for ${lostFor / 1000} s -> restart")
                attempt()
            }
        }
    }
}
