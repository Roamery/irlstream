package com.irlstream.app.ui

import android.view.SurfaceHolder
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.viewinterop.AndroidView
import com.irlstream.app.CameraSlot
import com.irlstream.app.state.LiveState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.irlstream.app.StreamController
import android.view.SurfaceView
import com.irlstream.app.VideoInput
import com.irlstream.app.dji.BluetoothPermissions
import com.irlstream.app.dji.CameraNetwork
import com.irlstream.app.dji.DjiState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

@Composable
fun MainScreen(controller: StreamController, permissionsGranted: Boolean, onRequestPermissions: () -> Unit = {}) {
    var showSettings by remember { mutableStateOf(false) }
    var editingScene by remember { mutableStateOf(false) }
    var showSync by remember { mutableStateOf(false) }
    val editor = remember { SceneEditorState() }
    // While editing, the picture shrinks so the editor's panels don't cover any of it.
    val previewModifier = if (editingScene) {
        Modifier.fillMaxSize()
            .windowInsetsPadding(editorInsets())
            .padding(end = EditorPanelWidth, bottom = EditorStripHeight)
    } else {
        Modifier.fillMaxSize()
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (permissionsGranted) {
            AndroidView(
                modifier = previewModifier,
                factory = { ctx ->
                    SurfaceView(ctx).also { view ->
                        controller.attachView(view)
                        view.holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {}
                            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                controller.startPreview(view)
                                controller.previewResized(view, width, height)
                            }
                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                controller.stopPreview(view)
                            }
                        })
                    }
                },
            )
        } else {
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("IRL Stream needs the camera and microphone.", color = Color.White)
                androidx.compose.material3.Button(onClick = onRequestPermissions, modifier = Modifier.padding(top = 12.dp)) {
                    Text("Allow camera and microphone")
                }
            }
        }

        if (editingScene) PreviewTouch(controller, editor, previewModifier)

        if (!editingScene) StatusPanel(controller, Modifier.align(Alignment.TopStart).padding(12.dp))
        // Top right, left of the button column (72 dp GO LIVE button + 12 dp margin).
        if (!editingScene && permissionsGranted) {
            AudioMeters(
                controller,
                Modifier.align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 4.dp, end = 96.dp),
            )
        }

        if (!editingScene) {
            // Bottom-left, clear of the front camera cutout (middle of the left edge in landscape).
            RoundButton(
                onClick = controller.twitch::toggleChat,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 24.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Chat,
                    "Twitch chat",
                    tint = if (controller.twitch.chatVisible) Color(0xFFB388FF) else Color.White,
                )
            }
            if (controller.twitch.chatVisible) {
                ChatOverlay(
                    controller,
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 72.dp, top = 48.dp, bottom = 12.dp)
                        .width(250.dp)
                        .fillMaxHeight(),
                )
            }
        }

        if (controller.videoBlackedOut) {
            Text(
                "VIDEO BLACKED OUT",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFD32F2F))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        if (!editingScene) Column(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Cameras this scene uses, and any other that is running, so it can still be stopped.
            val djiSlots = controller.cameras.slots.filter {
                it.camera.isDji && (controller.sceneUses(it.id) || it.djiWanted || it.djiState.busy)
            }
            if (djiSlots.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (slot in djiSlots) DjiButton(controller, slot)
                }
            }
            ScenePicker(controller, onEdit = { editor.reset(); editingScene = true })
        }

        // Vertical zoom column, left of the button column (72 dp GO LIVE button + 12 dp margin).
        if (!editingScene && controller.phone.backCameraShown && controller.phone.lenses.size > 1) {
            LensPicker(controller, Modifier.align(Alignment.CenterEnd).padding(end = 96.dp))
        }

        if (!editingScene) Column(
            modifier = Modifier.align(Alignment.CenterEnd).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            RoundButton(onClick = { showSettings = true }, enabled = controller.live.state == LiveState.OFFLINE) {
                Icon(Icons.Filled.Settings, "Settings", tint = Color.White)
            }
            if (!controller.usingIngest) {
                RoundButton(onClick = controller.phone::toggleTorch) {
                    Icon(if (controller.phone.torch) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff, "Torch", tint = Color.White)
                }
                // A scene with phone camera sources decides itself which camera is where.
                if (!controller.phone.hasPhoneSources) {
                    RoundButton(onClick = controller.phone::switchCamera) {
                        Icon(Icons.Filled.Cameraswitch, "Switch camera", tint = Color.White)
                    }
                }
            }
            if (controller.settings.rtmpServerEnabled && controller.cameras.slots.isNotEmpty()) {
                RoundButton(onClick = { showSync = !showSync }) {
                    Icon(Icons.Filled.Sync, "Camera sync", tint = if (controller.sync.phoneDelayMs > 0) Color(0xFF81C784) else Color.White)
                }
            }
            RoundButton(onClick = controller::toggleBlackout) {
                Icon(
                    if (controller.videoBlackedOut) Icons.Filled.VideocamOff else Icons.Filled.Videocam,
                    "Black out video",
                    tint = if (controller.videoBlackedOut) Color(0xFFFF5252) else Color.White,
                )
            }
            RoundButton(onClick = controller::toggleMute) {
                Icon(
                    if (controller.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                    "Mute",
                    tint = if (controller.muted) Color(0xFFFF5252) else Color.White,
                )
            }
            LiveButton(controller)
        }

        // While the phone picture is delayed to match the cameras: a small undelayed one for framing.
        if (!editingScene && permissionsGranted && !controller.usingIngest && controller.sync.phoneDelayMs > 0) {
            LivePicture(controller, Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 84.dp))
        }

        if (showSync && !editingScene) {
            SyncPanel(controller, Modifier.align(Alignment.Center), onClose = { showSync = false })
        }

        if (editingScene) {
            SceneEditor(controller, editor, onClose = { editingScene = false })
        }

        if (showSettings) {
            SettingsScreen(
                initial = controller.settings,
                djiUrlFor = { cam, s -> controller.cameras.djiRtmpUrl(cam, s) },
                controller = controller,
                onSave = {
                    controller.updateSettings(it)
                    showSettings = false
                },
                onCancel = { showSettings = false },
            )
        }
    }
}

