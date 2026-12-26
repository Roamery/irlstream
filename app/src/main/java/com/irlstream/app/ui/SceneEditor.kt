package com.irlstream.app.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.irlstream.app.AUDIO_PHONE_MIC
import com.irlstream.app.LayerKind
import com.irlstream.app.MediaImport
import com.irlstream.app.state.LiveState
import com.irlstream.app.Scene
import com.irlstream.app.SceneLayer
import com.irlstream.app.StatItem
import com.irlstream.app.StreamController
import kotlin.math.roundToInt

/** Scene switcher: one chip per scene, plus edit and add. Switching is instant, also while live. */
@Composable
fun ScenePicker(controller: StreamController, onEdit: () -> Unit) {
    val settings = controller.settings
    val activeId = settings.activeScene?.id
    Row(
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0x88000000))
            .horizontalScroll(rememberScrollState())
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (scene in settings.scenes) {
            val slot = scene.cameraId?.let { id -> controller.cameras.slots.firstOrNull { it.id == id } }
            Pill(scene.name.ifEmpty { "Scene" }, selected = scene.id == activeId, dot = slot?.connected) {
                controller.selectScene(scene.id)
            }
        }
        IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Filled.Edit, "Edit scene", tint = Color.White)
        }
        IconButton(onClick = { controller.addScene(); onEdit() }, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Filled.Add, "New scene", tint = Color.White)
        }
    }
}

@Composable
private fun Pill(label: String, selected: Boolean, dot: Boolean?, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) Color.White else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (dot != null) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (dot) Color(0xFF4CAF50) else Color(0xFF9E9E9E)))
                Spacer(Modifier.width(6.dp))
            }
            Text(label, color = if (selected) Color.Black else Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
    }
}

/** The margins the editor and the shrunk picture both keep clear (status bar, camera cutout). */
@Composable
fun editorInsets(): WindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)

val EditorPanelWidth = 320.dp
val EditorStripHeight = 80.dp

/** What the Sources panel shows the settings of, besides a layer (by its id). */
private const val BACKGROUND = "background"
private const val AUDIO = "audio"

/** What the editor keeps while it is open: the tapped source and the steps that Undo can take back. */
class SceneEditorState {
    var selected by mutableStateOf<String?>(null)
    private val history = mutableStateListOf<Pair<List<Scene>, String?>>()
    private var lastKey: String? = null
    private var lastTime = 0L

    val canUndo: Boolean get() = history.isNotEmpty()

    fun reset() {
        selected = null
        history.clear()
        lastKey = null
    }

    /**
     * Call before changing scenes. Changes with the same [key] in quick succession (a slider being dragged, text
     * being typed) become one Undo step.
     */
    fun record(controller: StreamController, key: String? = null) {
        val now = SystemClock.uptimeMillis()
        val merge = key != null && key == lastKey && now - lastTime < 1000
        lastKey = key
        lastTime = now
        if (merge) return
        history.add(controller.settings.scenes to controller.settings.activeScene?.id)
        if (history.size > 50) history.removeAt(0)
    }

    fun undo(controller: StreamController) {
        val (scenes, active) = history.removeLastOrNull() ?: return
        lastKey = null
        controller.restoreScenes(scenes, active)
    }

    /** Saves a changed layer of the scene on screen. */
    fun saveLayer(controller: StreamController, layer: SceneLayer) {
        val scene = controller.settings.activeScene ?: return
        val old = scene.layers.firstOrNull { it.id == layer.id } ?: return
        if (old == layer) return
        // Only sliders, typing and finger moves merge into one step; switches and buttons are their own.
        val continuous = old.copy(
            x = layer.x, y = layer.y, size = layer.size, text = layer.text, cornerRadius = layer.cornerRadius,
            cropLeft = layer.cropLeft, cropTop = layer.cropTop, cropRight = layer.cropRight, cropBottom = layer.cropBottom,
        ) == layer
        record(controller, if (continuous) layer.id else null)
        controller.saveScene(scene.copy(layers = scene.layers.map { if (it.id == layer.id) layer else it }))
    }
}

/**
 * The OBS-like editor around the shrunk picture: Scenes underneath, the Sources of the scene on screen on the
 * right. Every change shows at once, also while live.
 */
