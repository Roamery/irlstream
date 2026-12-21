package com.irlstream.app.sync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.irlstream.app.CameraSlot
import com.irlstream.app.scene.DelayFilter
import java.util.concurrent.Executors
import kotlin.math.abs

private const val TAG = "sync"

/**
 * Lines the phone's own camera and mic up with external cameras, which arrive later over Wi-Fi (camera encoding,
 * network and the camera buffer). Each camera has a lag (how much later than the phone it shows the same moment),
 * set by hand or measured from sound: the phone mic and the camera hear the same room, so the shift at which their
 * loudness over time matches best is the lag. The phone picture and mic are then delayed by the largest lag of the
 * connected cameras, and quicker cameras wait the difference, so every source is on one timeline.
 *
 * Lags are kept in their own preferences file (not in AppSettings), so measuring while live never fights an open
 * settings screen.
 */
class CameraSync(context: Context, private val slots: () -> List<CameraSlot>) {
    private val prefs = context.getSharedPreferences("camera_sync", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "camera-sync") }

    /** Delay the phone camera and mic to match the cameras. */
    var enabled by mutableStateOf(prefs.getBoolean("enabled", true))
        private set
    /** Re-measure every few seconds and follow when the lag changes. */
    var keepInSync by mutableStateOf(prefs.getBoolean("keep", true))
        private set
    /**
     * Each camera's lag behind the phone without the camera buffer (encoding + Wi-Fi), in ms. The buffer is added
     * from the current setting, so changing the buffer changes the lag at once instead of after a re-measure.
     */
    private val own = mutableStateMapOf<String, Int>().apply {
        prefs.all.forEach { (k, v) -> if (k.startsWith("own_") && v is Int) put(k.removePrefix("own_"), v) }
    }

    private fun bufferOf(id: String): Int = slots().firstOrNull { it.id == id }?.pipeline?.latencyMs ?: 0

    /** How much later than the phone this camera shows the same moment (its own lag plus the camera buffer). */
    fun lagOf(id: String): Int? = own[id]?.let { it + bufferOf(id) }
    /** Last result per camera, for the screen. */
    val status = mutableStateMapOf<String, String>()
    /** Camera being measured by a tap on Auto sync, if any. */
    var measuring by mutableStateOf<String?>(null)
        private set
    /** How much the phone camera and mic are delayed right now. */
    var phoneDelayMs by mutableStateOf(0)
        private set

    val micTrack = SoundTrack()
    val micDelay = AudioDelayLine()
    /** The GL filter delaying the phone picture while the phone camera is the background. */
    var videoDelay: DelayFilter? = null
        set(value) {
            field = value
            value?.delayMs = phoneDelayMs
            value?.setMonitor(monitorSurface)
        }

    /** The small live-picture view on the main screen (phone screen only, never in the stream). */
    var monitorSurface: android.view.Surface? = null
        set(value) {
            field = value
            videoDelay?.setMonitor(value)
        }

    /** A background measurement that disagreed with the stored lag, waiting for a second one to confirm it. */
    private val pending = HashMap<String, Int>()
    private var lastBackground = 0L

    fun changeEnabled(on: Boolean) {
        enabled = on
        prefs.edit().putBoolean("enabled", on).apply()
        apply()
    }

    fun changeKeepInSync(on: Boolean) {
        keepInSync = on
        prefs.edit().putBoolean("keep", on).apply()
    }

    /** Sets the lag as shown (buffer included). */
    fun setLag(id: String, ms: Int) = setOwn(id, ms - bufferOf(id))

    private fun setOwn(id: String, ms: Int) {
        own[id] = ms
        prefs.edit().putInt("own_$id", ms).apply()
        pending.remove(id)
        apply()
    }

    fun clearLag(id: String) {
        own.remove(id)
        prefs.edit().remove("own_$id").apply()
        status.remove(id)
        apply()
    }

    /** Works out the delays from the connected cameras' lags. Cheap; called every second and on every change. */
    fun apply() {
        val all = slots()
        val connected = all.filter { it.connected }
        val d = if (enabled) connected.mapNotNull { lagOf(it.id) }.maxOrNull()?.coerceIn(0, 3000) ?: 0 else 0
        if (d != phoneDelayMs) Log.i(TAG, "Phone delay $phoneDelayMs -> $d ms")
        phoneDelayMs = d
        micDelay.delayMs = d
        videoDelay?.delayMs = d
        for (slot in all) {
            val lag = lagOf(slot.id)
            slot.pipeline.extraDelayMs = if (enabled && lag != null && slot.connected) (d - lag).coerceIn(0, 3000) else 0
        }
    }

    /** The Auto sync button: measures for up to ~12 s until the sound gives a clear answer, then uses it. */
    fun autoSync(slot: CameraSlot) {
        if (measuring != null) return
        if (!slot.connected) {
            status[slot.id] = "Camera not connected"
            return
        }
        measuring = slot.id
        status[slot.id] = "Listening… talk or clap near both"
        attempt(slot, 0)
    }

    private fun attempt(slot: CameraSlot, n: Int) {
        measure(slot) { m ->
            if (m != null && m.confident) {
                setOwn(slot.id, m.lagMs - slot.pipeline.appliedBufferMs)
                status[slot.id] = "Synced: ${lagOf(slot.id)} ms (match %.0f%%)".format(m.score * 100)
                measuring = null
            } else if (n < 5 && slot.connected) {
                status[slot.id] = "Listening… ${m?.reason ?: "no sound yet"}"
                main.postDelayed({ attempt(slot, n + 1) }, 2000)
            } else {
                status[slot.id] = "Could not sync: ${m?.reason ?: "no sound"}. Clap once near both, or set it by hand."
                measuring = null
            }
        }
    }

    /** Every second from the controller: re-measures each connected camera every 15 s while [keepInSync] is on. */
    fun tick(micRunning: Boolean) {
        apply()
        if (!enabled || !keepInSync || !micRunning || measuring != null) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastBackground < 15_000) return
        lastBackground = now
        for (slot in slots().filter { it.connected }) {
            measure(slot) { m ->
                if (m == null || !m.confident || measuring != null) return@measure
                val lag = m.lagMs - slot.pipeline.appliedBufferMs
                val stored = own[slot.id]
                when {
                    stored == null -> {
                        setOwn(slot.id, lag)
                        status[slot.id] = "Synced automatically: ${lagOf(slot.id)} ms"
                    }
                    abs(lag - stored) <= 25 -> pending.remove(slot.id)
                    pending[slot.id]?.let { abs(it - lag) <= 30 } == true -> {
                        val avg = (pending[slot.id]!! + lag) / 2
                        Log.i(TAG, "${slot.camera.name}: lag changed $stored -> $avg ms")
                        setOwn(slot.id, avg)
                        status[slot.id] = "Re-synced automatically: ${lagOf(slot.id)} ms"
                    }
                    else -> pending[slot.id] = lag
                }
            }
        }
    }

    private fun measure(slot: CameraSlot, done: (SyncMeasurement?) -> Unit) {
        worker.execute {
            val m = try {
                val mic = micTrack.snapshot()
                val cam = slot.pipeline.sound.snapshot()
                when {
                    mic == null -> SyncMeasurement(0, 0f, false, "no phone mic sound")
                    cam == null -> SyncMeasurement(0, 0f, false, "no camera sound")
                    else -> SoundAligner.measure(mic, cam)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Measuring failed", e)
                null
            }
            if (m != null) {
                Log.i(TAG, "${slot.camera.name}: lag ${m.lagMs} ms, score %.2f, buffer now ${slot.pipeline.appliedBufferMs} ms%s".format(
                    m.score, if (m.confident) "" else " (unsure: ${m.reason})",
                ))
            }
            main.post { done(m) }
        }
    }

    fun release() = worker.shutdown()
}
