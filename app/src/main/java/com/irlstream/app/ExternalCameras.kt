package com.irlstream.app

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.irlstream.app.dji.CameraNetwork
import com.irlstream.app.ingest.LocalAddresses
import com.irlstream.app.ingest.RtmpServer

private const val TAG = "stream"

/**
 * The external cameras of the settings at run time: one [CameraSlot] each, and the RTMP server they publish to,
 * which hands each stream key to its slot's pipeline. Main thread.
 */
class ExternalCameras(
    private val context: Context,
    private val settings: () -> AppSettings,
    private val muted: () -> Boolean,
    private val onMessage: (String) -> Unit,
) {
    /** One per camera in settings, same order. */
    var slots by mutableStateOf<List<CameraSlot>>(emptyList())
        private set
    /** Why the server isn't running although it should; empty when fine. */
    var serverError by mutableStateOf("")
        private set
    private var server: RtmpServer? = null
    private var serverPort: Int? = null
    private val network = CameraNetwork(context, onMessage)

    fun slot(id: String): CameraSlot? = slots.firstOrNull { it.id == id }

    /** The slot of the camera chosen in settings. */
    val active: CameraSlot? get() = settings().activeCamera?.let { slot(it.id) }

    /** Brings slots and server in line with the settings. */
    fun apply() {
        syncSlots()
        applyServer()
        if (!settings().djiOwnNetwork) network.stop()
    }

    private fun syncSlots() {
        val s = settings()
        val old = slots.associateBy { it.id }
        val next = s.cameras.map { cam ->
            old[cam.id]?.also { it.camera = cam } ?: CameraSlot(
                context = context,
                camera = cam,
                latencyMs = s.ingestLatencyMs,
                settings = settings,
                target = { djiTarget(it) },
                onIdle = { if (slots.none { slot -> slot.djiWanted }) network.stop() },
                onMessage = onMessage,
            ).also { it.pipeline.muted = muted() }
        }
        val kept = next.map { it.id }.toSet()
        old.values.filter { it.id !in kept }.forEach { it.release() }
        next.forEach { it.pipeline.latencyMs = s.ingestLatencyMs }
        slots = next
        server?.sinks = sinks()
    }

    private fun sinks() = slots.associate { it.camera.streamKey.trim() to it.pipeline }

    /** Runs the RTMP server while it is enabled; restarts it when the port changes. */
    private fun applyServer() {
        val s = settings()
        val wanted = if (s.rtmpServerEnabled) s.rtmpServerPort else null
        if (wanted == serverPort) return
        stopServer()
        serverError = ""
        if (wanted == null) return
        try {
            server = RtmpServer(wanted, sinks()).also { it.start() }
            serverPort = wanted
        } catch (e: Exception) {
            Log.w(TAG, "Cannot start RTMP server", e)
            serverError = "RTMP server cannot use port $wanted"
        }
    }

    private fun stopServer() {
        server?.stop()
        server = null
        serverPort = null
    }

    private fun djiTarget(cam: ExternalCamera): CameraTarget? {
        val s = settings()
        // A custom URL points past this phone, which the app's own network cannot reach.
        if (s.djiOwnNetwork && cam.customUrl.isBlank()) {
            val own = network.ensure() ?: return null
            return CameraTarget(own.ssid, own.password, "rtmp://${own.phoneIp}:${s.rtmpServerPort}/live/${cam.streamKey}")
        }
        return djiRtmpUrl(cam, s)?.let { CameraTarget(s.djiWifiSsid, s.djiWifiPassword, it) }
    }

    /** The RTMP URL a DJI camera should publish to: its custom URL, else this phone's server (hotspot address first). */
    fun djiRtmpUrl(cam: ExternalCamera, s: AppSettings = settings()): String? {
        if (cam.customUrl.isNotBlank()) return cam.customUrl.trim()
        val addresses = LocalAddresses.ipv4()
        val chosen = addresses.firstOrNull { it.first == s.djiInterface }
            ?: addresses.firstOrNull { it.first != "wlan0" }
            ?: addresses.firstOrNull()
            ?: return null
        return "rtmp://${chosen.second}:${s.rtmpServerPort}/live/${cam.streamKey}"
    }

    /** URLs to type into a (non-DJI) camera, one per local network (Wi-Fi, hotspot). */
    fun ingestUrls(cam: ExternalCamera, s: AppSettings = settings()): List<String> = LocalAddresses.ipv4().map { (_, ip) ->
        "rtmp://$ip:${s.rtmpServerPort}/live/${cam.streamKey}"
    }

    fun release() {
        stopServer()
        network.stop()
        slots.forEach { it.release() }
        slots = emptyList()
    }
}
