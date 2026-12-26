package com.irlstream.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.irlstream.app.AUDIO_PHONE_MIC
import com.irlstream.app.LayerKind
import com.irlstream.app.MediaImport
import com.irlstream.app.Scene
import com.irlstream.app.SceneLayer
import com.irlstream.app.StreamController
import kotlin.math.roundToInt

internal fun sourceName(controller: StreamController, layer: SceneLayer): String = when (layer.kind) {
    LayerKind.CAMERA -> controller.settings.cameras.firstOrNull { it.id == layer.cameraId }?.name ?: "Camera"
    LayerKind.FRONT_CAMERA -> "Front camera"
    LayerKind.BACK_CAMERA -> "Back camera"
    LayerKind.IMAGE -> "Image"
    LayerKind.TEXT -> layer.text.ifBlank { "Text" }
    LayerKind.CLOCK -> "Clock"
    LayerKind.STATS -> "Stream stats"
    LayerKind.BROWSER -> "Browser source"
}

private val SOURCE_ROW = 48.dp

/** Layers with the front one on top (as in OBS), then the fixed background and audio rows. */
@Composable
internal fun SourceList(controller: StreamController, state: SceneEditorState, scene: Scene) {
    val front = scene.layers.asReversed()
    var dragged by remember { mutableStateOf<String?>(null) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val rowPx = with(LocalDensity.current) { SOURCE_ROW.toPx() }
    val from = front.indexOfFirst { it.id == dragged }
    val to = if (from < 0) -1 else (from + (dragY / rowPx).roundToInt()).coerceIn(0, front.lastIndex)

    fun drop(id: String) {
        val now = controller.settings.activeScene
        if (now != null) {
            val list = now.layers.asReversed().toMutableList()
            val start = list.indexOfFirst { it.id == id }
            if (start >= 0) {
                val end = (start + (dragY / rowPx).roundToInt()).coerceIn(0, list.lastIndex)
                if (end != start) {
                    list.add(end, list.removeAt(start))
                    state.record(controller)
                    controller.saveScene(now.copy(layers = list.reversed()))
                }
            }
        }
        dragged = null
        dragY = 0f
    }

    Column {
        for ((index, layer) in front.withIndex()) {
            key(layer.id) {
                // The dragged row follows the finger; the rows it passes make room.
                val shift = when {
                    from < 0 -> 0f
                    index == from -> dragY
                    from < index && index <= to -> -rowPx
                    to <= index && index < from -> rowPx
                    else -> 0f
                }
                Row(
                    Modifier
                        .zIndex(if (index == from) 1f else 0f)
                        .offset { IntOffset(0, shift.roundToInt()) }
                        .fillMaxWidth()
                        .height(SOURCE_ROW)
                        .padding(vertical = 2.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (index == from) Color(0xFF3A3A3A) else Color(0xFF242424))
                        .clickable { state.selected = layer.id },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(44.dp)
                            .pointerInput(layer.id) {
                                detectDragGestures(
                                    onDragStart = { dragged = layer.id; dragY = 0f },
                                    onDrag = { change, amount -> change.consume(); dragY += amount.y },
                                    onDragEnd = { drop(layer.id) },
                                    onDragCancel = { dragged = null; dragY = 0f },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.DragHandle, "Drag to reorder", tint = Color.Gray) }
                    Text(
                        sourceName(controller, layer),
                        color = if (layer.visible) Color.White else Color.Gray,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (layer.kind == LayerKind.CAMERA && layer.cameraId == scene.cameraId) {
                        Icon(Icons.Filled.Warning, "Already the background", tint = Color(0xFFFFC107), modifier = Modifier.size(18.dp))
                    }
                    IconButton(
                        onClick = { state.saveLayer(controller, layer.copy(visible = !layer.visible)) },
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            if (layer.visible) Icons.Filled.Visibility else Icons.Filled.VisibilityOff,
                            if (layer.visible) "Hide" else "Show",
                            tint = if (layer.visible) Color.White else Color.Gray,
                        )
                    }
                    IconButton(
                        onClick = { state.saveLayer(controller, layer.copy(locked = !layer.locked)) },
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            if (layer.locked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                            if (layer.locked) "Unlock" else "Lock",
                            tint = if (layer.locked) Color(0xFFFFC107) else Color.Gray,
                        )
                    }
                }
            }
        }
    }
    AddSourceButton(controller, state, scene)
    HorizontalDivider()
    val cameras = controller.settings.cameras
    FixedRow("Background", cameras.firstOrNull { it.id == scene.cameraId }?.name ?: "Phone camera") {
        state.selected = BACKGROUND
    }
    FixedRow(
        "Audio",
        if (scene.audio == AUDIO_PHONE_MIC) "Phone mic" else cameras.firstOrNull { it.id == scene.audio }?.name ?: "Same as background",
    ) { state.selected = AUDIO }
}

@Composable
private fun FixedRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF242424))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Text(value, color = Color.LightGray, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color.Gray)
    }
}

