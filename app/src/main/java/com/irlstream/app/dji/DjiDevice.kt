package com.irlstream.app.dji

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.UUID

private const val TAG = "dji"

// Port of Moblin's DjiDevice (MIT, see THIRD_PARTY_NOTICES.txt): Bluetooth LE control of DJI action
// cameras to join a Wi-Fi network and start RTMP streaming to a URL.

private const val PAIR_ID = 0x8092
private const val STOP_ID = 0xEAC8
private const val PREPARE_ID = 0x8C12
private const val WIFI_ID = 0x8C19
private const val START_ID = 0x8C2C
private const val CONFIGURE_ID = 0x8C2D

private const val PAIR_TARGET = 0x0702
private const val STOP_TARGET = 0x0802
private const val PREPARE_TARGET = 0x0802
private const val WIFI_TARGET = 0x0702
private const val CONFIGURE_TARGET = 0x0102
private const val START_TARGET = 0x0802

private const val PAIR_TYPE = 0x450740
private const val STOP_TYPE = 0x8E0240
private const val PREPARE_TYPE = 0xE10240
private const val WIFI_TYPE = 0x470740
private const val CONFIGURE_TYPE = 0x8E0240
private const val START_TYPE = 0x780840
private const val STATUS_TYPE = 0x020D00
/** Live status, about once a second. payload[0] = 2 while live, 3 when not live. */
private const val LIVE_STATUS_TYPE = 0x03EE80
/** How long the camera must stay silent after ending its live stream to count as switched off. */
private const val POWER_OFF_SILENCE_MS = 4000L

private const val PAIR_PIN = "mbln" // the value Moblin uses; the camera remembers it once paired

private val FFF4: UUID = UUID.fromString("0000fff4-0000-1000-8000-00805f9b34fb")
private val FFF5: UUID = UUID.fromString("0000fff5-0000-1000-8000-00805f9b34fb")
private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

enum class DjiState(val label: String, val busy: Boolean) {
    IDLE("Off", false),
    CONNECTING("Connecting over Bluetooth…", true),
    CHECKING_PAIRED("Checking pairing…", true),
    PAIRING("Accept the pairing request on the camera", true),
    CLEANING_UP("Preparing camera…", true),
    PREPARING_STREAM("Preparing camera…", true),
    SETTING_UP_WIFI("Camera is joining Wi-Fi…", true),
    WIFI_FAILED("Camera could not join the Wi-Fi", false),
    CONFIGURING("Configuring camera…", true),
    STARTING_STREAM("Starting camera stream…", true),
    STREAMING("Camera is streaming", true),
    STOPPING_STREAM("Stopping camera…", true),
    TIMED_OUT("Camera did not respond", false),
    UNAVAILABLE("Bluetooth is off or not allowed", false),
}

data class DjiStartConfig(
    val address: String,
    val model: DjiModel,
    val wifiSsid: String,
    val wifiPassword: String,
    val rtmpUrl: String,
    val height: Int,
    val fps: Int,
    val bitrateKbps: Int,
    val stabilization: DjiStabilization,
)

