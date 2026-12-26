package com.irlstream.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.irlstream.app.AppSettings
import com.irlstream.app.StreamProfile

@Composable
internal fun StreamsTab(s: AppSettings, update: (AppSettings) -> Unit) {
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
