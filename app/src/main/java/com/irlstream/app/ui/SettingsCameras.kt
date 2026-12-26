package com.irlstream.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.irlstream.app.AppSettings
import androidx.compose.foundation.background
import com.irlstream.app.ExternalCamera
import com.irlstream.app.ingest.LocalAddresses
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.selection.SelectionContainer

private fun keyFilter(v: String) = v.filter { it.isLetterOrDigit() || it == '-' || it == '_' }

@Composable
internal fun ExternalCamerasSection(
    s: AppSettings,
    djiUrlFor: (ExternalCamera, AppSettings) -> String?,
    update: (AppSettings) -> Unit,
) {
    fun updateCamera(cam: ExternalCamera) = update(s.copy(cameras = s.cameras.map { if (it.id == cam.id) cam else it }))

    Text("External cameras (RTMP server)", style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Accept cameras over RTMP")
            Text(
                "DJI Osmo Action, GoPro, drones or OBS publish to this phone, each with its own stream key, and you " +
                    "switch between them on the main screen. Put the cameras on the same Wi-Fi or this phone's hotspot.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = s.rtmpServerEnabled, onCheckedChange = { update(s.copy(rtmpServerEnabled = it)) })
    }
    if (!s.rtmpServerEnabled) return

    OutlinedTextField(
        value = s.rtmpServerPort.toString(),
        onValueChange = { v -> v.toIntOrNull()?.takeIf { it in 1..65535 }?.let { update(s.copy(rtmpServerPort = it)) } },
        label = { Text("Port") },
        singleLine = true,
        modifier = Modifier.width(110.dp),
    )
    val addresses = LocalAddresses.ipv4()
    if (addresses.isEmpty()) Text("No Wi-Fi or hotspot network yet.", color = MaterialTheme.colorScheme.error)

    for ((index, cam) in s.cameras.withIndex()) {
        Surface(
            tonalElevation = 2.dp,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = cam.name,
                        onValueChange = { updateCamera(cam.copy(name = it)) },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = cam.streamKey,
                        onValueChange = { v -> updateCamera(cam.copy(streamKey = keyFilter(v))) },
                        label = { Text("Stream key") },
                        singleLine = true,
                        isError = cam.streamKey.isBlank() || s.cameras.any { it.id != cam.id && it.streamKey == cam.streamKey },
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { update(s.copy(cameras = s.cameras.filter { it.id != cam.id })) }) {
                        Icon(Icons.Filled.Delete, "Remove camera")
                    }
                }
                if (cam.isDji) {
                    Text(
                        "DJI ${cam.djiModel.label}, controlled over Bluetooth",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                    )
                    OutlinedTextField(
                        value = cam.customUrl,
                        onValueChange = { updateCamera(cam.copy(customUrl = it.trim())) },
                        label = { Text("Custom RTMP URL (optional, instead of this phone)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Streams to: ${djiUrlFor(cam, s) ?: "no network yet"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text("Enter this URL in the camera:", style = MaterialTheme.typography.bodySmall)
                    for ((name, ip) in addresses) {
                        SelectionContainer {
                            Text("rtmp://$ip:${s.rtmpServerPort}/live/${cam.streamKey}   ($name)", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        if (index == s.cameras.lastIndex) Spacer(Modifier.width(1.dp))
    }
    OutlinedButton(onClick = {
        update(s.copy(cameras = s.cameras + ExternalCamera(name = "Camera ${s.cameras.size + 1}")))
    }) {
        Icon(Icons.Filled.Add, null)
        Spacer(Modifier.width(6.dp))
        Text("Add RTMP camera")
    }

    ChipRow("Camera buffer", listOf(150, 300, 500, 1000, 2000), s.ingestLatencyMs, { "${it} ms" }) {
        update(s.copy(ingestLatencyMs = it))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Use the camera's audio")
            Text(
                "For scenes whose audio is \"Same as background\". Off uses the phone microphone while a camera is the " +
                    "background. Each scene can also pick a mic of its own in the scene editor.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = s.ingestAudio, onCheckedChange = { update(s.copy(ingestAudio = it)) })
    }
}
