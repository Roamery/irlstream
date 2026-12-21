package com.irlstream.app.dji

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log

data class DjiFoundDevice(val address: String, val name: String, val model: DjiModel)

/** Finds DJI cameras by their Bluetooth manufacturer data (like Moblin's DjiDeviceScanner). */
@SuppressLint("MissingPermission")
class DjiScanner(private val context: Context, private val onFound: (List<DjiFoundDevice>) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val found = LinkedHashMap<String, DjiFoundDevice>()
    private var scanning = false

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val record = result.scanRecord ?: return
            for (companyId in DjiModel.COMPANY_IDS) {
                val data = record.getManufacturerSpecificData(companyId) ?: continue
                val model = DjiModel.fromManufacturerData(data)
                val address = result.device.address
                val name = record.deviceName ?: runCatching { result.device.name }.getOrNull() ?: model.label
                main.post {
                    if (found[address] != null) return@post
                    Log.i("dji", "Found $name ($model) $address data=${data.hex()}")
                    found[address] = DjiFoundDevice(address, name, model)
                    onFound(found.values.toList())
                }
                return
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w("dji", "Scan failed: $errorCode")
        }
    }

    /** Returns false when Bluetooth is off or scanning is not allowed. */
    fun start(): Boolean {
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
            ?: return false
        found.clear()
        onFound(emptyList())
        return try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            scanning = true
            main.postDelayed({ stop() }, 30_000)
            true
        } catch (e: SecurityException) {
            false
        }
    }

    fun stop() {
        if (!scanning) return
        scanning = false
        runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(callback)
        }
    }
}