@Composable
fun SceneEditor(controller: StreamController, state: SceneEditorState, onClose: () -> Unit) {
    val scene = controller.settings.activeScene ?: return
    val selectedLayer = scene.layers.firstOrNull { it.id == state.selected }
    // The selected layer can vanish (Undo, another scene): fall back to the list.
    val selected = state.selected?.takeIf { it == BACKGROUND || it == AUDIO || selectedLayer != null }
    BackHandler { if (selected != null) state.selected = null else onClose() }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(editorInsets())) {
            ScenesStrip(
                controller,
                state,
                Modifier.align(Alignment.BottomStart).padding(end = EditorPanelWidth).fillMaxWidth().height(EditorStripHeight),
            )
            Surface(
                modifier = Modifier.align(Alignment.CenterEnd).width(EditorPanelWidth).fillMaxHeight(),
                color = Color(0xFF121212),
                contentColor = Color.White,
            ) {
                Column(Modifier.imePadding()) {
                    Row(Modifier.padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (selected != null) {
                            IconButton(onClick = { state.selected = null }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to sources")
                            }
                        } else {
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            when {
                                selected == BACKGROUND -> "Background"
                                selected == AUDIO -> "Audio"
                                selectedLayer != null -> sourceName(controller, selectedLayer)
                                else -> "Sources"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (controller.live.state != LiveState.OFFLINE) {
                            Text("LIVE", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        IconButton(onClick = { state.undo(controller) }, enabled = state.canUndo) {
                            Icon(Icons.AutoMirrored.Filled.Undo, "Undo")
                        }
                        Button(onClick = onClose) { Text("Done") }
                    }
                    // A fresh scroll position for each page of the panel.
                    key(scene.id, selected) {
                        Column(
                            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            when {
                                selected == BACKGROUND -> BackgroundProperties(controller, state, scene)
                                selected == AUDIO -> AudioProperties(controller, state, scene)
                                selectedLayer != null -> LayerProperties(controller, state, scene, selectedLayer)
                                else -> SourceList(controller, state, scene)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun sourceName(controller: StreamController, layer: SceneLayer): String = when (layer.kind) {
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
private fun SourceList(controller: StreamController, state: SceneEditorState, scene: Scene) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackgroundProperties(controller: StreamController, state: SceneEditorState, scene: Scene) {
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
private fun AudioProperties(controller: StreamController, state: SceneEditorState, scene: Scene) {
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

/** One card per scene. Tap shows it (switches, while live); the menu works on any scene without showing it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ScenesStrip(controller: StreamController, state: SceneEditorState, modifier: Modifier) {
    val scenes = controller.settings.scenes
    val activeId = controller.settings.activeScene?.id
    var menuFor by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }

    Row(
        modifier.background(Color(0xFF121212)).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((index, scene) in scenes.withIndex()) {
            val active = scene.id == activeId
            val textColor = if (active) Color.Black else Color.White
            Box {
                Row(
                    Modifier
                        .height(52.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) Color.White else Color(0xFF2A2A2A))
                        .combinedClickable(
                            onClick = { state.selected = null; controller.selectScene(scene.id) },
                            onLongClick = { menuFor = scene.id },
                        )
                        .padding(start = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        scene.name.ifEmpty { "Scene" },
                        color = textColor,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 140.dp),
                    )
                    IconButton(onClick = { menuFor = scene.id }) { Icon(Icons.Filled.MoreVert, "Scene options", tint = textColor) }
                }
                DropdownMenu(expanded = menuFor == scene.id, onDismissRequest = { menuFor = null }) {
                    fun pick(action: () -> Unit) {
                        menuFor = null
                        action()
                    }
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { pick { renaming = scene.id } })
                    DropdownMenuItem(text = { Text("Duplicate") }, onClick = {
                        pick { state.record(controller); controller.duplicateScene(scene.id) }
                    })
                    DropdownMenuItem(text = { Text("Move left") }, enabled = index > 0, onClick = {
                        pick { state.record(controller); controller.moveScene(scene.id, -1) }
                    })
                    DropdownMenuItem(text = { Text("Move right") }, enabled = index < scenes.lastIndex, onClick = {
                        pick { state.record(controller); controller.moveScene(scene.id, 1) }
                    })
                    DropdownMenuItem(text = { Text("Delete") }, enabled = scenes.size > 1, onClick = { pick { deleting = scene.id } })
                }
            }
        }
        IconButton(onClick = { state.record(controller); state.selected = null; controller.addScene() }) {
            Icon(Icons.Filled.Add, "New scene", tint = Color.White)
        }
    }

    scenes.firstOrNull { it.id == renaming }?.let { scene ->
        var name by remember(scene.id) { mutableStateOf(scene.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename scene") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        state.record(controller)
                        controller.saveScene(scene.copy(name = name.trim()))
                        renaming = null
                    },
                ) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    scenes.firstOrNull { it.id == deleting }?.let { scene ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"${scene.name}\"?") },
            text = { if (scene.id == activeId) Text("It is the scene on screen now; another one takes its place.") },
            confirmButton = {
                TextButton(onClick = {
                    state.record(controller)
                    controller.deleteScene(scene.id)
                    deleting = null
                }) { Text("Delete", color = Color(0xFFFF6E6E)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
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
private fun LayerProperties(controller: StreamController, state: SceneEditorState, scene: Scene, layer: SceneLayer) {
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
