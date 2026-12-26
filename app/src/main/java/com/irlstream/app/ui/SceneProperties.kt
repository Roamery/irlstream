package com.irlstream.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.irlstream.app.AUDIO_PHONE_MIC
import com.irlstream.app.LayerKind
import com.irlstream.app.Scene
import com.irlstream.app.SceneLayer
import com.irlstream.app.StatItem
import com.irlstream.app.StreamController
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BackgroundProperties(controller: StreamController, state: SceneEditorState, scene: Scene) {
    fun choose(cameraId: String?) {
        state.record(controller)
        controller.saveScene(scene.copy(cameraId = cameraId))
    }
    Text("What fills the whole picture.", fontSize = 12.sp, color = Color.LightGray)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = scene.cameraId == null, onClick = { choose(null) }, label = { Text("Phone camera") })
        for (cam in controller.settings.cameras) {
            FilterChip(selected = scene.cameraId == cam.id, onClick = { choose(cam.id) }, label = { Text(cam.name) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudioProperties(controller: StreamController, state: SceneEditorState, scene: Scene) {
    val cameras = controller.settings.cameras
    fun choose(audio: String?) {
        state.record(controller)
        controller.saveScene(scene.copy(audio = audio))
    }
    Text("Which sound goes on air with this scene.", fontSize = 12.sp, color = Color.LightGray)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(
            selected = scene.audio == null || (scene.audio != AUDIO_PHONE_MIC && cameras.none { it.id == scene.audio }),
            onClick = { choose(null) },
            label = { Text("Same as background") },
        )
        FilterChip(selected = scene.audio == AUDIO_PHONE_MIC, onClick = { choose(AUDIO_PHONE_MIC) }, label = { Text("Phone mic") })
        for (cam in cameras) {
            FilterChip(selected = scene.audio == cam.id, onClick = { choose(cam.id) }, label = { Text(cam.name) })
        }
    }
}

/** URL and page size; applied with the button, so the page doesn't reload on every key. */
@Composable
private fun BrowserFields(layer: SceneLayer, onChange: (SceneLayer) -> Unit) {
    var url by remember(layer.id) { mutableStateOf(layer.url) }
    var w by remember(layer.id) { mutableStateOf(layer.browserWidth.toString()) }
    var h by remember(layer.id) { mutableStateOf(layer.browserHeight.toString()) }
    val changed = url.trim() != layer.url || w != layer.browserWidth.toString() || h != layer.browserHeight.toString()
    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        label = { Text("URL (e.g. your StreamElements or Streamlabs alert box)") },
        singleLine = true,
        visualTransformation = if (layer.url.isNotEmpty() && url == layer.url) {
            androidx.compose.ui.text.input.PasswordVisualTransformation()
        } else {
            androidx.compose.ui.text.input.VisualTransformation.None
        },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = w,
            onValueChange = { w = it.filter(Char::isDigit).take(4) },
            label = { Text("Width") },
            singleLine = true,
            modifier = Modifier.width(110.dp),
        )
        OutlinedTextField(
            value = h,
            onValueChange = { h = it.filter(Char::isDigit).take(4) },
            label = { Text("Height") },
            singleLine = true,
            modifier = Modifier.width(110.dp),
        )
        Button(
            enabled = changed,
            onClick = {
                onChange(
                    layer.copy(
                        url = url.trim(),
                        browserWidth = (w.toIntOrNull() ?: 1920).coerceIn(16, 3840),
                        browserHeight = (h.toIntOrNull() ?: 1080).coerceIn(16, 2160),
                    ),
                )
            },
        ) { Text("Load") }
    }
    Text(
        "Shown like an OBS browser source, with a see-through background. Alert sounds play on the phone, " +
            "not in the stream. The URL is hidden once loaded, as alert links contain a private token.",
        fontSize = 12.sp,
        color = Color(0xFFB0B0B0),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayerProperties(controller: StreamController, state: SceneEditorState, scene: Scene, layer: SceneLayer) {
    val onChange: (SceneLayer) -> Unit = { state.saveLayer(controller, it) }
    if (layer.kind == LayerKind.CAMERA && layer.cameraId == scene.cameraId) {
        Text("This camera is already the background, so this source stays empty.", fontSize = 12.sp, color = Color(0xFFFFC107))
    }
    if (layer.kind == LayerKind.TEXT) {
        OutlinedTextField(
            value = layer.text,
            onValueChange = { onChange(layer.copy(text = it)) },
            label = { Text("Text") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (layer.kind == LayerKind.BROWSER) BrowserFields(layer, onChange)
    if (layer.kind == LayerKind.FRONT_CAMERA) {
        if (controller.phone.frontPaused) {
            Text("Off while 5x is selected. It comes back with another zoom.", fontSize = 12.sp, color = Color(0xFFFFC107))
        }
        ToggleRow("Mirror", layer.mirror) { onChange(layer.copy(mirror = it)) }
    }
    if (layer.kind == LayerKind.CLOCK) {
        ToggleRow("Show seconds", layer.clockSeconds) { onChange(layer.copy(clockSeconds = it)) }
    }
    if (layer.kind == LayerKind.STATS) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (item in StatItem.entries) {
                FilterChip(
                    selected = item in layer.statItems,
                    onClick = {
                        onChange(layer.copy(statItems = if (item in layer.statItems) layer.statItems - item else layer.statItems + item))
                    },
                    label = { Text(item.label) },
                )
            }
        }
    }
    if (layer.kind == LayerKind.CAMERA || layer.kind == LayerKind.BROWSER ||
        layer.kind == LayerKind.FRONT_CAMERA || layer.kind == LayerKind.BACK_CAMERA
    ) {
        ToggleRow("Crop", layer.cropEnabled) { onChange(layer.copy(cropEnabled = it)) }
        if (layer.cropEnabled) {
            LabeledSlider("Left", layer.cropLeft, 0f..45f) { onChange(layer.copy(cropLeft = it)) }
            LabeledSlider("Right", layer.cropRight, 0f..45f) { onChange(layer.copy(cropRight = it)) }
            LabeledSlider("Top", layer.cropTop, 0f..45f) { onChange(layer.copy(cropTop = it)) }
            LabeledSlider("Bottom", layer.cropBottom, 0f..45f) { onChange(layer.copy(cropBottom = it)) }
        }
        ToggleRow("Rounded corners", layer.roundedEnabled) { onChange(layer.copy(roundedEnabled = it)) }
        if (layer.roundedEnabled) {
            LabeledSlider("Radius", layer.cornerRadius, 1f..50f) { onChange(layer.copy(cornerRadius = it)) }
        }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
    }
    if (layer.kind == LayerKind.TEXT || layer.kind == LayerKind.CLOCK || layer.kind == LayerKind.STATS) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            for (color in TEXT_COLORS) {
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (layer.textColor == color) Color.White else Color.Transparent)
                        .padding(3.dp)
                        .clip(CircleShape)
                        .background(Color(color))
                        .clickable { onChange(layer.copy(textColor = color)) },
                )
            }
        }
    }
    LabeledSlider("Left", layer.x, 0f..100f) { onChange(layer.copy(x = it)) }
    LabeledSlider("Top", layer.y, 0f..100f) { onChange(layer.copy(y = it)) }
    LabeledSlider("Size", layer.size, 5f..100f) { onChange(layer.copy(size = it)) }
    TextButton(onClick = {
        state.record(controller)
        state.selected = null
        controller.saveScene(scene.copy(layers = scene.layers.filter { it.id != layer.id }))
    }) { Text("Remove this source", color = Color(0xFFFF6E6E)) }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private val TEXT_COLORS = listOf(
    0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFFFEB3B.toInt(), 0xFFFF5252.toInt(), 0xFF4CAF50.toInt(), 0xFF40C4FF.toInt(),
)

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label ${value.roundToInt()}%", fontSize = 12.sp, modifier = Modifier.width(78.dp))
        Slider(value = value, onValueChange = { onChange(it.roundToInt().toFloat()) }, valueRange = range, modifier = Modifier.weight(1f))
    }
}
