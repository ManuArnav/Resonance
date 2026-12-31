package com.resonance.app.ui.discover

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.resonance.core.data.matching.TrackMatchingEngine
import com.resonance.core.data.model.ArchiveAudioFile
import com.resonance.core.data.model.ArchiveAudioItem
import com.resonance.core.data.model.ArchiveCollectionFilter
import com.resonance.core.data.model.LocalTrack
import com.resonance.core.data.model.PendingTagMetadata
import com.resonance.core.data.model.PublicRecordingSearchHit
import com.resonance.core.data.model.PublicReleaseSearchHit
import com.resonance.core.data.model.WebArtistProfile
import com.resonance.core.ui.components.ArtworkImage
import com.resonance.core.ui.components.LocalFormatBadge
import com.resonance.core.ui.components.ReleaseTypeBadge
import com.resonance.core.ui.components.TrackRowItem
import com.resonance.core.ui.components.formatDurationMs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DiscoverScreen(
    uiState: DiscoverUiState,
    currentPlayingTrackId: Long?,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onSelectTab: (DiscoverTab) -> Unit,
    onSelectArchiveFilter: (ArchiveCollectionFilter) -> Unit,
    onOpenArtist: (artistKey: String, artistName: String, mbid: String) -> Unit,
    onOpenRelease: (PublicReleaseSearchHit) -> Unit,
    onPlayLocalTrack: (LocalTrack) -> Unit,
    onRequestSeekDownload: (query: String, metadata: PendingTagMetadata) -> Unit,
    onOpenArchiveItem: (ArchiveAudioItem) -> Unit,
    onCloseArchiveItem: () -> Unit,
    onDownloadArchiveFile: (ArchiveAudioFile, ArchiveAudioItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Text("Discover", style = MaterialTheme.typography.headlineMedium)
        Text(
            text = "Open-source MusicBrainz catalog & free Internet Archive audio",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = uiState.query,
                onValueChange = onQueryChange,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                placeholder = { Text("Search any public artist, album, or CC track") },
                singleLine = true,
                shape = RoundedCornerShape(20.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = onSubmitSearch,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.height(54.dp),
            ) {
                Icon(Icons.Rounded.Search, contentDescription = "Search Public Music")
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            DiscoverTab.entries.forEachIndexed { index, tab ->
                ToggleButton(
                    checked = uiState.selectedTab == tab,
                    onCheckedChange = { onSelectTab(tab) },
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        DiscoverTab.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (uiState.selectedTab == DiscoverTab.OPEN_AUDIO) {
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ArchiveCollectionFilter.entries) { filter ->
                    FilterChip(
                        selected = uiState.archiveFilter == filter,
                        onClick = { onSelectArchiveFilter(filter) },
                        label = { Text(filter.label) },
                    )
                }
            }
        }

        if (uiState.isLoading) {
            Spacer(Modifier.height(8.dp))
            LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        uiState.statusMessage?.let { msg ->
            Spacer(Modifier.height(6.dp))
            Text(
                text = msg,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        uiState.errorMessage?.let { err ->
            Spacer(Modifier.height(8.dp))
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        if (uiState.query.trim().isBlank()) {
            DiscoverPromptEmptyState(modifier = Modifier.weight(1f))
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 140.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when (uiState.selectedTab) {
                    DiscoverTab.ARTISTS -> {
                        items(uiState.artists, key = { it.mbid }) { artist ->
                            PublicArtistRow(
                                artist = artist,
                                onClick = {
                                    onOpenArtist(
                                        TrackMatchingEngine.normalizeArtist(artist.name),
                                        artist.name,
                                        artist.mbid,
                                    )
                                },
                            )
                        }
                    }
                    DiscoverTab.RELEASES -> {
                        items(uiState.releases, key = { it.releaseGroupMbid }) { release ->
                            PublicReleaseRow(
                                release = release,
                                onClick = { onOpenRelease(release) },
                            )
                        }
                    }
                    DiscoverTab.SONGS -> {
                        items(uiState.recordings, key = { it.recordingMbid }) { rec ->
                            val local = rec.localTrack
                            val meta = PendingTagMetadata(
                                title = rec.title,
                                artist = rec.artistName,
                                albumArtist = rec.artistName,
                                album = rec.releaseTitle ?: "Single",
                                releaseType = rec.releaseType,
                                mbRecordingId = rec.recordingMbid,
                                mbReleaseGroupId = rec.releaseGroupMbid,
                                mbArtistId = rec.artistMbid.takeIf { it.isNotBlank() },
                            )
                            TrackRowItem(
                                trackNumberLabel = null,
                                title = rec.title,
                                subtitle = listOfNotNull(
                                    rec.artistName,
                                    rec.releaseTitle,
                                    if (local == null) "Not on device" else null,
                                ).joinToString(" • "),
                                durationText = formatDurationMs(local?.durationMs ?: rec.durationMs),
                                isOwnedLocally = local != null,
                                isCurrentlyPlaying = local != null && local.id == currentPlayingTrackId,
                                formatLabel = local?.formatLabel,
                                artworkLocalPath = local?.artworkPath,
                                artworkRemoteUrl = rec.releaseGroupMbid?.let {
                                    "https://coverartarchive.org/release-group/$it/front-250"
                                },
                                onClick = {
                                    if (local != null) {
                                        onPlayLocalTrack(local)
                                    } else {
                                        onRequestSeekDownload("${rec.artistName} ${rec.title}", meta)
                                    }
                                },
                                onDownloadClick = {
                                    onRequestSeekDownload("${rec.artistName} ${rec.title}", meta)
                                },
                            )
                        }
                    }
                    DiscoverTab.OPEN_AUDIO -> {
                        items(uiState.archiveItems, key = { it.identifier }) { item ->
                            ArchiveItemRow(
                                item = item,
                                onClick = { onOpenArchiveItem(item) },
                            )
                        }
                    }
                }
            }
        }
    }

    val selectedItem = uiState.selectedArchiveItem
    if (selectedItem != null) {
        ModalBottomSheet(
            onDismissRequest = onCloseArchiveItem,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Text(
                    text = selectedItem.title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        append(selectedItem.creator)
                        selectedItem.year?.let { append(" • $it") }
                        append(" • archive.org")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                if (uiState.isLoadingArchiveFiles) {
                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(uiState.archiveItemFiles, key = { it.downloadUrl }) { file ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.trackTitle ?: file.fileName,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        LocalFormatBadge(formatLabel = file.formatLabel)
                                        Text(
                                            text = "%.1f MB".format(file.sizeBytes / (1024.0 * 1024.0)),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onDownloadArchiveFile(file, selectedItem) },
                                ) {
                                    Icon(
                                        Icons.Rounded.Download,
                                        contentDescription = "Download to Local Library",
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PublicArtistRow(
    artist: WebArtistProfile,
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
        Surface(
            modifier = Modifier.size(52.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Person,
                    contentDescription = artist.name,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val details = listOfNotNull(
                artist.disambiguation,
                artist.country,
                listOfNotNull(artist.beginYear, artist.endYear).joinToString("–").takeIf { it.isNotBlank() },
            ).joinToString(" • ")
            if (details.isNotBlank()) {
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PublicReleaseRow(
    release: PublicReleaseSearchHit,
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
        ArtworkImage(
            localPath = null,
            remoteUrl = release.coverArtUrl,
            contentDescription = release.title,
            modifier = Modifier.size(60.dp),
            cornerRadius = 14.dp,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = release.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = release.artistName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ReleaseTypeBadge(releaseType = release.releaseType)
                release.firstReleaseDate?.take(4)?.let { year ->
                    Text(
                        text = year,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (release.ownedTrackCount > 0) {
                    Text(
                        text = "• ${release.ownedTrackCount} on device",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ArchiveItemRow(
    item: ArchiveAudioItem,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(48.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        append(item.creator)
                        item.year?.let { append(" • $it") }
                        item.collection?.let { append(" • $it") }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.Rounded.Album, contentDescription = "View Files", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun DiscoverPromptEmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.Explore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text("Explore Public Music", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Search any artist, album, EP, or song on MusicBrainz, or download free Creative Commons & public-domain tracks from Internet Archive.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
    }
}
