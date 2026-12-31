package com.resonance.core.data.seek

import com.resonance.core.data.model.PreferredAudioFormat
import com.resonance.core.data.model.RemoteShareEntry
import com.resonance.core.data.model.SeekConnectionState
import com.resonance.core.data.model.SeekDownloadTask
import com.resonance.core.data.model.SeekSearchResult
import com.resonance.core.data.model.SoulseekMode
import com.resonance.core.data.prefs.UserPreferencesRepository
import com.resonance.core.data.util.FilenameSanitizer
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SlskdSeekBackend @Inject constructor(
    private val httpClient: HttpClient,
    private val preferencesRepository: UserPreferencesRepository,
    private val json: Json,
) : SeekBackend {

    override val mode: SoulseekMode = SoulseekMode.SLSKD

    private val _connectionState = MutableStateFlow<SeekConnectionState>(SeekConnectionState.Disconnected)
    override val connectionState: StateFlow<SeekConnectionState> = _connectionState.asStateFlow()

    internal var overrideConfig: Pair<String, String>? = null

    private suspend fun config(): Pair<String, String> {
        overrideConfig?.let { return it }
        val prefs = preferencesRepository.preferences.first()
        return prefs.slskdBaseUrl.trimEnd('/') to prefs.slskdApiKey.trim()
    }

    override suspend fun connect() {
        val (baseUrl, apiKey) = config()
        if (baseUrl.isBlank()) {
            _connectionState.value = SeekConnectionState.Error("slskd server URL is not configured")
            return
        }
        _connectionState.value = SeekConnectionState.Connecting
        runCatching {
            val resp = httpClient.get("$baseUrl/api/v0/session") {
                if (apiKey.isNotEmpty()) header("X-API-Key", apiKey)
            }
            if (resp.status.value in 200..299) {
                _connectionState.value = SeekConnectionState.Connected("slskd @ $baseUrl")
            } else {
                _connectionState.value = SeekConnectionState.Error("slskd HTTP ${resp.status.value}")
            }
        }.onFailure { err ->
            _connectionState.value = SeekConnectionState.Error(err.message ?: "Cannot reach slskd")
        }
    }

    override fun search(queryText: String, targetDurationSec: Int?): Flow<List<SeekSearchResult>> = flow {
        val cleanQuery = queryText.trim()
        if (cleanQuery.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val (baseUrl, apiKey) = config()
        val prefs = preferencesRepository.preferences.first()
        val searchId = UUID.randomUUID().toString()

        val createResp = httpClient.post("$baseUrl/api/v0/searches") {
            if (apiKey.isNotEmpty()) header("X-API-Key", apiKey)
            contentType(ContentType.Application.Json)
            setBody(SlskdSearchRequest(id = searchId, searchText = cleanQuery))
        }
        if (createResp.status.value !in 200..299) {
            throw IllegalStateException("slskd search failed with HTTP ${createResp.status.value}")
        }
        val created = runCatching {
            json.decodeFromString<SlskdSearchDto>(createResp.bodyAsText())
        }.getOrNull()
        val activeSearchId = created?.id ?: searchId

        try {
            repeat(15) {
                delay(1000L)
                val pollResp = httpClient.get("$baseUrl/api/v0/searches/$activeSearchId") {
                    if (apiKey.isNotEmpty()) header("X-API-Key", apiKey)
                    parameter("includeResponses", "true")
                }
                if (pollResp.status.value in 200..299) {
                    val stateDto = json.decodeFromString<SlskdSearchDto>(pollResp.bodyAsText())
                    val results = mapSearchResponses(stateDto.responses, prefs.preferredFormat, targetDurationSec)
                    emit(results)
                    if (stateDto.isComplete) return@flow
                }
            }
        } finally {
            runCatching {
                httpClient.delete("$baseUrl/api/v0/searches/$activeSearchId") {
                    if (apiKey.isNotEmpty()) header("X-API-Key", apiKey)
                }
            }
        }
    }

    override suspend fun browseUserShares(username: String): Result<List<RemoteShareEntry>> = runCatching {
        val (baseUrl, apiKey) = config()
        val resp = httpClient.get("$baseUrl/api/v0/users/$username/browse") {
            if (apiKey.isNotEmpty()) header("X-API-Key", apiKey)
        }
        if (resp.status.value !in 200..299) {
            throw IllegalStateException("Browse failed with HTTP ${resp.status.value}")
        }
        val dto = json.decodeFromString<SlskdBrowseDto>(resp.bodyAsText())
        var count = 0
        dto.directories.take(MAX_BROWSE_DIRS).map { dir ->
            val files = dir.files.take(MAX_BROWSE_FILES_PER_DIR).mapNotNull { file ->
                if (++count > MAX_TOTAL_BROWSE_ENTRIES) return@mapNotNull null
                val safeName = FilenameSanitizer.sanitizeSegment(file.filename)
                if (!FilenameSanitizer.isSafeAudioExtension(safeName)) return@mapNotNull null
                RemoteShareEntry(
                    path = file.filename,
                    name = safeName,
                    isDirectory = false,
                    sizeBytes = file.size,
                    extension = safeName.substringAfterLast('.', "").lowercase(),
                    bitrateKbps = file.bitRate,
                    durationSec = file.length,
                )
            }
            RemoteShareEntry(
                path = dir.name,
                name = FilenameSanitizer.sanitizeSegment(dir.name, "Shared Folder"),
                isDirectory = true,
                children = files,
            )
        }.filter { it.children.isNotEmpty() }
    }

    override suspend fun downloadToLocalFile(
        task: SeekDownloadTask,
        destinationPartFile: File,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long, queuePosition: Int?) -> Unit,
    ): Result<File> = runCatching {
        val (baseUrl, apiKey) = config()

        // 1. Ensure transfer is queued on slskd (skip duplicate enqueue if already tracked remotely)
        val existingTransfers = fetchUserDownloads(baseUrl, apiKey, task.username)
        val existing = existingTransfers.firstOrNull { it.filename == task.remotePath }
        if (existing == null || existing.state.contains("Cancelled", true) || existing.state.contains("Errored", true)) {
            val enqueueResp = httpClient.post("$baseUrl/api/v0/transfers/downloads/${task.username}") {
                if (apiKey.isNotEmpty()) header("X-API-Key", apiKey)
                contentType(ContentType.Application.Json)
                setBody(listOf(SlskdEnqueueItem(filename = task.remotePath, size = task.totalBytes)))
            }
            if (enqueueResp.status.value !in 200..299) {
                throw IllegalStateException("slskd enqueue failed: HTTP ${enqueueResp.status.value}")
            }
        }

        // 2. Poll slskd peer transfer until completed on slskd server
        var completedTransfer: SlskdTransferDto? = null
        while (completedTransfer == null) {
            val transfers = fetchUserDownloads(baseUrl, apiKey, task.username)
            val current = transfers.firstOrNull { it.filename == task.remotePath }
            if (current != null) {
                val stateLower = current.state.lowercase()
                val total = current.size.takeIf { it > 0L } ?: task.totalBytes
                // Report peer progress (first 50% phase if pulling remotely)
                onProgress(current.bytesTransferred, total, current.placeInQueue)
                when {
                    stateLower.contains("succeeded") || stateLower.contains("completed, succeeded") -> {
                        completedTransfer = current
                    }
                    stateLower.contains("errored") || stateLower.contains("rejected") || stateLower.contains("cancelled") -> {
                        throw IllegalStateException("Peer transfer failed: ${current.state}")
                    }
                }
            }
            if (completedTransfer == null) delay(1200L)
        }

        // 3. Pull completed file from slskd /api/v0/files/downloads with HTTP Range resume
        val existingOffset = if (destinationPartFile.exists()) destinationPartFile.length() else 0L
        val relativeRemotePath = task.remotePath.replace('\\', '/')
        val downloadUrl = "$baseUrl/api/v0/files/downloads/files"

        httpClient.prepareGet(downloadUrl) {
            if (apiKey.isNotEmpty()) header("X-API-Key", apiKey)
            parameter("filePath", relativeRemotePath)
            if (existingOffset > 0L) {
                header(HttpHeaders.Range, "bytes=$existingOffset-")
            }
        }.execute { response ->
            if (response.status != HttpStatusCode.OK && response.status != HttpStatusCode.PartialContent) {
                throw IllegalStateException("File fetch from slskd failed: HTTP ${response.status.value}")
            }
            val appendMode = response.status == HttpStatusCode.PartialContent && existingOffset > 0L
            val startPos = if (appendMode) existingOffset else 0L
            val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L
            val totalExpected = if (contentLength > 0L) startPos + contentLength else task.totalBytes

            destinationPartFile.parentFile?.mkdirs()
            RandomAccessFile(destinationPartFile, "rw").use { raf ->
                if (appendMode) {
                    raf.seek(startPos)
                } else {
                    raf.setLength(0L)
                }
                val channel = response.bodyAsChannel()
                val buffer = ByteArray(32 * 1024)
                var written = startPos
                while (!channel.isClosedForRead) {
                    val read = channel.readAvailable(buffer, 0, buffer.size)
                    if (read <= 0) break
                    raf.write(buffer, 0, read)
                    written += read
                    onProgress(written, totalExpected, null)
                }
            }
        }
        destinationPartFile
    }

    override suspend fun cancelRemoteTransfer(task: SeekDownloadTask) {
        val (baseUrl, apiKey) = config()
        val id = task.remoteTransferId ?: return
        runCatching {
            httpClient.delete("$baseUrl/api/v0/transfers/downloads/${task.username}/$id") {
                if (apiKey.isNotEmpty()) header("X-API-Key", apiKey)
            }
        }
    }

    private suspend fun fetchUserDownloads(
        baseUrl: String,
        apiKey: String,
        username: String,
    ): List<SlskdTransferDto> {
        val resp = httpClient.get("$baseUrl/api/v0/transfers/downloads/$username") {
            if (apiKey.isNotEmpty()) header("X-API-Key", apiKey)
        }
        if (resp.status.value !in 200..299) return emptyList()
        val userTransfers = runCatching {
            json.decodeFromString<SlskdUserTransferGroupDto>(resp.bodyAsText())
        }.getOrNull() ?: return emptyList()
        return userTransfers.directories.flatMap { it.files }
    }

    private fun mapSearchResponses(
        responses: List<SlskdSearchResponseDto>,
        preferredFormat: PreferredAudioFormat,
        targetDurationSec: Int?,
    ): List<SeekSearchResult> {
        val rawResults = responses.flatMap { peer ->
            peer.files.take(200).mapNotNull { file ->
                val safeName = FilenameSanitizer.sanitizeSegment(file.filename)
                if (!FilenameSanitizer.isSafeAudioExtension(safeName)) return@mapNotNull null
                val folder = file.filename.substringBeforeLast('\\', file.filename.substringBeforeLast('/', ""))
                SeekSearchResult(
                    id = "${peer.username}:${file.filename}",
                    username = peer.username,
                    remotePath = file.filename,
                    fileName = safeName,
                    folderPath = folder,
                    fileSizeBytes = file.size,
                    extension = safeName.substringAfterLast('.', "").lowercase(),
                    bitrateKbps = file.bitRate,
                    sampleRateHz = file.sampleRate,
                    bitDepth = file.bitDepth,
                    durationSec = file.length,
                    hasFreeSlot = peer.hasFreeUploadSlot,
                    queueLength = peer.queueLength,
                    uploadSpeedBytesPerSec = peer.uploadSpeed,
                )
            }
        }
        return SeekResultRanker.rankAll(rawResults, preferredFormat, targetDurationSec)
    }

    companion object {
        private const val MAX_BROWSE_DIRS = 2_000
        private const val MAX_BROWSE_FILES_PER_DIR = 500
        private const val MAX_TOTAL_BROWSE_ENTRIES = 50_000
    }
}

