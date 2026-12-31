package com.resonance.app.ui.seek

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.resonance.core.data.model.DownloadStatus
import com.resonance.core.data.model.SeekConnectionState
import com.resonance.core.data.model.SeekDownloadTask
import com.resonance.core.data.model.SeekSearchResult
import com.resonance.core.ui.components.LocalFormatBadge

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SeekScreen(
    uiState: SeekUiState,
    downloads: List<SeekDownloadTask>,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onConnect: () -> Unit,
    onSelectFilter: (SeekFilter) -> Unit,
    onBrowseUser: (String) -> Unit,
    onCloseUserBrowser: () -> Unit,
    onDownloadResult: (SeekSearchResult) -> Unit,
    onDownloadBrowsedFile: (String, com.resonance.core.data.model.RemoteShareEntry) -> Unit,
    onResumeDownload: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val filteredResults = remember(uiState.searchResults, uiState.selectedFilter) {
        uiState.searchResults.filter { res ->
            when (uiState.selectedFilter) {
                SeekFilter.ALL -> true
                SeekFilter.FLAC -> res.extension.equals("flac", ignoreCase = true)
                SeekFilter.FREE_SLOT -> res.hasFreeSlot
            }
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Soulseek", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        text = "Browse peer folders & download to local library (no streaming)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(onClick = onConnect) {
                    val connected = uiState.connectionState is SeekConnectionState.Connected
                    Icon(
                        imageVector = if (connected) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when (val c = uiState.connectionState) {
                            is SeekConnectionState.Connected -> "Connected"
                            SeekConnectionState.Connecting -> "Connecting..."
                            is SeekConnectionState.Error -> "Reconnect"
                            SeekConnectionState.Disconnected -> "Connect"
                        }
                    )
                }
            }
        }

        if (uiState.connectionState is SeekConnectionState.Error) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(
                        text = uiState.connectionState.message,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = uiState.query,
                    onValueChange = onQueryChange,
                    placeholder = { Text("Artist, album, or track...") },
                    singleLine = true,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onSearch,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.height(54.dp),
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = "Search")
                }
            }
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SeekFilter.entries) { filter ->
                    FilterChip(
                        selected = uiState.selectedFilter == filter,
                        onClick = { onSelectFilter(filter) },
                        label = { Text(filter.label) },
                    )
                }
            }
        }

        if (uiState.isSearching) {
            item {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        uiState.statusMessage?.let { msg ->
            item {
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        if (downloads.isNotEmpty()) {
            item {
                Text(
                    text = "Downloads (${downloads.size})",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            items(downloads, key = { it.taskId }) { task ->
                DownloadTaskCard(
                    task = task,
                    onResume = { onResumeDownload(task.taskId) },
                    onCancel = { onCancelDownload(task.taskId) },
                )
            }
        }

        if (filteredResults.isNotEmpty()) {
            item {
                Text(
                    text = "Ranked Results (${filteredResults.size})",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            items(filteredResults, key = { it.id }) { result ->
                SearchResultCard(
                    result = result,
                    onBrowseUser = { onBrowseUser(result.username) },
                    onDownload = { onDownloadResult(result) },
                )
            }
        }
    }

    if (uiState.browsingUsername != null) {
        ModalBottomSheet(
            onDismissRequest = onCloseUserBrowser,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Shared folders • ${uiState.browsingUsername}",
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(8.dp))
                if (uiState.isBrowsingUser) {
                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(uiState.browsedDirectories, key = { it.path }) { dir ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = dir.name,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                )
                                Spacer(Modifier.height(6.dp))
                                dir.children.forEach { file ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = file.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${formatFileSize(file.sizeBytes)}${file.bitrateKbps?.let { " • ${it}kbps" }.orEmpty()}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                onDownloadBrowsedFile(uiState.browsingUsername, file)
                                            },
                                        ) {
                                            Icon(Icons.Rounded.Download, contentDescription = "Download")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DownloadTaskCard(
    task: SeekDownloadTask,
    onResume: () -> Unit,
    onCancel: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = buildString {
                            append("${task.username} • ${task.status.name}")
                            task.queuePosition?.let { append(" (Queue #$it)") }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (task.status == DownloadStatus.FAILED || task.status == DownloadStatus.PAUSED) {
                    IconButton(onClick = onResume) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Resume")
                    }
                }
                if (task.status != DownloadStatus.COMPLETED && task.status != DownloadStatus.CANCELLED) {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Rounded.Cancel, contentDescription = "Cancel")
                    }
                }
            }
            if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.CONNECTING) {
                Spacer(Modifier.height(8.dp))
                LinearWavyProgressIndicator(
                    progress = { task.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            task.errorMessage?.let { err ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun SearchResultCard(
    result: SeekSearchResult,
    onBrowseUser: () -> Unit,
    onDownload: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = result.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val fmt = buildString {
                        append(result.extension.uppercase())
                        result.bitrateKbps?.let { append(" ${it}k") }
                    }
                    LocalFormatBadge(formatLabel = fmt)
                    Text(
                        text = "${formatFileSize(result.fileSizeBytes)} • ${result.username}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (result.hasFreeSlot) "Free slot available" else "Queue: ${result.queueLength}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (result.hasFreeSlot) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onBrowseUser) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = "Browse User Folders")
            }
            IconButton(onClick = onDownload) {
                Icon(
                    Icons.Rounded.Download,
                    contentDescription = "Download",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return "%.1f MB".format(mb)
}
