package com.resonance.core.data.seek

import com.resonance.core.data.model.RemoteShareEntry
import com.resonance.core.data.model.SeekConnectionState
import com.resonance.core.data.model.SeekDownloadTask
import com.resonance.core.data.model.SeekSearchResult
import com.resonance.core.data.model.SoulseekMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

interface SeekBackend {
    val mode: SoulseekMode
    val connectionState: StateFlow<SeekConnectionState>

    suspend fun connect()

    fun search(
        queryText: String,
        targetDurationSec: Int? = null,
    ): Flow<List<SeekSearchResult>>

    suspend fun browseUserShares(username: String): Result<List<RemoteShareEntry>>

    /**
     * Downloads [task] into [destinationPartFile], resuming from existing byte length when
     * supported by the peer or server. Reports progress as bytes are transferred.
     */
    suspend fun downloadToLocalFile(
        task: SeekDownloadTask,
        destinationPartFile: File,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long, queuePosition: Int?) -> Unit,
    ): Result<File>

    suspend fun cancelRemoteTransfer(task: SeekDownloadTask)
}
