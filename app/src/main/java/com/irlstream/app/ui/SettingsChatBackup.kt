package com.irlstream.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight

@Composable
internal fun BackupTab(s: AppSettings, update: (AppSettings) -> Unit) {
    val context = LocalContext.current
    var result by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        result = runCatching { com.irlstream.app.SettingsBackup.export(context, s, uri) }
            .fold({ "Exported without stream keys and passwords." }, { "Export failed: ${it.message}" })
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val imported = runCatching { com.irlstream.app.SettingsBackup.import(context, uri, s) }.getOrNull()
        result = if (imported != null) {
            update(imported)
            "Imported. Check keys and passwords, then tap Save. Sign in with Twitch again in the Chat tab."
        } else {
            "That file is not an IRL Stream backup."
        }
    }
    Text("Backup", style = MaterialTheme.typography.titleMedium)
    Text(
        "Saves what you set up into one file: stream profiles, cameras, scenes with their images, video and DJI " +
            "settings.\n\nStream keys and Wi-Fi passwords are not saved. Neither are the secret parts of " +
            "addresses (including browser source links) or the Twitch sign-in. Importing keeps the ones already on " +
            "this phone; on a new phone, enter them again.",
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
internal fun ChatTab(s: AppSettings, controller: com.irlstream.app.StreamController, update: (AppSettings) -> Unit) {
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
