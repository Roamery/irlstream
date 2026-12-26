package com.irlstream.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.irlstream.app.CameraSlot
import com.irlstream.app.StreamController

/** Lining up the phone camera and mic with the external cameras: auto sync from sound, or by hand. */
@Composable
fun SyncPanel(controller: StreamController, modifier: Modifier, onClose: () -> Unit) {
    val sync = controller.sync
    val small = 12.sp
    Column(
        modifier = modifier
            .width(360.dp)
            .heightIn(max = 340.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xE6202020))
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Camera sync (test)", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("Close") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Delay phone camera + mic to match", color = Color.White, fontSize = small, modifier = Modifier.weight(1f))
            Switch(checked = sync.enabled, onCheckedChange = { sync.changeEnabled(it) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Keep in sync automatically", color = Color.White, fontSize = small)
                Text("Re-checks by sound every 15 s, also while live", color = Color.LightGray, fontSize = 10.sp)
            }
            Switch(checked = sync.keepInSync, onCheckedChange = { sync.changeKeepInSync(it) })
        }
        Text(
            if (sync.phoneDelayMs > 0) "Phone camera and mic delayed by ${sync.phoneDelayMs} ms" else "Phone not delayed",
            color = Color(0xFF81C784),
            fontSize = small,
        )
        val slots = controller.cameras.slots
        if (slots.isEmpty()) Text("No external cameras", color = Color.LightGray, fontSize = small)
        for (slot in slots) CameraSyncRow(controller, slot)
        Text(
            "Camera buffer: ${controller.settings.ingestLatencyMs} ms (Settings › External cameras). It is part of the " +
                "lag: a smaller buffer means less delay for everything, but more stutter on bad Wi-Fi.",
            color = Color.LightGray,
            fontSize = 10.sp,
        )
    }
}

@Composable
private fun CameraSyncRow(controller: StreamController, slot: CameraSlot) {
    val sync = controller.sync
    val lag = sync.lagOf(slot.id)
    var dragging by remember { mutableStateOf<Float?>(null) }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                slot.camera.name + if (slot.connected) "" else " (not connected)",
                color = if (slot.connected) Color.White else Color.Gray,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                when {
                    dragging != null -> "${dragging!!.toInt()} ms"
                    lag != null -> "lag $lag ms"
                    else -> "not synced"
                },
                color = Color.White,
                fontSize = 12.sp,
            )
        }
        Slider(
            value = dragging ?: (lag ?: 0).toFloat(),
            onValueChange = { dragging = (Math.round(it / 10f) * 10).toFloat() },
            onValueChangeFinished = {
                dragging?.let { sync.setLag(slot.id, it.toInt()) }
                dragging = null
            },
            valueRange = -300f..2500f,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { sync.autoSync(slot) },
                enabled = slot.connected && sync.measuring == null,
            ) { Text(if (sync.measuring == slot.id) "Listening…" else "Auto sync", fontSize = 12.sp) }
            OutlinedButton(onClick = { sync.setLag(slot.id, (lag ?: 0) - 20) }) { Text("−20", fontSize = 12.sp, color = Color.White) }
            OutlinedButton(onClick = { sync.setLag(slot.id, (lag ?: 0) + 20) }) { Text("+20", fontSize = 12.sp, color = Color.White) }
            Spacer(Modifier.weight(1f))
            if (lag != null) TextButton(onClick = { sync.clearLag(slot.id) }) { Text("Reset", fontSize = 12.sp) }
        }
        sync.status[slot.id]?.let { Text(it, color = Color(0xFFFFC107), fontSize = 11.sp) }
    }
}
