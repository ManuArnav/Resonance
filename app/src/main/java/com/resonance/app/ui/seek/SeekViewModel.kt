package com.resonance.app.ui.seek

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.resonance.core.data.model.DownloadStatus
import com.resonance.core.data.model.PendingTagMetadata
import com.resonance.core.data.model.RemoteShareEntry
import com.resonance.core.data.model.SeekConnectionState
import com.resonance.core.data.model.SeekDownloadTask
import com.resonance.core.data.model.SeekSearchResult
import com.resonance.core.data.seek.DownloadTransferCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class SeekFilter(val label: String) {
    ALL("All"),
    FLAC("FLAC"),
    FREE_SLOT("Free Slot"),
}

data class SeekUiState(
    val query: String = "",
    val pendingTagMetadata: PendingTagMetadata? = null,
    val isSearching: Boolean = false,
    val searchResults: List<SeekSearchResult> = emptyList(),
    val selectedFilter: SeekFilter = SeekFilter.ALL,
    val browsingUsername: String? = null,
    val isBrowsingUser: Boolean = false,
    val browsedDirectories: List<RemoteShareEntry> = emptyList(),
    val statusMessage: String? = null,
    val connectionState: SeekConnectionState = SeekConnectionState.Disconnected,
)

@HiltViewModel
class SeekViewModel @Inject constructor(
    private val coordinator: DownloadTransferCoordinator,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SeekUiState())
    val uiState: StateFlow<SeekUiState> = _uiState.asStateFlow()

    val downloads: StateFlow<List<SeekDownloadTask>> = coordinator.observeDownloads()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            val backend = coordinator.activeBackend()
            backend.connectionState.collect { state ->
                _uiState.update { it.copy(connectionState = state) }
            }
        }
    }

    fun prefillSearch(query: String, metadata: PendingTagMetadata?) {
        if (query.isBlank()) return
        _uiState.update {
            it.copy(
                query = query,
                pendingTagMetadata = metadata,
            )
        }
        runSearch(query)
    }

    fun updateQuery(query: String) {
        _uiState.update { it.copy(query = query) }
    }

    fun selectFilter(filter: SeekFilter) {
        _uiState.update { it.copy(selectedFilter = filter) }
    }

    fun connectBackend() {
        viewModelScope.launch {
            val backend = coordinator.activeBackend()
            backend.connect()
            _uiState.update { it.copy(connectionState = backend.connectionState.value) }
        }
    }

    fun runSearch(queryOverride: String? = null) {
        val q = (queryOverride ?: _uiState.value.query).trim()
        if (q.isBlank()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            val backend = coordinator.activeBackend()
            _uiState.update {
                it.copy(
                    isSearching = true,
                    searchResults = emptyList(),
                    statusMessage = null,
                    connectionState = backend.connectionState.value,
                )
            }
            backend.search(q)
                .catch { err ->
                    _uiState.update {
                        it.copy(
                            isSearching = false,
                            statusMessage = err.message ?: "Search failed",
                        )
                    }
                }
                .collect { results ->
                    _uiState.update {
                        it.copy(
                            searchResults = results,
                            connectionState = backend.connectionState.value,
                        )
                    }
                }
            _uiState.update { it.copy(isSearching = false) }
        }
    }

    fun browseUser(username: String) {
        viewModelScope.launch {
            val backend = coordinator.activeBackend()
            _uiState.update {
                it.copy(
                    browsingUsername = username,
                    isBrowsingUser = true,
                    browsedDirectories = emptyList(),
                    statusMessage = null,
                )
            }
            val result = backend.browseUserShares(username)
            _uiState.update {
                it.copy(
                    isBrowsingUser = false,
                    browsedDirectories = result.getOrDefault(emptyList()),
                    statusMessage = result.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun closeUserBrowser() {
        _uiState.update { it.copy(browsingUsername = null, browsedDirectories = emptyList()) }
    }

    fun downloadResult(result: SeekSearchResult) {
        viewModelScope.launch {
            val meta = _uiState.value.pendingTagMetadata
            coordinator.enqueueDownload(result, meta)
            _uiState.update { it.copy(statusMessage = "Queued ${result.fileName}") }
        }
    }

    fun downloadBrowsedFile(username: String, entry: RemoteShareEntry) {
        if (entry.isDirectory) return
        viewModelScope.launch {
            val synthetic = SeekSearchResult(
                id = "$username:${entry.path}",
                username = username,
                remotePath = entry.path,
                fileName = entry.name,
                folderPath = entry.path.substringBeforeLast('\\', entry.path.substringBeforeLast('/', "")),
                fileSizeBytes = entry.sizeBytes,
                extension = entry.extension,
                bitrateKbps = entry.bitrateKbps,
                durationSec = entry.durationSec,
                hasFreeSlot = true,
                queueLength = 0,
            )
            coordinator.enqueueDownload(synthetic, _uiState.value.pendingTagMetadata)
            _uiState.update { it.copy(statusMessage = "Queued ${entry.name}") }
        }
    }

    fun resumeDownload(taskId: String) {
        viewModelScope.launch {
            coordinator.resumeDownload(taskId)
        }
    }

    fun cancelDownload(taskId: String) {
        viewModelScope.launch {
            coordinator.cancelDownload(taskId)
        }
    }
}
