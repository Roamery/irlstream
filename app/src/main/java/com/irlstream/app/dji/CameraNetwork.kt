package com.irlstream.app.dji

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import java.net.NetworkInterface
import java.security.SecureRandom

private const val TAG = "dji"
private const val NETWORK_NAME = "DIRECT-ir-IRLStream"

/** What a camera needs to join a network and reach this phone on it. */
data class CameraNetworkInfo(val ssid: String, val password: String, val phoneIp: String)

/**
 * A Wi-Fi network the app opens itself for DJI cameras: a Wi-Fi Direct group, which ordinary devices see as a WPA2
 * access point. It works where the phone's hotspot only offers WPA3. Mobile data keeps carrying the stream.
 * Main thread.
 */
class CameraNetwork(private val context: Context, private val onProblem: (String) -> Unit) {
    private var manager: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null
    private var info: CameraNetworkInfo? = null
    private var busy = false
    /** 2.4 GHz first, which every camera can join; Android's choice if the phone cannot open it there. */
    private var anyBand = false
    private var lastProblem = ""

    /** The running network, or null while it is being set up (call again later). */
    @SuppressLint("MissingPermission")
    fun ensure(): CameraNetworkInfo? {
        if (Build.VERSION.SDK_INT < 29) return null
        if (!granted(context)) return problem("Allow the app to find nearby devices to open the camera Wi-Fi")
        if (context.getSystemService(WifiManager::class.java)?.isWifiEnabled != true) {
            info = null
            return problem("Turn Wi-Fi on for the camera network (it does not need to be connected)")
        }
        val m = manager ?: context.getSystemService(WifiP2pManager::class.java)?.also { manager = it } ?: return null
        val c = channel ?: m.initialize(context, Looper.getMainLooper(), null)?.also { channel = it } ?: return null
        // Ask every time: Android can end the group behind our back.
        m.requestGroupInfo(c) { group ->
            val name = group?.`interface`
            val ip = name?.let { NetworkInterface.getByName(it) }?.inetAddresses?.toList()
                ?.firstOrNull { it.address.size == 4 }?.hostAddress
            info = if (group != null && ip != null && group.networkName == NETWORK_NAME) {
                CameraNetworkInfo(group.networkName, group.passphrase, ip)
            } else {
                null
            }
            if (group == null) create(m, c)
        }
        return info
    }

    @SuppressLint("MissingPermission")
    private fun create(m: WifiP2pManager, c: WifiP2pManager.Channel) {
        if (busy || Build.VERSION.SDK_INT < 29) return
        busy = true
        val config = WifiP2pConfig.Builder()
            .setNetworkName(NETWORK_NAME)
            .setPassphrase(password())
            .enablePersistentMode(false)
            .setGroupOperatingBand(
                if (anyBand) WifiP2pConfig.GROUP_OWNER_BAND_AUTO else WifiP2pConfig.GROUP_OWNER_BAND_2GHZ,
            )
            .build()
        m.createGroup(c, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                busy = false
                lastProblem = ""
                Log.w(TAG, "Camera network created, any band $anyBand")
            }

            override fun onFailure(reason: Int) {
                busy = false
                Log.w(TAG, "Camera network could not be created, reason $reason, any band $anyBand")
                if (anyBand) problem("Could not open the camera Wi-Fi. Turn the hotspot off and try Wi-Fi off and on.")
                anyBand = !anyBand
            }
        })
    }

    /** Says each problem once, not on every retry. */
    private fun problem(text: String): CameraNetworkInfo? {
        if (text != lastProblem) onProblem(text)
        lastProblem = text
        return null
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        lastProblem = ""
        anyBand = false
        val c = channel ?: return
        manager?.removeGroup(c, null)
        if (Build.VERSION.SDK_INT >= 27) c.close()
        channel = null
        info = null
        busy = false
    }

    /** Random, made once; the camera is told it over Bluetooth, so nobody has to type it. */
    private fun password(): String {
        val prefs = context.getSharedPreferences("camera_network", Context.MODE_PRIVATE)
        prefs.getString("password", null)?.let { return it }
        val letters = "abcdefghjkmnpqrstuvwxyz23456789"
        val random = SecureRandom()
        val password = (1..16).map { letters[random.nextInt(letters.length)] }.joinToString("")
        prefs.edit().putString("password", password).apply()
        return password
    }

    companion object {
        val supported: Boolean get() = Build.VERSION.SDK_INT >= 29

        val permissions: Array<String> = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        fun granted(context: Context): Boolean = permissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }
}
