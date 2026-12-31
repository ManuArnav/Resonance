package com.resonance.app.ui.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resonance.core.data.db.SafFolderEntity
import com.resonance.core.data.local.ScanStatus
import com.resonance.core.data.model.LocalAlbumSummary
import com.resonance.core.data.model.LocalArtistSummary
import com.resonance.core.data.model.LocalTrack
import com.resonance.core.data.prefs.UserPreferences
import com.resonance.core.data.prefs.UserPreferencesRepository
import com.resonance.core.data.repository.MusicRepository
import com.resonance.core.player.PlayerController
import com.resonance.core.player.PlayerUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class LibraryTab(val label: String) {
    SONGS("Songs"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
}

enum class LibrarySort(val label: String) {
    TITLE_ASC("A–Z"),
    RECENT("Recently Added"),
}

data class LibraryUiState(
    val tracks: List<LocalTrack> = emptyList(),
    val albums: List<LocalAlbumSummary> = emptyList(),
    val artists: List<LocalArtistSummary> = emptyList(),
    val safFolders: List<SafFolderEntity> = emptyList(),
    val selectedTab: LibraryTab = LibraryTab.SONGS,
    val selectedSort: LibrarySort = LibrarySort.TITLE_ASC,
    val searchQuery: String = "",
    val scanStatus: ScanStatus = ScanStatus(),
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repository: MusicRepository,
    val playerController: PlayerController,
    preferencesRepository: UserPreferencesRepository,
) : ViewModel() {

    private val selectedTab = MutableStateFlow(LibraryTab.SONGS)
    private val selectedSort = MutableStateFlow(LibrarySort.TITLE_ASC)
    private val searchQuery = MutableStateFlow("")

    val preferences: StateFlow<UserPreferences> = preferencesRepository.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserPreferences())

    val playerState: StateFlow<PlayerUiState> = playerController.state

    val uiState: StateFlow<LibraryUiState> = combine(
        repository.observeAllLocalTracks(),
        repository.observeLocalAlbums(),
        repository.observeLocalArtists(),
        repository.observeSafFolders(),
        selectedTab,
        selectedSort,
        searchQuery,
        repository.scanStatus,
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val tracks = values[0] as List<LocalTrack>
        @Suppress("UNCHECKED_CAST")
        val albums = values[1] as List<LocalAlbumSummary>
        @Suppress("UNCHECKED_CAST")
        val artists = values[2] as List<LocalArtistSummary>
        @Suppress("UNCHECKED_CAST")
        val safFolders = values[3] as List<SafFolderEntity>
        val tab = values[4] as LibraryTab
        val sort = values[5] as LibrarySort
        val query = values[6] as String
        val scan = values[7] as ScanStatus

        val q = query.trim().lowercase()
        val filteredTracks = tracks
            .filter {
                q.isEmpty() ||
                    it.title.lowercase().contains(q) ||
                    it.artist.lowercase().contains(q) ||
                    it.album.lowercase().contains(q)
            }
            .let { list ->
                when (sort) {
                    LibrarySort.TITLE_ASC -> list.sortedBy { it.title.lowercase() }
                    LibrarySort.RECENT -> list.sortedByDescending { it.dateAddedSec }
                }
            }

        val filteredAlbums = albums.filter {
            q.isEmpty() || it.title.lowercase().contains(q) || it.artistName.lowercase().contains(q)
        }
        val filteredArtists = artists.filter {
            q.isEmpty() || it.name.lowercase().contains(q)
        }

        LibraryUiState(
            tracks = filteredTracks,
            albums = filteredAlbums,
            artists = filteredArtists,
            safFolders = safFolders,
            selectedTab = tab,
            selectedSort = sort,
            searchQuery = query,
            scanStatus = scan,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    fun selectTab(tab: LibraryTab) {
        selectedTab.value = tab
    }

    fun selectSort(sort: LibrarySort) {
        selectedSort.value = sort
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun rescanLibrary() {
        viewModelScope.launch {
            repository.rescanLocalLibrary()
        }
    }

    fun addSafFolder(uri: Uri) {
        viewModelScope.launch {
            repository.addSafFolder(uri)
        }
    }

    fun removeSafFolder(uri: String) {
        viewModelScope.launch {
            repository.removeSafFolder(uri)
        }
    }

    fun playTrack(track: LocalTrack) {
        val currentList = uiState.value.tracks
        val index = currentList.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        playerController.playQueue(currentList.ifEmpty { listOf(track) }, index)
    }

    fun playAlbum(album: LocalAlbumSummary) {
        val albumTracks = uiState.value.tracks
            .filter {
                it.album.equals(album.title, ignoreCase = true) &&
                    it.albumArtist.equals(album.artistName, ignoreCase = true)
            }
            .sortedWith(compareBy<LocalTrack> { it.discNumber }.thenBy { it.trackNumber }.thenBy { it.title })
        if (albumTracks.isNotEmpty()) {
            playerController.playQueue(albumTracks, 0)
        }
    }
}
