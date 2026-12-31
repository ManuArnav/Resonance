package com.resonance.app.ui.artist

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resonance.core.data.model.LocalTrack
import com.resonance.core.data.model.ReleaseType
import com.resonance.core.data.model.WebArtistProfile
import com.resonance.core.data.model.WebReleaseGroup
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

enum class DiscographyFilter(val label: String) {
    ALL("All"),
    ALBUMS("Albums"),
    EPS("EPs"),
    SINGLES("Singles"),
    COMPILATIONS("Compilations & Live"),
}

data class ArtistDetailUiState(
    val artistKey: String = "",
    val artistDisplayName: String = "",
    val isLoading: Boolean = false,
    val profile: WebArtistProfile? = null,
    val releaseGroups: List<WebReleaseGroup> = emptyList(),
    val localTracks: List<LocalTrack> = emptyList(),
    val selectedFilter: DiscographyFilter = DiscographyFilter.ALL,
    val fixDialogOpen: Boolean = false,
    val fixSearchQuery: String = "",
    val fixCandidates: List<WebArtistProfile> = emptyList(),
    val isSearchingCandidates: Boolean = false,
    val bioExpanded: Boolean = false,
    val errorMessage: String? = null,
)

@HiltViewModel
class ArtistDetailViewModel @Inject constructor(
    private val repository: MusicRepository,
    private val playerController: PlayerController,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ArtistDetailUiState())
    val uiState: StateFlow<ArtistDetailUiState> = _uiState.asStateFlow()

    fun loadArtist(artistKey: String, artistName: String, knownMbid: String?) {
        if (_uiState.value.artistKey == artistKey && _uiState.value.profile != null) return
        _uiState.update {
            it.copy(
                artistKey = artistKey,
                artistDisplayName = artistName,
                isLoading = true,
                errorMessage = null,
            )
        }
        viewModelScope.launch {
            val mbid = knownMbid?.takeIf { it.isNotBlank() }
                ?: repository.resolveArtistMbid(artistKey, artistName)
            if (mbid == null) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "No MusicBrainz artist match found. Tap Fix Match to search manually.",
                    )
                }
                return@launch
            }
            fetchDiscography(mbid, forceRefresh = false)
        }
    }

    fun refresh() {
        val mbid = _uiState.value.profile?.mbid
        if (mbid != null) {
            viewModelScope.launch { fetchDiscography(mbid, forceRefresh = true) }
        } else {
            loadArtist(_uiState.value.artistKey, _uiState.value.artistDisplayName, null)
        }
    }

    private suspend fun fetchDiscography(mbid: String, forceRefresh: Boolean) {
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        val result = runCatching {
            repository.getArtistDiscography(mbid, forceRefresh)
        }.getOrNull()
        _uiState.update {
            it.copy(
                isLoading = false,
                profile = result?.profile ?: it.profile,
                releaseGroups = result?.releaseGroups ?: emptyList(),
                localTracks = result?.localTracks ?: emptyList(),
                errorMessage = if (result == null) "Could not load artist discography." else null,
            )
        }
    }

    fun selectFilter(filter: DiscographyFilter) {
        _uiState.update { it.copy(selectedFilter = filter) }
    }

    fun toggleBioExpanded() {
        _uiState.update { it.copy(bioExpanded = !it.bioExpanded) }
    }

    fun openFixMatchDialog() {
        val currentName = _uiState.value.artistDisplayName
        _uiState.update {
            it.copy(
                fixDialogOpen = true,
                fixSearchQuery = currentName,
                fixCandidates = emptyList(),
            )
        }
        searchFixCandidates(currentName)
    }

    fun dismissFixMatchDialog() {
        _uiState.update { it.copy(fixDialogOpen = false) }
    }

    fun updateFixSearchQuery(query: String) {
        _uiState.update { it.copy(fixSearchQuery = query) }
    }

    fun searchFixCandidates(query: String = _uiState.value.fixSearchQuery) {
        viewModelScope.launch {
            _uiState.update { it.copy(isSearchingCandidates = true) }
            val candidates = repository.searchArtistCandidates(query)
            _uiState.update {
                it.copy(
                    isSearchingCandidates = false,
                    fixCandidates = candidates,
                )
            }
        }
    }

    fun applyArtistOverride(candidate: WebArtistProfile) {
        val key = _uiState.value.artistKey
        val name = _uiState.value.artistDisplayName.ifBlank { candidate.name }
        _uiState.update { it.copy(fixDialogOpen = false, isLoading = true) }
        viewModelScope.launch {
            repository.overrideArtistMatch(key, name, candidate.mbid)
            fetchDiscography(candidate.mbid, forceRefresh = true)
        }
    }

    fun playLocalTrack(track: LocalTrack) {
        val list = _uiState.value.localTracks
        val index = list.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        playerController.playQueue(list.ifEmpty { listOf(track) }, index)
    }

    fun playAllLocal() {
        val list = _uiState.value.localTracks
        if (list.isNotEmpty()) {
            playerController.playQueue(list, 0)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ArtistDetailScreen(
    artistKey: String,
    artistName: String,
    knownMbid: String?,
    currentPlayingTrackId: Long?,
    viewModel: ArtistDetailViewModel,
    uiState: ArtistDetailUiState,
    onBack: () -> Unit,
    onOpenRelease: (WebReleaseGroup, String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(artistKey, knownMbid) {
        viewModel.loadArtist(artistKey, artistName, knownMbid)
    }

    val filteredGroups = remember(uiState.releaseGroups, uiState.selectedFilter) {
        uiState.releaseGroups.filter { rg ->
            when (uiState.selectedFilter) {
                DiscographyFilter.ALL -> true
                DiscographyFilter.ALBUMS -> rg.releaseType == ReleaseType.ALBUM
                DiscographyFilter.EPS -> rg.releaseType == ReleaseType.EP
                DiscographyFilter.SINGLES -> rg.releaseType == ReleaseType.SINGLE
                DiscographyFilter.COMPILATIONS ->
                    rg.releaseType == ReleaseType.COMPILATION || rg.releaseType == ReleaseType.LIVE
            }
        }
    }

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
                Row {
                    TextButton(onClick = { viewModel.openFixMatchDialog() }) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Fix Match")
                    }
                    IconButton(onClick = { viewModel.refresh() }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                    }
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
            val profile = uiState.profile
            val localFallbackCover = uiState.localTracks.firstNotNullOfOrNull { it.artworkPath }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    ArtworkImage(
                        localPath = localFallbackCover,
                        remoteUrl = profile?.portraitUrl,
                        contentDescription = profile?.name ?: artistName,
                        modifier = Modifier.size(88.dp),
                        cornerRadius = 44.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profile?.name ?: artistName,
                            style = MaterialTheme.typography.headlineMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val metaLine = buildList {
                            profile?.country?.let { add(it) }
                            val years = listOfNotNull(profile?.beginYear, profile?.endYear).joinToString("–")
                            if (years.isNotBlank()) add(years)
                            add("${uiState.localTracks.size} local tracks")
                        }.joinToString(" • ")
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (profile?.genres?.isNotEmpty() == true) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = profile.genres.joinToString(" · "),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (!profile?.bioSummary.isNullOrBlank()) {
                    Spacer(Modifier.height(14.dp))
                    Surface(
                        onClick = { viewModel.toggleBioExpanded() },
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = profile?.bioSummary.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = if (uiState.bioExpanded) 20 else 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            profile?.bioSource?.let { src ->
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Source: $src",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (uiState.localTracks.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = { viewModel.playAllLocal() },
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Play Local (${uiState.localTracks.size})")
                    }
                }

                uiState.errorMessage?.let { err ->
                    Spacer(Modifier.height(12.dp))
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
            }
        }

        if (uiState.localTracks.isNotEmpty()) {
            item {
                Text(
                    text = "On Your Device",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
            items(uiState.localTracks.take(5), key = { "local_${it.id}" }) { track ->
                TrackRowItem(
                    trackNumberLabel = null,
                    title = track.title,
                    subtitle = track.album,
                    durationText = formatDurationMs(track.durationMs),
                    isOwnedLocally = true,
                    isCurrentlyPlaying = track.id == currentPlayingTrackId,
                    formatLabel = track.formatLabel,
                    artworkLocalPath = track.artworkPath,
                    artworkRemoteUrl = null,
                    onClick = { viewModel.playLocalTrack(track) },
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        }

        item {
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Discography",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(DiscographyFilter.entries) { filter ->
                    FilterChip(
                        selected = uiState.selectedFilter == filter,
                        onClick = { viewModel.selectFilter(filter) },
                        label = { Text(filter.label) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        items(filteredGroups, key = { it.mbid }) { rg ->
            val resolvedArtistMbid = uiState.profile?.mbid ?: rg.artistMbid
            val resolvedArtistName = uiState.profile?.name ?: artistName
            ReleaseGroupRow(
                releaseGroup = rg,
                onClick = { onOpenRelease(rg, resolvedArtistMbid, resolvedArtistName) },
            )
        }
    }

    if (uiState.fixDialogOpen) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissFixMatchDialog() },
            title = { Text("Fix Artist Match") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = uiState.fixSearchQuery,
                        onValueChange = { viewModel.updateFixSearchQuery(it) },
                        label = { Text("Artist name on MusicBrainz") },
                        singleLine = true,
                        trailingIcon = {
                            IconButton(onClick = { viewModel.searchFixCandidates() }) {
                                Icon(Icons.Rounded.Search, contentDescription = "Search")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    if (uiState.isSearchingCandidates) {
                        LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    LazyColumn(modifier = Modifier.height(240.dp)) {
                        items(uiState.fixCandidates, key = { it.mbid }) { candidate ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { viewModel.applyArtistOverride(candidate) }
                                    .padding(vertical = 10.dp, horizontal = 8.dp),
                            ) {
                                Text(
                                    text = candidate.name,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                val detail = listOfNotNull(
                                    candidate.disambiguation,
                                    candidate.country,
                                    candidate.beginYear,
                                ).joinToString(" • ")
                                if (detail.isNotBlank()) {
                                    Text(
                                        text = detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.searchFixCandidates() }) {
                    Text("Search")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissFixMatchDialog() }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ReleaseGroupRow(
    releaseGroup: WebReleaseGroup,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ArtworkImage(
            localPath = null,
            remoteUrl = releaseGroup.coverArtUrl,
            contentDescription = releaseGroup.title,
            modifier = Modifier.size(64.dp),
            cornerRadius = 14.dp,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = releaseGroup.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ReleaseTypeBadge(releaseType = releaseGroup.releaseType)
                releaseGroup.firstReleaseDate?.take(4)?.let { year ->
                    Text(
                        text = year,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (releaseGroup.ownedTrackCount > 0) {
                    Text(
                        text = "• ${releaseGroup.ownedTrackCount} on device",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
    }
}
