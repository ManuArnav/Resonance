package com.resonance.app.ui.settings

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resonance.core.data.model.PreferredAudioFormat
import com.resonance.core.data.model.SoulseekMode
import com.resonance.core.data.model.ThemePreference
import com.resonance.core.data.prefs.UserPreferences
import com.resonance.core.data.prefs.UserPreferencesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val preferencesRepository: UserPreferencesRepository,
) : ViewModel() {

    val preferences: StateFlow<UserPreferences> = preferencesRepository.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserPreferences())

    fun update(transform: (UserPreferences) -> UserPreferences) {
        viewModelScope.launch {
            preferencesRepository.update(transform)
        }
    }

    fun setDownloadFolderUri(uri: Uri) {
        update { it.copy(downloadTreeUri = uri.toString()) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsAndCreditsScreen(
    prefs: UserPreferences,
    onUpdate: ((UserPreferences) -> UserPreferences) -> Unit,
    onPickDownloadFolder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
        }

        item {
            SettingsCard("Soulseek Backend") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SoulseekMode.entries.forEach { mode ->
                        FilterChip(
                            selected = prefs.soulseekMode == mode,
                            onClick = { onUpdate { it.copy(soulseekMode = mode) } },
                            label = {
                                Text(if (mode == SoulseekMode.SLSKD) "slskd Server" else "Native P2P")
                            },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (prefs.soulseekMode == SoulseekMode.SLSKD) {
                    OutlinedTextField(
                        value = prefs.slskdBaseUrl,
                        onValueChange = { v -> onUpdate { it.copy(slskdBaseUrl = v) } },
                        label = { Text("slskd Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = prefs.slskdApiKey,
                        onValueChange = { v -> onUpdate { it.copy(slskdApiKey = v) } },
                        label = { Text("slskd X-API-Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = prefs.soulseekUsername,
                        onValueChange = { v -> onUpdate { it.copy(soulseekUsername = v) } },
                        label = { Text("Soulseek Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = prefs.soulseekPassword,
                        onValueChange = { v -> onUpdate { it.copy(soulseekPassword = v) } },
                        label = { Text("Soulseek Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    ToggleRow(
                        title = "Share local library with peers",
                        subtitle = "Some Soulseek peers block users who share 0 files.",
                        checked = prefs.shareEnabled,
                        onCheckedChange = { checked -> onUpdate { it.copy(shareEnabled = checked) } },
                    )
                }
            }
        }

        item {
            SettingsCard("Downloads & Tagging") {
                Text("Preferred Quality", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PreferredAudioFormat.entries.forEach { fmt ->
                        FilterChip(
                            selected = prefs.preferredFormat == fmt,
                            onClick = { onUpdate { it.copy(preferredFormat = fmt) } },
                            label = { Text(fmt.name.replace('_', ' ')) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                ToggleRow(
                    title = "Auto-tag newly downloaded files",
                    subtitle = "Embeds MusicBrainz tags & cover art into new downloads. Existing files are never altered without confirmation.",
                    checked = prefs.autoEmbedTagsOnDownload,
                    onCheckedChange = { checked -> onUpdate { it.copy(autoEmbedTagsOnDownload = checked) } },
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onPickDownloadFolder) {
                    Text(if (prefs.downloadTreeUri == null) "Choose Download Folder (SAF)" else "Change Download Folder")
                }
            }
        }

        item {
            SettingsCard("Appearance (Material 3 Expressive)") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemePreference.entries.forEach { theme ->
                        FilterChip(
                            selected = prefs.themePreference == theme,
                            onClick = { onUpdate { it.copy(themePreference = theme) } },
                            label = { Text(theme.name.lowercase().replaceFirstChar { it.uppercase() }) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                ToggleRow(
                    title = "Dynamic Color",
                    subtitle = "Use Android wallpaper & album art accent tinting",
                    checked = prefs.useDynamicColor,
                    onCheckedChange = { checked -> onUpdate { it.copy(useDynamicColor = checked) } },
                )
            }
        }

        item {
            SettingsCard("API Identification & Rate-Limit Contact") {
                OutlinedTextField(
                    value = prefs.contactEmail,
                    onValueChange = { v -> onUpdate { it.copy(contactEmail = v) } },
                    label = { Text("User-Agent Contact Email (MusicBrainz / Wikimedia)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item {
            SettingsCard("Credits, Data Sources & Licenses") {
                val credits = listOf(
                    "MusicBrainz (MetaBrainz Foundation)" to "Global artist, release-group, recording search & multi-disc hierarchies — CC0 Open Data (1 req/s queued).",
                    "Internet Archive Open Audio & Cover Art Archive" to "Free Creative Commons / public-domain audio collections (netlabels, opensource_audio, etree, 78rpm) and release artwork hosting.",
                    "Wikipedia & Wikidata / Wikimedia Commons" to "Artist biographies (CC BY-SA 4.0) & artist portraits (open licenses).",
                    "Deezer Public API & Apple iTunes Search API" to "Keyless artist portrait & album cover fallbacks (iTunes queued at 1 req/3s).",
                    "TagLib (io.github.kyant0:taglib)" to "Audio tag & embedded picture support for MP3, FLAC, M4A, and Opus (LGPL / MPL).",
                    "AndroidX Media3 & Jetpack Compose M3 Expressive" to "Local-only ExoPlayer playback & Expressive UI.",
                    "Nicotine+ / slskd / Soulseek Protocol Docs" to "Open P2P protocol reference for browse & download.",
                )
                credits.forEach { (title, desc) ->
                    Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                    Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