@Composable
private fun RoundButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(48.dp).clip(CircleShape).background(Color(0x88000000)),
    ) { content() }
}

@Composable
private fun LensPicker(controller: StreamController, modifier: Modifier) {
    val active = controller.phone.activeLensId
    Column(
        modifier = modifier.clip(RoundedCornerShape(24.dp)).background(Color(0x88000000)).padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Longest zoom on top, like a zoom slider.
        for (lens in controller.phone.lenses.reversed()) {
            val selected = lens.id == active
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (selected) Color.White else Color.Transparent)
                    .clickable { controller.selectLens(lens.id) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    lens.label,
                    color = if (selected) Color.Black else Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

/** Starts/stops one DJI camera's stream over Bluetooth and shows where it is in the handshake. */
@Composable
private fun DjiButton(controller: StreamController, slot: CameraSlot) {
    val context = LocalContext.current
    val state = slot.djiState
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) controller.startDjiCamera(slot.id)
    }
    val wanted = slot.djiWanted
    val name = slot.camera.name.ifEmpty { "DJI camera" }
    val battery = slot.djiBattery?.let { " · $it%" } ?: ""
    val label = when {
        wanted && slot.reconnectText.isNotEmpty() -> "$name: ${slot.reconnectText}  ·  Stop"
        wanted && !state.busy -> "$name: connecting…  ·  Stop"
        state == DjiState.STREAMING -> "$name$battery  ·  Stop"
        state == DjiState.IDLE -> "Start $name"
        state.busy -> "$name: ${state.label}$battery  ·  Stop"
        else -> "$name: ${state.label}  ·  Retry"
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                when {
                    slot.reconnectText.isNotEmpty() -> Color(0xCCE0A000)
                    state == DjiState.STREAMING -> Color(0xCC2E7D32)
                    state.busy -> Color(0xCCE0A000)
                    state == DjiState.IDLE -> Color(0x88000000)
                    else -> Color(0xCCD32F2F)
                },
            )
            .clickable {
                if (wanted || state.busy) {
                    controller.stopDjiCamera(slot.id)
                } else if (BluetoothPermissions.granted(context) &&
                    (!controller.settings.djiOwnNetwork || CameraNetwork.granted(context))
                ) {
                    controller.startDjiCamera(slot.id)
                } else {
                    launcher.launch(
                        if (controller.settings.djiOwnNetwork) BluetoothPermissions.needed + CameraNetwork.permissions
                        else BluetoothPermissions.needed,
                    )
                }
            }
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(label, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
    }
}

@Composable
private fun LiveButton(controller: StreamController) {
    val state = controller.live.state
    val color = when (state) {
        LiveState.OFFLINE -> Color(0xFF444444)
        LiveState.CONNECTING, LiveState.RECONNECTING -> Color(0xFFE0A000)
        LiveState.LIVE -> Color(0xFFD32F2F)
    }
    val label = when (state) {
        LiveState.OFFLINE -> "GO LIVE"
        LiveState.CONNECTING -> "…"
        LiveState.RECONNECTING -> "RETRY"
        LiveState.LIVE -> "END"
    }
    IconButton(
        onClick = controller::toggleLive,
        modifier = Modifier.size(72.dp).clip(CircleShape).background(color),
    ) {
        Text(label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}

@Composable
private fun StatusPanel(controller: StreamController, modifier: Modifier) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val small = 12.sp
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0x88000000))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        val profile = controller.settings.selected
        Text(profile?.name ?: "No stream", color = Color.White, fontSize = small, fontWeight = FontWeight.Bold)
        if (controller.live.state == LiveState.LIVE && controller.live.sinceMs > 0) {
            val seconds = (now - controller.live.sinceMs) / 1000
            Text(
                "LIVE %d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60),
                color = Color(0xFFFF5252),
                fontSize = small,
            )
        }
        controller.twitch.viewers?.let { viewers ->
            Text(
                when {
                    viewers == com.irlstream.app.chat.VIEWERS_NOT_LIVE -> "Twitch: not live yet"
                    viewers == 1 -> "1 viewer on Twitch"
                    else -> "$viewers viewers on Twitch"
                },
                color = Color(0xFFBF94FF),
                fontSize = small,
                fontWeight = FontWeight.Bold,
            )
        }
        if (controller.live.state != LiveState.OFFLINE) {
            val target = if (controller.live.targetKbps > 0) " (target ${controller.live.targetKbps})" else ""
            Text("${controller.live.sendKbps} kbps$target", color = Color.White, fontSize = small)
            if (controller.live.rttMs > 0) Text("RTT ${controller.live.rttMs} ms", color = Color.White, fontSize = small)
        }
        for (link in controller.live.links) {
            Row {
                Text(
                    "${link.name}: ${link.kbps} kbps · ${link.rttMs} ms · ${link.inFlight} in flight",
                    color = if (link.active) Color.White else Color.Gray,
                    fontSize = small,
                )
            }
        }
        if (controller.usingIngest) {
            val slot = controller.cameras.active
            if (slot != null && slot.connected) {
                Text("${slot.camera.name}: ${slot.info}", color = Color(0xFF81C784), fontSize = small)
            } else if (slot != null) {
                Text("Waiting for ${slot.camera.name} on", color = Color(0xFFFFC107), fontSize = small)
                for (url in controller.cameras.ingestUrls(slot.camera)) Text(url, color = Color.White, fontSize = small)
            }
        }
        if (controller.cameras.serverError.isNotEmpty()) {
            Text(controller.cameras.serverError, color = Color(0xFFFF5252), fontSize = small)
        }
        if (controller.statusText.isNotEmpty()) {
            Text(controller.statusText, color = Color(0xFFFFC107), fontSize = small)
        }
    }
}