@SuppressLint("MissingPermission")
class DjiDevice(
    private val context: Context,
    private val onUpdate: (state: DjiState, batteryPercent: Int?) -> Unit,
    /** Bluetooth link to a streaming camera dropped; [status] is the GATT status (19 = camera ended it cleanly). */
    private val onLinkLost: (status: Int) -> Unit = {},
    /** The camera ended its live stream and then went silent: it was switched off with its power button. */
    private val onPoweredOff: () -> Unit = {},
) {
    private var liveStatus = -1
    private var liveEnded = false
    /** The camera said its live stream ended; it may be switching off. */
    val cameraEndedLive: Boolean get() = liveEnded
    private val poweredOffCheck = Runnable {
        Log.i(TAG, "Camera ended the live stream and went silent: switched off")
        onPoweredOff()
    }
    private val main = Handler(Looper.getMainLooper())
    private var config: DjiStartConfig? = null
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var state = DjiState.IDLE
    private var battery: Int? = null
    private val pendingOps = ArrayDeque<() -> Boolean>()
    private var opBusy = false
    /** Android may report the MTU twice per connection; a second service discovery would wipe the first one's result. */
    private var discovering = false
    private val startTimeout = Runnable { fail(DjiState.TIMED_OUT) }
    private val stopTimeout = Runnable { reset(DjiState.IDLE) }

    val currentState: DjiState get() = state

    fun start(cfg: DjiStartConfig) {
        reset(DjiState.IDLE)
        config = cfg
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            setState(DjiState.UNAVAILABLE)
            return
        }
        val device = try { adapter.getRemoteDevice(cfg.address) } catch (e: Exception) { null }
        if (device == null) {
            setState(DjiState.UNAVAILABLE)
            return
        }
        Log.i(TAG, "Start live stream on ${cfg.model} ${cfg.address} -> ${cfg.rtmpUrl}")
        main.postDelayed(startTimeout, 60_000)
        setState(DjiState.CONNECTING)
        gatt = try {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            fail(DjiState.UNAVAILABLE)
            null
        }
    }

    fun stop() {
        if (state == DjiState.IDLE || !state.busy) {
            reset(DjiState.IDLE)
            return
        }
        main.removeCallbacks(startTimeout)
        main.postDelayed(stopTimeout, 10_000)
        send(STOP_TARGET, STOP_ID, STOP_TYPE, DjiPayloads.stopStreaming)
        setState(DjiState.STOPPING_STREAM)
    }

    /** Drop the Bluetooth link without sending anything (the camera is already off). */
    fun disconnect() = reset(DjiState.IDLE)

    private fun fail(finalState: DjiState) = reset(finalState)

    private fun reset(finalState: DjiState) {
        main.removeCallbacks(poweredOffCheck)
        liveStatus = -1
        liveEnded = false
        main.removeCallbacks(startTimeout)
        main.removeCallbacks(stopTimeout)
        pendingOps.clear()
        opBusy = false
        discovering = false
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
        writeChar = null
        battery = null
        setState(finalState)
    }

    private fun setState(s: DjiState) {
        if (s == state) return
        Log.w(TAG, "State $state -> $s")
        state = s
        onUpdate(s, battery)
    }

    private fun discover(g: BluetoothGatt) {
        if (discovering) return
        discovering = true
        g.discoverServices()
    }

    // --- GATT operations run one at a time ---

    private fun enqueue(op: () -> Boolean) {
        pendingOps.addLast(op)
        if (!opBusy) runNextOp()
    }

    private fun runNextOp() {
        while (pendingOps.isNotEmpty()) {
            val op = pendingOps.removeFirst()
            if (op()) {
                opBusy = true
                return
            }
        }
        opBusy = false
    }

    private fun opDone() = main.post { opBusy = false; runNextOp() }

    private fun send(target: Int, id: Int, type: Int, payload: ByteArray) {
        val message = DjiMessage(target, id, type, payload)
        Log.d(TAG, "Send $message")
        val bytes = message.encode()
        enqueue {
            val g = gatt ?: return@enqueue false
            val c = writeChar ?: return@enqueue false
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.value = bytes
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        }
    }

    private fun enableNotifications(c: BluetoothGattCharacteristic) = enqueue {
        val g = gatt ?: return@enqueue false
        g.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(CCCD) ?: return@enqueue false
        val value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, value) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            d.value = value
            @Suppress("DEPRECATION")
            g.writeDescriptor(d)
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (g !== gatt) return@post
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        if (!g.requestMtu(517)) discover(g)
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        Log.w(TAG, "Disconnected (status $status) in state $state")
                        if (state == DjiState.STREAMING) {
                            if (liveEnded) {
                                // Stream ended by the camera, then the link went: switched off.
                                main.removeCallbacks(poweredOffCheck)
                                Log.i(TAG, "Camera ended the live stream and dropped Bluetooth: switched off")
                                onPoweredOff()
                            } else {
                                onLinkLost(status)
                            }
                        }
                        val final = when (state) {
                            DjiState.STREAMING, DjiState.STOPPING_STREAM, DjiState.IDLE -> DjiState.IDLE
                            else -> if (state.busy) DjiState.TIMED_OUT else state
                        }
                        reset(final)
                    }
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            main.post {
                if (g !== gatt) return@post
                Log.i(TAG, "MTU $mtu")
                discover(g)
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                if (g !== gatt) return@post
                for (service in g.services) {
                    for (c in service.characteristics) {
                        if (c.uuid == FFF5) writeChar = c
                        val notifiable = c.properties and
                            (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                        if (notifiable) enableNotifications(c)
                    }
                }
                if (writeChar == null) {
                    Log.w(TAG, "No FFF5 characteristic: not a supported DJI camera")
                    fail(DjiState.TIMED_OUT)
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (g !== gatt) return@post
                if (d.characteristic.uuid == FFF4 && state == DjiState.CONNECTING) {
                    send(PAIR_TARGET, PAIR_ID, PAIR_TYPE, DjiPayloads.pair(PAIR_PIN))
                    setState(DjiState.CHECKING_PAIRED)
                }
            }
            opDone()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            opDone()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            val copy = value.copyOf()
            main.post { if (g === gatt) onMessage(copy) }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION")
            val copy = c.value?.copyOf() ?: return
            main.post { if (g === gatt) onMessage(copy) }
        }
    }

    // --- protocol state machine (same order as Moblin) ---

    private fun onMessage(data: ByteArray) {
        val m = DjiMessage.decode(data)
        if (m == null) {
            Log.d(TAG, "Discarding ${data.hex()}")
            return
        }
        Log.d(TAG, "Received $m")
        if (m.type == LIVE_STATUS_TYPE && m.payload.isNotEmpty()) {
            val live = m.payload[0].toInt() and 0xff
            // Seen on the Osmo Action 4 when switched off by its button: live status 2 -> 3, a few more messages
            // within a second, then silence and no Bluetooth disconnect for a long time.
            if (state == DjiState.STREAMING && liveStatus == 2 && live == 3) {
                Log.i(TAG, "Camera reports its live stream ended")
                liveEnded = true
            }
            if (live == 2) liveEnded = false
            liveStatus = live
        }
        // Every message re-arms the check, so it fires only once the camera has been silent for a while.
        main.removeCallbacks(poweredOffCheck)
        if (liveEnded && state == DjiState.STREAMING) main.postDelayed(poweredOffCheck, POWER_OFF_SILENCE_MS)
        val cfg = config ?: return
        when (state) {
            DjiState.CHECKING_PAIRED -> if (m.id == PAIR_ID) {
                if (m.payload.contentEquals(byteArrayOf(0, 1))) cleanUp() else setState(DjiState.PAIRING)
            }
            DjiState.PAIRING -> cleanUp()
            DjiState.CLEANING_UP -> if (m.id == STOP_ID) {
                send(PREPARE_TARGET, PREPARE_ID, PREPARE_TYPE, DjiPayloads.preparingToLivestream)
                setState(DjiState.PREPARING_STREAM)
            }
            DjiState.PREPARING_STREAM -> if (m.id == PREPARE_ID) {
                send(WIFI_TARGET, WIFI_ID, WIFI_TYPE, DjiPayloads.setupWifi(cfg.wifiSsid, cfg.wifiPassword))
                setState(DjiState.SETTING_UP_WIFI)
            }
            DjiState.SETTING_UP_WIFI -> if (m.id == WIFI_ID) {
                if (!m.payload.contentEquals(byteArrayOf(0, 0))) {
                    Log.w(TAG, "Wi-Fi join failed, camera replied ${m.payload.hex()}")
                    fail(DjiState.WIFI_FAILED)
                    return
                }
                when (cfg.model) {
                    DjiModel.OSMO_ACTION_4, DjiModel.OSMO_ACTION_6 -> configure(cfg, oa5 = false)
                    DjiModel.OSMO_ACTION_5_PRO, DjiModel.OSMO_360 -> configure(cfg, oa5 = true)
                    else -> startStreaming(cfg)
                }
            }
            DjiState.CONFIGURING -> if (m.id == CONFIGURE_ID) startStreaming(cfg)
            DjiState.STARTING_STREAM -> if (m.id == START_ID) {
                main.removeCallbacks(startTimeout)
                setState(DjiState.STREAMING)
            }
            DjiState.STREAMING -> if (m.type == STATUS_TYPE && m.payload.size >= 21) {
                battery = m.payload[20].toInt() and 0xff
                onUpdate(state, battery)
            }
            DjiState.STOPPING_STREAM -> if (m.id == STOP_ID) reset(DjiState.IDLE)
            else -> {}
        }
    }

    private fun cleanUp() {
        send(STOP_TARGET, STOP_ID, STOP_TYPE, DjiPayloads.stopStreaming)
        setState(DjiState.CLEANING_UP)
    }

    private fun configure(cfg: DjiStartConfig, oa5: Boolean) {
        send(CONFIGURE_TARGET, CONFIGURE_ID, CONFIGURE_TYPE, DjiPayloads.configure(cfg.stabilization, oa5))
        setState(DjiState.CONFIGURING)
    }

    private fun startStreaming(cfg: DjiStartConfig) {
        val kbps = cfg.bitrateKbps and 0xffff
        val payload = when (cfg.model) {
            DjiModel.OSMO_POCKET_4, DjiModel.OSMO_POCKET_4_PRO, DjiModel.OSMO_ACTION_6 ->
                DjiPayloads.startStreaming2(cfg.rtmpUrl, cfg.height, cfg.fps, kbps, cfg.model)
            else -> DjiPayloads.startStreaming(cfg.rtmpUrl, cfg.height, cfg.fps, kbps)
        }
        send(START_TARGET, START_ID, START_TYPE, payload)
        if (cfg.model.needsConfirmStart) {
            send(STOP_TARGET, STOP_ID, STOP_TYPE, DjiPayloads.confirmStartStreaming)
        }
        setState(DjiState.STARTING_STREAM)
    }
}