@Serializable
private data class SlskdSearchRequest(
    val id: String,
    val searchText: String,
)

@Serializable
private data class SlskdSearchDto(
    val id: String = "",
    val isComplete: Boolean = false,
    val responses: List<SlskdSearchResponseDto> = emptyList(),
)

@Serializable
private data class SlskdSearchResponseDto(
    val username: String = "",
    val hasFreeUploadSlot: Boolean = false,
    val queueLength: Int = 0,
    val uploadSpeed: Long = 0L,
    val files: List<SlskdFileDto> = emptyList(),
)

@Serializable
private data class SlskdFileDto(
    val filename: String = "",
    val size: Long = 0L,
    val bitRate: Int? = null,
    val sampleRate: Int? = null,
    val bitDepth: Int? = null,
    val length: Int? = null,
)

@Serializable
private data class SlskdBrowseDto(
    val directories: List<SlskdDirectoryDto> = emptyList(),
)

@Serializable
private data class SlskdDirectoryDto(
    val name: String = "",
    val files: List<SlskdFileDto> = emptyList(),
)

@Serializable
private data class SlskdEnqueueItem(
    val filename: String,
    val size: Long,
)

@Serializable
private data class SlskdUserTransferGroupDto(
    val username: String = "",
    val directories: List<SlskdTransferDirectoryDto> = emptyList(),
)

@Serializable
private data class SlskdTransferDirectoryDto(
    val directory: String = "",
    val files: List<SlskdTransferDto> = emptyList(),
)

@Serializable
private data class SlskdTransferDto(
    val id: String = "",
    val filename: String = "",
    val size: Long = 0L,
    val bytesTransferred: Long = 0L,
    val state: String = "",
    val placeInQueue: Int? = null,
)
