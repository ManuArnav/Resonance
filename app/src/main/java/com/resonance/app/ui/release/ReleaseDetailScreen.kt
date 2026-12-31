package com.resonance.app.ui.release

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DiscFull
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resonance.core.data.model.LocalTrack
import com.resonance.core.data.model.PendingTagMetadata
import com.resonance.core.data.model.ReleaseType
import com.resonance.core.data.model.WebReleaseHierarchy
import com.resonance.core.data.model.WebTrackSlot
import com.resonance.core.data.repository.MusicRepository
import com.resonance.core.player.PlayerController
import com.resonance.core.ui.components.ArtworkImage
import com.resonance.core.ui.components.ReleaseTypeBadge
import com.resonance.core.ui.components.TrackRowItem
import com.resonance.core.ui.components.formatDurationMs
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ReleaseDetailUiState(
    val releaseGroupMbid: String = "",
    val isLoading: Boolean = false,
    val hierarchy: WebReleaseHierarchy? = null,
    val errorMessage: String? = null,
)

@HiltViewModel
class ReleaseDetailViewModel @Inject constructor(
    private val repository: MusicRepository,
    private val playerController: PlayerController,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ReleaseDetailUiState())
    val uiState: StateFlow<ReleaseDetailUiState> = _uiState.asStateFlow()

    fun loadRelease(
        releaseGroupMbid: String,
        artistMbid: String,
        artistName: String,
        releaseType: ReleaseType,
        forceRefresh: Boolean = false,
    ) {
        if (!forceRefresh &&
            _uiState.value.releaseGroupMbid == releaseGroupMbid &&
            _uiState.value.hierarchy != null
        ) {
            return
        }
        _uiState.update { it.copy(releaseGroupMbid = releaseGroupMbid, isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            val hierarchy = runCatching {
                repository.getReleaseHierarchy(
                    releaseGroupMbid = releaseGroupMbid,
                    artistMbid = artistMbid,
                    artistName = artistName,
                    releaseType = releaseType,
                    forceRefresh = forceRefresh,
                )
            }.getOrNull()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    hierarchy = hierarchy,
                    errorMessage = if (hierarchy == null) "Could not fetch album hierarchy." else null,
                )
            }
        }
    }

    fun playOwnedFromSlot(slot: WebTrackSlot) {
        val clicked = slot.localTrack ?: return
        val ownedTracks = _uiState.value.hierarchy?.mediums
            ?.flatMap { it.tracks }
            ?.mapNotNull { it.localTrack }
            .orEmpty()
        val index = ownedTracks.indexOfFirst { it.id == clicked.id }.coerceAtLeast(0)
        playerController.playQueue(ownedTracks.ifEmpty { listOf(clicked) }, index)
    }

    fun playAllOwned() {
        val ownedTracks = _uiState.value.hierarchy?.mediums
            ?.flatMap { it.tracks }
            ?.mapNotNull { it.localTrack }
            .orEmpty()
        if (ownedTracks.isNotEmpty()) {
            playerController.playQueue(ownedTracks, 0)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReleaseDetailScreen(
    releaseGroupMbid: String,
    artistMbid: String,
    artistName: String,
    releaseTitle: String,
    releaseType: ReleaseType,
    currentPlayingTrackId: Long?,
    viewModel: ReleaseDetailViewModel,
    uiState: ReleaseDetailUiState,
    onBack: () -> Unit,
    onRequestSeekDownload: (query: String, metadata: PendingTagMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(releaseGroupMbid) {
        viewModel.loadRelease(releaseGroupMbid, artistMbid, artistName, releaseType)
    }

    val hierarchy = uiState.hierarchy
    val localCover = hierarchy?.mediums
        ?.flatMap { it.tracks }
        ?.mapNotNull { it.localTrack?.artworkPath }
        ?.firstOrNull()

    val totalSlots = hierarchy?.mediums?.sumOf { it.tracks.size } ?: 0
    val ownedCount = hierarchy?.mediums?.sumOf { m -> m.tracks.count { it.localTrack != null } } ?: 0
    val missingSlots = hierarchy?.mediums?.flatMap { it.tracks }?.filter { it.localTrack == null }.orEmpty()

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 140.dp),
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
                IconButton(
                    onClick = {
                        viewModel.loadRelease(
                            releaseGroupMbid = releaseGroupMbid,
                            artistMbid = artistMbid,
                            artistName = artistName,
                            releaseType = releaseType,
                            forceRefresh = true,
                        )
                    },
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                }
            }
        }

        if (uiState.isLoading) {
            item {
                LinearWavyProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                )
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ArtworkImage(
                    localPath = localCover,
                    remoteUrl = hierarchy?.coverArtUrl,
                    contentDescription = releaseTitle,
                    modifier = Modifier.size(200.dp),
                    cornerRadius = 24.dp,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = hierarchy?.title ?: releaseTitle,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = hierarchy?.artistName ?: artistName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReleaseTypeBadge(releaseType = hierarchy?.releaseType ?: releaseType)
                    val info = listOfNotNull(
                        hierarchy?.date?.take(4),
                        hierarchy?.label,
                        if (totalSlots > 0) "$ownedCount/$totalSlots on device" else null,
                    ).joinToString(" • ")
                    if (info.isNotBlank()) {
                        Text(
                            text = info,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = { viewModel.playAllOwned() },
                        enabled = ownedCount > 0,
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Play Local ($ownedCount)")
                    }
                    if (missingSlots.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = {
                                val h = hierarchy ?: return@FilledTonalButton
                                val firstMissing = missingSlots.first()
                                onRequestSeekDownload(
                                    "${h.artistName} ${h.title}",
                                    PendingTagMetadata(
                                        title = firstMissing.title,
                                        artist = firstMissing.artistCredits,
                                        albumArtist = h.artistName,
                                        album = h.title,
                                        discNumber = firstMissing.discNumber,
                                        trackNumber = firstMissing.position,
                                        year = h.date?.take(4),
                                        releaseType = h.releaseType,
                                        mbRecordingId = firstMissing.recordingMbid,
                                        mbTrackId = firstMissing.trackMbid,
                                        mbReleaseId = h.releaseMbid,
                                        mbReleaseGroupId = h.releaseGroupMbid,
                                        mbArtistId = h.artistMbid,
                                        coverArtUrl = h.coverArtUrl,
                                    ),
                                )
                            },
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Find Missing (${missingSlots.size})")
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }

        uiState.errorMessage?.let { err ->
            item {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        hierarchy?.mediums?.forEach { medium ->
            val showMediumHeader = hierarchy.mediums.size > 1 || !medium.title.isNullOrBlank()
            if (showMediumHeader) {
                item(key = "medium_${medium.position}") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DiscFull,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            val label = buildString {
                                append("Disc ${medium.position}")
                                medium.format?.let { append(" • $it") }
                                medium.title?.let { append(" — $it") }
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            )
                        }
                    }
                }
            }

            items(medium.tracks, key = { "${medium.position}_${it.position}_${it.recordingMbid}" }) { slot ->
                val local = slot.localTrack
                val meta = PendingTagMetadata(
                    title = slot.title,
                    artist = slot.artistCredits,
                    albumArtist = hierarchy.artistName,
                    album = hierarchy.title,
                    discNumber = slot.discNumber,
                    trackNumber = slot.position,
                    year = hierarchy.date?.take(4),
                    releaseType = hierarchy.releaseType,
                    mbRecordingId = slot.recordingMbid,
                    mbTrackId = slot.trackMbid,
                    mbReleaseId = hierarchy.releaseMbid,
                    mbReleaseGroupId = hierarchy.releaseGroupMbid,
                    mbArtistId = hierarchy.artistMbid,
                    coverArtUrl = hierarchy.coverArtUrl,
                )
                TrackRowItem(
                    trackNumberLabel = slot.numberLabel,
                    title = slot.title,
                    subtitle = if (local != null) slot.artistCredits else "${slot.artistCredits} • Not on device",
                    durationText = formatDurationMs(local?.durationMs ?: slot.durationMs),
                    isOwnedLocally = local != null,
                    isCurrentlyPlaying = local != null && local.id == currentPlayingTrackId,
                    formatLabel = local?.formatLabel,
                    artworkLocalPath = local?.artworkPath,
                    artworkRemoteUrl = hierarchy.coverArtUrl,
                    onClick = {
                        if (local != null) {
                            viewModel.playOwnedFromSlot(slot)
                        } else {
                            onRequestSeekDownload("${hierarchy.artistName} ${slot.title}", meta)
                        }
                    },
                    onDownloadClick = {
                        onRequestSeekDownload("${hierarchy.artistName} ${slot.title}", meta)
                    },
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }
    }
}
