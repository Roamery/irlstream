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
import com.irlstream.app.state.DjiReconnect

private const val TAG = "stream"

/** What a DJI camera is told: the Wi-Fi to join and where to publish. */
data class CameraTarget(val ssid: String, val password: String, val url: String)

/**
 * One external camera at run time: its RTMP ingest pipeline (always decoding, so switching to it is instant)
 * and, for a DJI camera, its Bluetooth control with automatic reconnect.
 */
class CameraSlot(
    private val context: Context,
    camera: ExternalCamera,
    latencyMs: Int,
    private val settings: () -> AppSettings,
    /** The network and RTMP URL for this camera, or null while the phone has no usable network. */
    private val target: (ExternalCamera) -> CameraTarget?,
    /** The camera is no longer wanted. */
    private val onIdle: () -> Unit,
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
    private var reconnect by mutableStateOf<DjiReconnect>(DjiReconnect.Stopped)
    /** True from tapping Start until tapping Stop (or the camera is judged to be switched off or gone). */
    val djiWanted: Boolean get() = reconnect.wanted
    /** Non-empty while the app is bringing the camera back after it was lost. */
    val reconnectText: String get() = reconnect.text
    private var lastBattery: Int? = null
    private var device: DjiDevice? = null

    private fun dji(): DjiDevice = device ?: DjiDevice(
        context,
        onUpdate = { state, battery ->
            djiState = state
            djiBattery = battery
            if (battery != null) lastBattery = battery
        },
        onLinkLost = { status ->
            Log.i(TAG, "$name: DJI link lost, status $status, battery $lastBattery %")
            run(reconnect.linkLost(status, lastBattery))
        },
        onPoweredOff = {
            Log.i(TAG, "$name: DJI camera switched off, battery $lastBattery %")
            run(reconnect.poweredOff(lastBattery))
        },
    ).also { device = it }

    private val name: String get() = camera.name

    fun startDji() {
        if (!camera.isDji) return
        main.removeCallbacks(watchdog)
        run(reconnect.userStart(System.currentTimeMillis()))
        main.postDelayed(watchdog, 1000)
    }

    fun stopDji() = run(reconnect.userStop())

    fun release() {
        reconnect = DjiReconnect.Stopped
        main.removeCallbacksAndMessages(null)
        device?.let { if (djiState.busy) it.stop() else it.disconnect() }
        pipeline.release()
    }

    /** Takes over a new state from [DjiReconnect] and does what it asks for. */
    private fun run(step: DjiReconnect.Step) {
        reconnect = step.state
        if (!step.state.wanted) main.removeCallbacks(watchdog)
        for (action in step.actions) when (action) {
            DjiReconnect.Action.Attempt -> attempt()
            DjiReconnect.Action.StopDevice -> device?.stop()
            DjiReconnect.Action.DisconnectDevice -> device?.disconnect()
            is DjiReconnect.Action.Message -> onMessage(action.text(name))
        }
        if (!step.state.wanted) onIdle()
    }

    private fun attempt() {
        val s = settings()
        val address = camera.djiAddress ?: return
        val to = target(camera)
        if (to == null) {
            reconnect = reconnect.noNetwork()
            return
        }
        Log.i(TAG, "$name: DJI start attempt")
        dji().start(
            DjiStartConfig(
                address = address,
                model = camera.djiModel,
                wifiSsid = to.ssid,
                wifiPassword = to.password,
                rtmpUrl = to.url,
                height = s.djiHeight,
                fps = s.djiFps,
                bitrateKbps = s.djiBitrateKbps,
                stabilization = s.djiStabilization,
            ),
        )
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!reconnect.wanted) return
            main.postDelayed(this, 1000)
            val state = djiState
            val videoOk = if (camera.customUrl.isBlank()) connected else state == DjiState.STREAMING
            run(reconnect.tick(System.currentTimeMillis(), videoOk, state, device?.cameraEndedLive == true, lastBattery))
        }
    }
}
