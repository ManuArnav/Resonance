package com.resonance.app.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.resonance.core.data.model.LocalAlbumSummary
import com.resonance.core.data.model.LocalArtistSummary
import com.resonance.core.ui.components.ArtworkImage
import com.resonance.core.ui.components.TrackRowItem
import com.resonance.core.ui.components.formatDurationMs

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LibraryScreen(
    uiState: LibraryUiState,
    currentPlayingTrackId: Long?,
    hasAudioPermission: Boolean,
    onRequestPermission: () -> Unit,
    onPickSafFolder: () -> Unit,
    onSelectTab: (LibraryTab) -> Unit,
    onSelectSort: (LibrarySort) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onRescan: () -> Unit,
    onPlayTrack: (com.resonance.core.data.model.LocalTrack) -> Unit,
    onOpenAlbum: (LocalAlbumSummary) -> Unit,
    onOpenArtist: (LocalArtistSummary) -> Unit,
    onSearchPublicCatalog: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = "Resonance",
                    style = MaterialTheme.typography.headlineMedium,
                )
                Text(
                    text = "${uiState.tracks.size} local tracks • Priority Device Library",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row {
                IconButton(onClick = onPickSafFolder) {
                    Icon(Icons.Rounded.CreateNewFolder, contentDescription = "Add Music Folder")
                }
                IconButton(onClick = onRescan) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Rescan Local Library")
                }
                Box {
                    IconButton(onClick = { sortMenuExpanded = true }) {
                        Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = "Sort")
                    }
                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { sortMenuExpanded = false },
                    ) {
                        LibrarySort.entries.forEach { sort ->
                            DropdownMenuItem(
                                text = { Text(sort.label) },
                                onClick = {
                                    onSelectSort(sort)
                                    sortMenuExpanded = false
                                },
                            )
                        }
                    }
                }
            }
        }

        if (uiState.scanStatus.isScanning) {
            Spacer(Modifier.height(8.dp))
            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                text = "Scanning local audio (${uiState.scanStatus.scannedCount} found)...",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        if (!hasAudioPermission) {
            Spacer(Modifier.height(12.dp))
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                ),
                shape = RoundedCornerShape(24.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Grant audio permission",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Required to scan your device songs, albums, and embedded artwork offline.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Button(onClick = onRequestPermission) {
                        Text("Allow")
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = uiState.searchQuery,
            onValueChange = onSearchQueryChange,
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            placeholder = { Text("Search local songs, albums, artists") },
            singleLine = true,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            LibraryTab.entries.forEachIndexed { index, tab ->
                ToggleButton(
                    checked = uiState.selectedTab == tab,
                    onCheckedChange = { onSelectTab(tab) },
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        LibraryTab.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(tab.label, maxLines = 1)
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        if (uiState.searchQuery.isNotBlank()) {
            FilledTonalButton(
                onClick = { onSearchPublicCatalog(uiState.searchQuery) },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Icon(Icons.Rounded.Explore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Search \"${uiState.searchQuery.trim()}\" in Public Catalog",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (uiState.tracks.isEmpty() && !uiState.scanStatus.isScanning) {
            EmptyLibraryState(
                onPickSafFolder = onPickSafFolder,
                onRescan = onRescan,
                modifier = Modifier.weight(1f),
            )
        } else {
            when (uiState.selectedTab) {
                LibraryTab.SONGS -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(bottom = 140.dp),
                    ) {
                        items(uiState.tracks, key = { it.id }) { track ->
                            TrackRowItem(
                                trackNumberLabel = null,
                                title = track.title,
                                subtitle = "${track.artist} • ${track.album}",
                                durationText = formatDurationMs(track.durationMs),
                                isOwnedLocally = true,
                                isCurrentlyPlaying = track.id == currentPlayingTrackId,
                                formatLabel = track.formatLabel,
                                artworkLocalPath = track.artworkPath,
                                artworkRemoteUrl = null,
                                onClick = { onPlayTrack(track) },
                            )
                        }
                    }
                }

                LibraryTab.ALBUMS -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 152.dp),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(bottom = 140.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(uiState.albums, key = { it.albumKey }) { album ->
                            AlbumGridCard(album = album, onClick = { onOpenAlbum(album) })
                        }
                    }
                }

                LibraryTab.ARTISTS -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(bottom = 140.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(uiState.artists, key = { it.artistKey }) { artist ->
                            ArtistRowCard(artist = artist, onClick = { onOpenArtist(artist) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumGridCard(
    album: LocalAlbumSummary,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            ArtworkImage(
                localPath = album.coverPath,
                remoteUrl = null,
                contentDescription = album.title,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
                cornerRadius = 16.dp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = album.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = buildString {
                    append(album.artistName)
                    album.year?.let { append(" • $it") }
                    append(" • ${album.trackCount} trk")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ArtistRowCard(
    artist: LocalArtistSummary,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (!artist.fallbackCoverPath.isNullOrBlank() || !artist.portraitUrl.isNullOrBlank()) {
            ArtworkImage(
                localPath = artist.fallbackCoverPath,
                remoteUrl = artist.portraitUrl,
                contentDescription = artist.name,
                modifier = Modifier.size(54.dp),
                cornerRadius = 27.dp,
            )
        } else {
            Surface(
                modifier = Modifier.size(54.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = artist.name,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${artist.albumCount} albums • ${artist.trackCount} local tracks",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EmptyLibraryState(
    onPickSafFolder: () -> Unit,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.LibraryMusic,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "No local audio found yet",
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Add a music folder or rescan MediaStore to index your MP3, FLAC, M4A, and Opus files.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onPickSafFolder) {
                Text("Add Folder")
            }
            FilledTonalButton(onClick = onRescan) {
                Text("Rescan")
            }
        }
    }
}
