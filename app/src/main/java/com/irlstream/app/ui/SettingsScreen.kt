package com.irlstream.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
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
import com.irlstream.app.ExternalCamera
import com.irlstream.app.Resolution
import com.irlstream.app.StreamProfile
import com.irlstream.app.ingest.LocalAddresses
import com.irlstream.app.dji.BluetoothPermissions
import com.irlstream.app.dji.DjiFoundDevice
import com.irlstream.app.dji.DjiScanner
import com.irlstream.app.dji.DjiStabilization
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.text.selection.SelectionContainer
import kotlin.math.roundToInt

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    initial: AppSettings,
    djiUrlFor: (ExternalCamera, AppSettings) -> String?,
    controller: com.irlstream.app.StreamController,
    onSave: (AppSettings) -> Unit,
    onCancel: () -> Unit,
) {
    var s by remember { mutableStateOf(initial.copy(selectedId = initial.selected?.id)) }

    // Surface sets LocalContentColor to onBackground, so every Text without an explicit color is readable.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                Text("Settings", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onCancel) { Text("Cancel") }
                Button(onClick = { onSave(s) }) { Text("Save") }
            }
            PrimaryTabRow(selectedTabIndex = tab) {
                SETTINGS_TABS.forEachIndexed { index, title ->
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) })
                }
            }
            // key(tab): each tab starts at its top instead of keeping the previous tab's scroll position.
            key(tab) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (tab) {
                        0 -> StreamsTab(s) { s = it }
                        1 -> VideoTab(s, controller) { s = it }
                        2 -> ExternalCamerasSection(s, djiUrlFor) { s = it }
                        3 -> DjiSection(s) { s = it }
                        4 -> ChatTab(s, controller) { s = it }
                        else -> BackupTab(s) { s = it }
                    }
                }
            }
        }
    }
}

private val SETTINGS_TABS = listOf("Streams", "Video", "External cameras", "DJI cameras", "Chat", "Backup")

@Composable
private fun BackupTab(s: AppSettings, update: (AppSettings) -> Unit) {
    val context = LocalContext.current
    var result by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        result = runCatching { com.irlstream.app.SettingsBackup.export(context, s, uri) }
            .fold({ "Exported. Keep the file private: it contains your stream keys." }, { "Export failed: ${it.message}" })
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val imported = runCatching { com.irlstream.app.SettingsBackup.import(context, uri) }.getOrNull()
        result = if (imported != null) {
            update(imported)
            "Imported. Check it, then tap Save. Sign in with Twitch again in the Chat tab."
        } else {
            "That file is not an IRL Stream backup."
        }
    }
    Text("Backup", style = MaterialTheme.typography.titleMedium)
    Text(
        "Saves everything you set up into one file: stream profiles with their keys, cameras, scenes with their " +
            "images, video and DJI settings. The Twitch sign-in is not included. The file contains your stream " +
            "keys and Wi-Fi password, so keep it private.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { exportLauncher.launch("irlstream-backup.zip") }) { Text("Export settings") }
        OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/zip", "application/octet-stream")) }) {
            Text("Import settings")
        }
    }
    if (result.isNotEmpty()) Text(result, fontWeight = FontWeight.Bold)
}

