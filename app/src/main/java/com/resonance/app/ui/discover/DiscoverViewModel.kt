package com.resonance.app.ui.discover

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resonance.core.data.model.ArchiveAudioFile
import com.resonance.core.data.model.ArchiveAudioItem
import com.resonance.core.data.model.ArchiveCollectionFilter
import com.resonance.core.data.model.LocalTrack
import com.resonance.core.data.model.PendingTagMetadata
import com.resonance.core.data.model.PublicRecordingSearchHit
import com.resonance.core.data.model.PublicReleaseSearchHit
import com.resonance.core.data.model.ReleaseType
import com.resonance.core.data.model.WebArtistProfile
import com.resonance.core.data.repository.MusicRepository
import com.resonance.core.data.seek.DownloadTransferCoordinator
import com.resonance.core.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class DiscoverTab(val label: String) {
    ARTISTS("Artists"),
    RELEASES("Albums & EPs"),
    SONGS("Songs"),
    OPEN_AUDIO("Open CC"),
}

data class DiscoverUiState(
    val query: String = "",
    val selectedTab: DiscoverTab = DiscoverTab.ARTISTS,
    val archiveFilter: ArchiveCollectionFilter = ArchiveCollectionFilter.ALL_OPEN,
    val isLoading: Boolean = false,
    val artists: List<WebArtistProfile> = emptyList(),
    val releases: List<PublicReleaseSearchHit> = emptyList(),
    val recordings: List<PublicRecordingSearchHit> = emptyList(),
    val archiveItems: List<ArchiveAudioItem> = emptyList(),
    val selectedArchiveItem: ArchiveAudioItem? = null,
    val isLoadingArchiveFiles: Boolean = false,
    val archiveItemFiles: List<ArchiveAudioFile> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

@HiltViewModel
class DiscoverViewModel @Inject constructor(
    private val repository: MusicRepository,
    private val coordinator: DownloadTransferCoordinator,
    private val playerController: PlayerController,
) : ViewModel() {

    private val _uiState = MutableStateFlow(DiscoverUiState())
    val uiState: StateFlow<DiscoverUiState> = _uiState.asStateFlow()

    private var debounceJob: Job? = null
    private var searchJob: Job? = null

    // Cache last query per tab so switching tabs doesn't re-query unnecessarily
    private val lastQueryByTab = mutableMapOf<String, String>()

    fun updateQuery(query: String) {
        _uiState.update { it.copy(query = query, errorMessage = null) }
        debounceJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) return
        debounceJob = viewModelScope.launch {
            delay(650L)
            executeSearch(force = false)
        }
    }

    fun searchFromExternal(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        debounceJob?.cancel()
        _uiState.update { it.copy(query = trimmed, errorMessage = null) }
        executeSearch(force = true)
    }

    fun selectTab(tab: DiscoverTab) {
        _uiState.update { it.copy(selectedTab = tab, errorMessage = null) }
        if (_uiState.value.query.trim().length >= 2) {
            executeSearch(force = false)
        }
    }

    fun selectArchiveFilter(filter: ArchiveCollectionFilter) {
        _uiState.update { it.copy(archiveFilter = filter, errorMessage = null) }
        if (_uiState.value.selectedTab == DiscoverTab.OPEN_AUDIO && _uiState.value.query.trim().length >= 2) {
            executeSearch(force = true)
        }
    }

    fun submitSearch() {
        debounceJob?.cancel()
        executeSearch(force = true)
    }

    private fun executeSearch(force: Boolean) {
        val state = _uiState.value
        val q = state.query.trim()
        if (q.isBlank()) return

        val tabKey = "${state.selectedTab.name}:${state.archiveFilter.name}"
        if (!force && lastQueryByTab[tabKey] == q) return

        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = null) }
            runCatching {
                when (state.selectedTab) {
                    DiscoverTab.ARTISTS -> {
                        val list = repository.searchArtistCandidates(q)
                        _uiState.update { it.copy(artists = list) }
                    }
                    DiscoverTab.RELEASES -> {
                        val list = repository.searchPublicReleases(q)
                        _uiState.update { it.copy(releases = list) }
                    }
                    DiscoverTab.SONGS -> {
                        val list = repository.searchPublicRecordings(q)
                        _uiState.update { it.copy(recordings = list) }
                    }
                    DiscoverTab.OPEN_AUDIO -> {
                        val list = repository.searchArchiveAudio(q, state.archiveFilter)
                        _uiState.update { it.copy(archiveItems = list) }
                    }
                }
                lastQueryByTab[tabKey] = q
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.message ?: "Public search failed") }
            }
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    fun openArchiveItem(item: ArchiveAudioItem) {
        _uiState.update {
            it.copy(
                selectedArchiveItem = item,
                isLoadingArchiveFiles = true,
                archiveItemFiles = emptyList(),
                errorMessage = null,
            )
        }
        viewModelScope.launch {
            runCatching {
                repository.getArchiveItemFiles(item.identifier)
            }.onSuccess { files ->
                _uiState.update { it.copy(isLoadingArchiveFiles = false, archiveItemFiles = files) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingArchiveFiles = false,
                        errorMessage = err.message ?: "Could not load files for ${item.title}",
                    )
                }
            }
        }
    }

    fun closeArchiveItem() {
        _uiState.update { it.copy(selectedArchiveItem = null, archiveItemFiles = emptyList()) }
    }

    fun downloadArchiveFile(file: ArchiveAudioFile, item: ArchiveAudioItem) {
        viewModelScope.launch {
            val meta = PendingTagMetadata(
                title = file.trackTitle ?: file.fileName.substringBeforeLast('.'),
                artist = item.creator,
                albumArtist = item.creator,
                album = item.title,
                year = item.year,
                releaseType = ReleaseType.ALBUM,
            )
            coordinator.enqueueArchiveDownload(file, meta)
            _uiState.update { it.copy(statusMessage = "Queued ${file.fileName} from archive.org") }
        }
    }

    fun playLocalTrack(track: LocalTrack) {
        playerController.playQueue(listOf(track), 0)
    }
}
