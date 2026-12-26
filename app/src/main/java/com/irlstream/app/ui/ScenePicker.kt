package com.irlstream.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.irlstream.app.Scene
import com.irlstream.app.StreamController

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