@Composable
private fun ChatTab(s: AppSettings, controller: com.irlstream.app.StreamController, update: (AppSettings) -> Unit) {
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    Text("Twitch chat", style = MaterialTheme.typography.titleMedium)
    Text(
        "The chat button on the left of the main screen shows the chat on your screen only, never in the stream. " +
            "Emotes from Twitch, BetterTTV, FrankerFaceZ and 7TV are shown, animated ones too.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        value = s.twitchChannel,
        onValueChange = { update(s.copy(twitchChannel = it.trim().removePrefix("#"))) },
        label = { Text("Channel to show (your Twitch name)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )

    HorizontalDivider()
    Text("Sending messages", style = MaterialTheme.typography.titleMedium)
    val login = controller.twitch.login
    if (login != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Signed in as $login", modifier = Modifier.weight(1f))
            TextButton(onClick = controller.twitch::signOut) { Text("Sign out") }
        }
    } else {
        Text(
            "Reading chat needs nothing. To write, sign in once with Twitch. That needs a free Twitch app of your " +
                "own: at dev.twitch.tv/console choose Register Your Application, use the OAuth Redirect URL " +
                "http://localhost, any category, and Client Type \"Public\". Then copy its Client ID here. " +
                "The Client ID is not a password.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = s.twitchClientId,
            onValueChange = { update(s.copy(twitchClientId = it.trim())) },
            label = { Text("Client ID of your Twitch app") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { uriHandler.openUri("https://dev.twitch.tv/console/apps/create") }) {
                Text("Open dev.twitch.tv")
            }
            Button(onClick = { controller.twitch.signIn(s.twitchClientId) }, enabled = s.twitchClientId.isNotBlank()) {
                Text("Sign in with Twitch")
            }
        }
        if (controller.twitch.signInText.isNotEmpty()) Text(controller.twitch.signInText, fontWeight = FontWeight.Bold)
        controller.twitch.signInUrl?.let { url ->
            OutlinedButton(onClick = { uriHandler.openUri(url) }) { Text("Open the Twitch sign-in page") }
        }
    }

    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Twitch viewer count")
            Text(
                "While live, shows how many people watch your channel (top left, and as a stats item in scenes). " +
                    "Needs the Twitch sign-in above.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = s.twitchViewerCount, onCheckedChange = { update(s.copy(twitchViewerCount = it)) })
    }
}

@Composable
private fun StreamsTab(s: AppSettings, update: (AppSettings) -> Unit) {
            Text("Streams", style = MaterialTheme.typography.titleMedium)
            Text(
                "rtmp:// or rtmps:// for Twitch, YouTube and Kick · srt:// for OBS · srtla:// to bond cellular + Wi-Fi",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (profile in s.profiles) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = profile.id == s.selectedId, onClick = { update(s.copy(selectedId = profile.id)) })
                    Column(Modifier.weight(1f)) {
                        OutlinedTextField(
                            value = profile.name,
                            onValueChange = { v -> update(s.copy(profiles = s.profiles.map { if (it.id == profile.id) it.copy(name = v) else it })) },
                            label = { Text("Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = profile.url,
                            onValueChange = { v -> update(s.copy(profiles = s.profiles.map { if (it.id == profile.id) it.copy(url = v) else it })) },
                            label = { Text("URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    IconButton(onClick = { update(s.copy(profiles = s.profiles.filter { it.id != profile.id })) }) {
                        Icon(Icons.Filled.Delete, "Delete")
                    }
                }
                HorizontalDivider()
            }
            OutlinedButton(onClick = {
                val p = StreamProfile(name = "New stream", url = "")
                update(s.copy(profiles = s.profiles + p, selectedId = p.id))
            }) {
                Icon(Icons.Filled.Add, null)
                Spacer(Modifier.width(6.dp))
                Text("Add stream")
            }
}

@Composable
private fun VideoTab(s: AppSettings, controller: com.irlstream.app.StreamController, update: (AppSettings) -> Unit) {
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

private fun keyFilter(v: String) = v.filter { it.isLetterOrDigit() || it == '-' || it == '_' }

@Composable
private fun ExternalCamerasSection(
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

@Composable
private fun DjiSection(s: AppSettings, update: (AppSettings) -> Unit) {
    val context = LocalContext.current
    var found by remember { mutableStateOf<List<DjiFoundDevice>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var scanError by remember { mutableStateOf("") }
    val scanner = remember { DjiScanner(context) { found = it } }
    DisposableEffect(Unit) { onDispose { scanner.stop() } }
    LaunchedEffect(scanning) {
        if (scanning) {
            delay(30_000)
            scanning = false
            if (found.isEmpty()) scanError = "No DJI camera found. Turn the camera on and keep it close."
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) {
            scanning = scanner.start()
            scanError = if (scanning) "" else "Turn on Bluetooth to scan."
        } else {
            scanError = "Bluetooth permission is needed to find the camera."
        }
    }

    Text("DJI cameras (Bluetooth)", style = MaterialTheme.typography.titleMedium)
    Text(
        "Lets this app join each camera to Wi-Fi and start its stream, so you don't need DJI Mimo. " +
            "Works with Osmo Action 2–6, Osmo 360 and Osmo Pocket 3/4. Pair once: the camera asks you to accept. " +
            "Add as many as you like; each gets its own stream key.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(onClick = {
        scanError = ""
        permissionLauncher.launch(BluetoothPermissions.needed)
    }) {
        Text(if (scanning) "Scanning…" else "Scan for DJI cameras")
    }
    if (scanError.isNotEmpty()) Text(scanError, color = MaterialTheme.colorScheme.error)
    for (device in found) {
        val added = s.cameras.any { it.djiAddress == device.address }
        Row(
            modifier = Modifier.fillMaxWidth().clickable(enabled = !added) {
                update(
                    s.copy(
                        rtmpServerEnabled = true,
                        cameras = s.cameras + ExternalCamera(
                            name = device.name,
                            djiAddress = device.address,
                            djiModel = device.model,
                        ),
                    ),
                )
            }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Add, null)
            Spacer(Modifier.width(8.dp))
            Text("${device.name} · ${device.model.label}" + if (added) "  (added)" else "  (tap to add)")
        }
    }
    val djiCameras = s.cameras.filter { it.isDji }
    if (djiCameras.isEmpty()) return

    Text("Wi-Fi the cameras join (your phone's hotspot, or the Wi-Fi the phone is on)", style = MaterialTheme.typography.bodySmall)
    var showPassword by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = s.djiWifiSsid,
            onValueChange = { update(s.copy(djiWifiSsid = it)) },
            label = { Text("Wi-Fi name") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = s.djiWifiPassword,
            onValueChange = { update(s.copy(djiWifiPassword = it)) },
            label = { Text("Wi-Fi password") },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showPassword = !showPassword }) { Text(if (showPassword) "Hide" else "Show") }
            },
            modifier = Modifier.weight(1f),
        )
    }

    val interfaces = LocalAddresses.ipv4()
    ChipRow(
        "Cameras stream to this phone over",
        listOf("") + interfaces.map { it.first },
        s.djiInterface.takeIf { name -> name.isEmpty() || interfaces.any { it.first == name } } ?: "",
        { name ->
            when {
                name.isEmpty() -> "Automatic"
                name == "wlan0" -> "Wi-Fi"
                else -> "Hotspot ($name)"
            }
        },
    ) { update(s.copy(djiInterface = it)) }

    ChipRow("Camera resolution", listOf(720, 1080), s.djiHeight, { "${it}p" }) { update(s.copy(djiHeight = it)) }
    Text(
        "DJI cameras live stream at 30 fps. 60 fps only works when recording on the camera, not for live streaming.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text("Camera bitrate: ${"%.1f".format(s.djiBitrateKbps / 1000f)} Mbps (each camera)")
    Slider(
        value = s.djiBitrateKbps.toFloat(),
        onValueChange = { update(s.copy(djiBitrateKbps = ((it / 500).roundToInt() * 500).coerceIn(1000, 16000))) },
        valueRange = 1000f..16000f,
    )
    if (djiCameras.any { it.djiModel.hasStabilizationSetting }) {
        Column {
            Text("Image stabilization")
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (option in DjiStabilization.entries) {
                    FilterChip(
                        selected = option == s.djiStabilization,
                        onClick = { update(s.copy(djiStabilization = option)) },
                        label = { Text(option.label) },
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> ChipRow(title: String, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Column {
        Text(title)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in options) {
                FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(label(option)) })
            }
        }
    }
}