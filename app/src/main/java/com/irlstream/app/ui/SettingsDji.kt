package com.irlstream.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.irlstream.app.AppSettings
import com.irlstream.app.ExternalCamera
import com.irlstream.app.ingest.LocalAddresses
import androidx.compose.material3.Switch
import com.irlstream.app.dji.BluetoothPermissions
import com.irlstream.app.dji.CameraNetwork
import com.irlstream.app.dji.DjiFoundDevice
import com.irlstream.app.dji.DjiScanner
import com.irlstream.app.dji.DjiStabilization
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import kotlin.math.roundToInt

@Composable
internal fun DjiSection(s: AppSettings, update: (AppSettings) -> Unit) {
    val context = LocalContext.current
    var found by remember { mutableStateOf<List<DjiFoundDevice>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var scanError by remember { mutableStateOf("") }
    val scanner = remember { DjiScanner(context) { found = it } }
    DisposableEffect(Unit) { onDispose { scanner.stop() } }
    LaunchedEffect(scanning) {
        if (scanning) {
            delay(30_000)
            scanning = false
            if (found.isEmpty()) scanError = "No DJI camera found. Turn the camera on and keep it close."
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) {
            scanning = scanner.start()
            scanError = if (scanning) "" else "Turn on Bluetooth to scan."
        } else {
            scanError = "Bluetooth permission is needed to find the camera."
        }
    }

    Text("DJI cameras (Bluetooth)", style = MaterialTheme.typography.titleMedium)
    Text(
        "Lets this app join each camera to Wi-Fi and start its stream, so you don't need DJI Mimo. " +
            "Works with Osmo Action 2–6, Osmo 360 and Osmo Pocket 3/4. Pair once: the camera asks you to accept. " +
            "Add as many as you like; each gets its own stream key.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(onClick = {
        scanError = ""
        permissionLauncher.launch(BluetoothPermissions.needed)
    }) {
        Text(if (scanning) "Scanning…" else "Scan for DJI cameras")
    }
    if (scanError.isNotEmpty()) Text(scanError, color = MaterialTheme.colorScheme.error)
    for (device in found) {
        val added = s.cameras.any { it.djiAddress == device.address }
        Row(
            modifier = Modifier.fillMaxWidth().clickable(enabled = !added) {
                update(
                    s.copy(
                        rtmpServerEnabled = true,
                        cameras = s.cameras + ExternalCamera(
                            name = device.name,
                            djiAddress = device.address,
                            djiModel = device.model,
                        ),
                    ),
                )
            }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Add, null)
            Spacer(Modifier.width(8.dp))
            Text("${device.name} · ${device.model.label}" + if (added) "  (added)" else "  (tap to add)")
        }
    }
    val djiCameras = s.cameras.filter { it.isDji }
    if (djiCameras.isEmpty()) return

    val networkPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) update(s.copy(djiOwnNetwork = true))
    }
    if (CameraNetwork.supported) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Let the app open its own Wi-Fi for the cameras (experimental)", modifier = Modifier.weight(1f))
            Switch(
                checked = s.djiOwnNetwork,
                onCheckedChange = { on ->
                    if (on) networkPermission.launch(CameraNetwork.permissions) else update(s.copy(djiOwnNetwork = false))
                },
            )
        }
    }
    if (s.djiOwnNetwork) {
        Text(
            "Keep Wi-Fi on and the hotspot off. The Wi-Fi name, password and \"stream over\" choice below are " +
                "only used for cameras with a custom URL.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text("Wi-Fi the cameras join (your phone's hotspot, or the Wi-Fi the phone is on)", style = MaterialTheme.typography.bodySmall)
    var showPassword by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = s.djiWifiSsid,
            onValueChange = { update(s.copy(djiWifiSsid = it)) },
            label = { Text("Wi-Fi name") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = s.djiWifiPassword,
            onValueChange = { update(s.copy(djiWifiPassword = it)) },
            label = { Text("Wi-Fi password") },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showPassword = !showPassword }) { Text(if (showPassword) "Hide" else "Show") }
            },
            modifier = Modifier.weight(1f),
        )
    }

    val interfaces = LocalAddresses.ipv4()
    ChipRow(
        "Cameras stream to this phone over",
        listOf("") + interfaces.map { it.first },
        s.djiInterface.takeIf { name -> name.isEmpty() || interfaces.any { it.first == name } } ?: "",
        { name ->
            when {
                name.isEmpty() -> "Automatic"
                name == "wlan0" -> "Wi-Fi"
                else -> "Hotspot ($name)"
            }
        },
    ) { update(s.copy(djiInterface = it)) }

    ChipRow("Camera resolution", listOf(720, 1080), s.djiHeight, { "${it}p" }) { update(s.copy(djiHeight = it)) }
    Text(
        "DJI cameras live stream at 30 fps. 60 fps only works when recording on the camera, not for live streaming.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text("Camera bitrate: ${"%.1f".format(s.djiBitrateKbps / 1000f)} Mbps (each camera)")
    Slider(
        value = s.djiBitrateKbps.toFloat(),
        onValueChange = { update(s.copy(djiBitrateKbps = ((it / 500).roundToInt() * 500).coerceIn(1000, 16000))) },
        valueRange = 1000f..16000f,
    )
    if (djiCameras.any { it.djiModel.hasStabilizationSetting }) {
        Column {
            Text("Image stabilization")
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (option in DjiStabilization.entries) {
                    FilterChip(
                        selected = option == s.djiStabilization,
                        onClick = { update(s.copy(djiStabilization = option)) },
                        label = { Text(option.label) },
                    )
                }
            }
        }
    }
}
