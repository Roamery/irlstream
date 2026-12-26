package com.irlstream.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.irlstream.app.AppSettings
import com.irlstream.app.BlackoutMediaKind
import com.irlstream.app.BlackoutMode
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Color
import com.irlstream.app.Codec
import com.irlstream.app.Resolution
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt

@Composable
internal fun VideoTab(s: AppSettings, controller: com.irlstream.app.StreamController, update: (AppSettings) -> Unit) {
            Text("Video", style = MaterialTheme.typography.titleMedium)
            ChipRow("Resolution", Resolution.entries, s.resolution, { it.label }) { update(s.copy(resolution = it)) }
            ChipRow("Frame rate", listOf(30, 60), s.fps, { "$it fps" }) { update(s.copy(fps = it)) }
            ChipRow("Codec", Codec.entries, s.codec, { it.label }) { update(s.copy(codec = it)) }

            Text("Maximum bitrate: ${"%.1f".format(s.bitrateKbps / 1000f)} Mbps")
            Slider(
                value = s.bitrateKbps.toFloat(),
                onValueChange = { update(s.copy(bitrateKbps = ((it / 500).roundToInt() * 500).coerceAtLeast(500))) },
                valueRange = 500f..20000f,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Adaptive bitrate")
                    Text(
                        "Lowers the bitrate when the network struggles and raises it again when it recovers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = s.adaptiveBitrate, onCheckedChange = { update(s.copy(adaptiveBitrate = it)) })
            }

            HorizontalDivider()
            BlackoutSection(s, controller, update)
}

/** What viewers see while the blackout button is on: black, the user's picture/GIF/video, or one of their scenes. */
@Composable
private fun BlackoutSection(s: AppSettings, controller: com.irlstream.app.StreamController, update: (AppSettings) -> Unit) {
    var error by remember { mutableStateOf("") }
    val context = LocalContext.current
    val onPicked = { uri: android.net.Uri? ->
        if (uri != null) {
            val imported = com.irlstream.app.MediaImport.blackout(context, uri)
            if (imported == null) {
                error = "Could not read that file."
            } else {
                error = ""
                update(s.copy(blackoutMode = BlackoutMode.MEDIA, blackoutMediaPath = imported.first, blackoutMediaKind = imported.second))
            }
        }
    }
    val galleryPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { onPicked(it) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { onPicked(it) }

    Text("Blackout screen", style = MaterialTheme.typography.titleMedium)
    Text(
        "What viewers see while the blackout button is on. Videos loop without their sound; the stream keeps " +
            "your microphone (or camera) audio as usual.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ChipRow("Show", BlackoutMode.entries, s.blackoutMode, { it.label }) { update(s.copy(blackoutMode = it)) }

    when (s.blackoutMode) {
        BlackoutMode.BLACK -> Text("Black with the blackout symbol.", style = MaterialTheme.typography.bodySmall)
        BlackoutMode.MEDIA -> {
            val path = s.blackoutMediaPath
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (path != null && s.blackoutMediaKind == BlackoutMediaKind.IMAGE) {
                    coil3.compose.AsyncImage(
                        model = java.io.File(path),
                        contentDescription = "Blackout picture",
                        modifier = Modifier.width(160.dp).height(90.dp).background(Color.Black),
                    )
                }
                Text(
                    when {
                        path == null -> "Nothing chosen yet: viewers see black until you pick something."
                        s.blackoutMediaKind == BlackoutMediaKind.VIDEO -> "A video is chosen."
                        else -> "Picture or GIF chosen."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    galleryPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                }) { Text("From gallery") }
                OutlinedButton(onClick = { filePicker.launch(arrayOf("image/*", "video/*")) }) { Text("From files") }
                if (path != null) {
                    TextButton(onClick = { update(s.copy(blackoutMediaPath = null, blackoutMode = BlackoutMode.BLACK)) }) { Text("Remove") }
                }
            }
            ChipRow("Size", listOf(false, true), s.blackoutFill, { if (it) "Fill the frame" else "Show all of it" }) {
                update(s.copy(blackoutFill = it))
            }
        }
        BlackoutMode.SCENE -> {
            Text(
                "Blackout switches to this scene, and back to the one before when you turn it off.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (scene in s.scenes) {
                    FilterChip(
                        selected = scene.id == s.blackoutSceneId,
                        onClick = { update(s.copy(blackoutSceneId = scene.id)) },
                        label = { Text(scene.name) },
                    )
                }
            }
            val chosen = s.scenes.firstOrNull { it.id == s.blackoutSceneId }
            if (chosen == null) {
                Text("Pick a scene; until then viewers see black.", style = MaterialTheme.typography.bodySmall)
            } else {
                // Blackout is meant to hide things: say plainly what this scene still puts on air.
                val visible = chosen.layers.filter { it.visible }
                val shown = buildList {
                    add(chosen.cameraId?.let { id -> s.cameras.firstOrNull { it.id == id }?.name?.let { "camera \"$it\"" } } ?: "the phone camera")
                    visible.filter { it.kind == com.irlstream.app.LayerKind.CAMERA }.forEach { l ->
                        add("camera \"${s.cameras.firstOrNull { it.id == l.cameraId }?.name ?: "?"}\"")
                    }
                    visible.count { it.kind == com.irlstream.app.LayerKind.IMAGE }.takeIf { it > 0 }?.let { add(if (it == 1) "1 image" else "$it images") }
                    visible.count { it.kind == com.irlstream.app.LayerKind.BROWSER }.takeIf { it > 0 }?.let { add(if (it == 1) "1 web page" else "$it web pages") }
                    visible.count { it.kind == com.irlstream.app.LayerKind.TEXT }.takeIf { it > 0 }?.let { add(if (it == 1) "1 text" else "$it texts") }
                }
                Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer, shape = MaterialTheme.shapes.small) {
                    Text(
                        "Careful: during blackout viewers see everything on \"${chosen.name}\" live: " +
                            shown.joinToString(", ") + ", and hear its sound. Set this scene up so it only shows " +
                            "what you want seen (for example a picture over the whole frame), and check it before you go live.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
        }
    }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
}
