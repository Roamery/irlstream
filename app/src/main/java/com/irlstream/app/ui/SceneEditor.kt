package com.irlstream.app.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.irlstream.app.state.LiveState
import com.irlstream.app.Scene
import com.irlstream.app.SceneLayer
import com.irlstream.app.StreamController

/** The margins the editor and the shrunk picture both keep clear (status bar, camera cutout). */
@Composable
fun editorInsets(): WindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)

val EditorPanelWidth = 320.dp

val EditorStripHeight = 80.dp

/** What the Sources panel shows the settings of, besides a layer (by its id). */
internal const val BACKGROUND = "background"
internal const val AUDIO = "audio"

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
