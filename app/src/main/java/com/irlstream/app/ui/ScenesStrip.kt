package com.irlstream.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.irlstream.app.Scene
import com.irlstream.app.StreamController

/** One card per scene. Tap shows it (switches, while live); the menu works on any scene without showing it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ScenesStrip(controller: StreamController, state: SceneEditorState, modifier: Modifier) {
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
