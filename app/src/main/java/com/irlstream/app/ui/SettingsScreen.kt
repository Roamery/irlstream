package com.irlstream.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.foundation.background
import com.irlstream.app.ExternalCamera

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
internal fun <T> ChipRow(title: String, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Column {
        Text(title)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in options) {
                FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(label(option)) })
            }
        }
    }
}