@Composable
private fun AddSourceButton(controller: StreamController, state: SceneEditorState, scene: Scene) {
    var open by remember { mutableStateOf(false) }

    /** New sources go to the end of the list, which is drawn in front. */
    fun add(layer: SceneLayer) {
        val now = controller.settings.activeScene ?: return
        state.record(controller)
        controller.saveScene(now.copy(layers = now.layers + layer))
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val path = uri?.let { MediaImport.image(context, it) } ?: return@rememberLauncherForActivityResult
        add(SceneLayer(kind = LayerKind.IMAGE, imagePath = path, x = 60f, y = 10f, size = 20f))
    }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Add, null)
            Spacer(Modifier.width(6.dp))
            Text("Add source")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            fun pick(action: () -> Unit) {
                open = false
                action()
            }
            DropdownMenuItem(text = { Text("Text") }, onClick = {
                pick { add(SceneLayer(kind = LayerKind.TEXT, text = "Hello", x = 55f, y = 80f, size = 25f)) }
            })
            DropdownMenuItem(text = { Text("Image") }, onClick = {
                pick { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            })
            DropdownMenuItem(text = { Text("Clock") }, onClick = {
                pick { add(SceneLayer(kind = LayerKind.CLOCK, x = 80f, y = 3f, size = 15f)) }
            })
            DropdownMenuItem(text = { Text("Stream stats") }, onClick = {
                pick { add(SceneLayer(kind = LayerKind.STATS, x = 55f, y = 90f, size = 30f)) }
            })
            DropdownMenuItem(text = { Text("Browser source") }, onClick = {
                // Alert overlays are usually made for the full 1920x1080 frame.
                pick { add(SceneLayer(kind = LayerKind.BROWSER, x = 0f, y = 0f, size = 100f)) }
            })
            // One of each phone camera per scene. The back one only when something else can be behind it.
            if (scene.layers.none { it.kind == LayerKind.FRONT_CAMERA }) {
                DropdownMenuItem(text = { Text("Front camera") }, onClick = {
                    pick { add(SceneLayer(kind = LayerKind.FRONT_CAMERA)) }
                })
            }
            if (scene.layers.none { it.kind == LayerKind.BACK_CAMERA }) {
                DropdownMenuItem(text = { Text("Back camera") }, onClick = {
                    // Its own corner, so it does not land on top of the front camera box.
                    pick { add(SceneLayer(kind = LayerKind.BACK_CAMERA, x = 5f, y = 65f)) }
                })
            }
            for (cam in controller.settings.cameras) {
                if (cam.id == scene.cameraId) continue
                DropdownMenuItem(text = { Text(cam.name) }, onClick = {
                    pick { add(SceneLayer(kind = LayerKind.CAMERA, cameraId = cam.id)) }
                })
            }
        }
    }
}
