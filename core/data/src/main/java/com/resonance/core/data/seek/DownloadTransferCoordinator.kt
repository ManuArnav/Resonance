package com.resonance.core.data.seek

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.resonance.core.data.db.SeekDownloadDao
import com.resonance.core.data.db.toDomain
import com.resonance.core.data.db.toEntity
import com.resonance.core.data.local.LocalLibraryScanner
import com.resonance.core.data.model.ArchiveAudioFile
import com.resonance.core.data.model.DownloadStatus
import com.resonance.core.data.model.PendingTagMetadata
import com.resonance.core.data.model.SeekDownloadTask
import com.resonance.core.data.model.SeekSearchResult
import com.resonance.core.data.model.SoulseekMode
import com.resonance.core.data.network.ApiProvider
import com.resonance.core.data.network.ApiRateLimiter
import com.resonance.core.data.network.InternetArchiveClient
import com.resonance.core.data.network.RequestPriority
import com.resonance.core.data.prefs.UserPreferencesRepository
import com.resonance.core.data.tag.TagLibHelper
import com.resonance.core.data.util.FilenameSanitizer
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadTransferCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val seekDownloadDao: SeekDownloadDao,
    private val preferencesRepository: UserPreferencesRepository,
    private val tagLibHelper: TagLibHelper,
    private val localLibraryScanner: LocalLibraryScanner,
    private val httpClient: HttpClient,
    private val rateLimiter: ApiRateLimiter,
    private val slskdBackend: SlskdSeekBackend,
    private val internetArchiveClient: InternetArchiveClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var nativeBackend: SeekBackend? = null

    private val partDir: File by lazy {
        File(context.filesDir, "seek_incomplete").apply { mkdirs() }
    }

    fun registerNativeBackend(backend: SeekBackend) {
        nativeBackend = backend
    }

    suspend fun activeBackend(): SeekBackend {
        val mode = preferencesRepository.preferences.first().soulseekMode
        return when (mode) {
            SoulseekMode.SLSKD -> slskdBackend
            SoulseekMode.NATIVE_P2P -> nativeBackend ?: slskdBackend
        }
    }

    fun observeDownloads(): Flow<List<SeekDownloadTask>> =
        seekDownloadDao.observeAllDownloads().map { list -> list.map { it.toDomain() } }

    suspend fun enqueueDownload(
        result: SeekSearchResult,
        targetMetadata: PendingTagMetadata?,
    ): SeekDownloadTask {
        val prefs = preferencesRepository.preferences.first()
        val taskId = UUID.randomUUID().toString()
        val safeName = FilenameSanitizer.sanitizeSegment(result.fileName)
        val partFile = FilenameSanitizer.resolveSafeChild(partDir, "${taskId}_$safeName.part")
        val now = System.currentTimeMillis()
        val task = SeekDownloadTask(
            taskId = taskId,
            backendMode = prefs.soulseekMode,
            username = result.username,
            remotePath = result.remotePath,
            fileName = safeName,
            totalBytes = result.fileSizeBytes,
            downloadedBytes = 0L,
            status = DownloadStatus.QUEUED,
            localPartPath = partFile.absolutePath,
            targetMetadata = targetMetadata,
            createdAtMs = now,
            updatedAtMs = now,
        )
        seekDownloadDao.upsertDownload(task.toEntity())
        DownloadPlatformScheduler.scheduleOrStart(context)
        return task
    }

    suspend fun enqueueArchiveDownload(
        file: ArchiveAudioFile,
        targetMetadata: PendingTagMetadata,
    ): SeekDownloadTask {
        val taskId = UUID.randomUUID().toString()
        val safeName = FilenameSanitizer.sanitizeSegment(file.fileName)
        val partFile = FilenameSanitizer.resolveSafeChild(partDir, "${taskId}_$safeName.part")
        val now = System.currentTimeMillis()
        val task = SeekDownloadTask(
            taskId = taskId,
            backendMode = SoulseekMode.SLSKD,
            isDirectArchive = true,
            username = "archive.org",
            remotePath = file.downloadUrl,
            fileName = safeName,
            totalBytes = file.sizeBytes,
            downloadedBytes = 0L,
            status = DownloadStatus.QUEUED,
            localPartPath = partFile.absolutePath,
            targetMetadata = targetMetadata,
            createdAtMs = now,
            updatedAtMs = now,
        )
        seekDownloadDao.upsertDownload(task.toEntity())
        DownloadPlatformScheduler.scheduleOrStart(context)
        return task
    }

    suspend fun resumeDownload(taskId: String) {
        val entity = seekDownloadDao.getDownload(taskId) ?: return
        val task = entity.toDomain()
        if (task.status == DownloadStatus.FAILED || task.status == DownloadStatus.PAUSED) {
            seekDownloadDao.upsertDownload(
                task.copy(
                    status = DownloadStatus.QUEUED,
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis(),
                ).toEntity()
            )
            DownloadPlatformScheduler.scheduleOrStart(context)
        }
    }

    suspend fun cancelDownload(taskId: String) {
        val entity = seekDownloadDao.getDownload(taskId) ?: return
        val task = entity.toDomain()
        if (!task.isDirectArchive) {
            val backend = if (task.backendMode == SoulseekMode.NATIVE_P2P) nativeBackend ?: slskdBackend else slskdBackend
            backend.cancelRemoteTransfer(task)
        }
        seekDownloadDao.upsertDownload(
            task.copy(status = DownloadStatus.CANCELLED, updatedAtMs = System.currentTimeMillis()).toEntity()
        )
        task.localPartPath?.let { File(it).delete() }
    }

    /**
     * Processes all queued/paused tasks sequentially or resumes an interrupted transfer.
     * Called from Android 14+ UserInitiated JobService or API <34 ForegroundService.
     */
    suspend fun processPendingDownloads(
        onNotificationUpdate: suspend (activeTitle: String, progressPercent: Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val pending = seekDownloadDao.getActiveOrPausedDownloads().map { it.toDomain() }
        for (initialTask in pending) {
            val latest = seekDownloadDao.getDownload(initialTask.taskId)?.toDomain() ?: continue
            if (latest.status == DownloadStatus.CANCELLED || latest.status == DownloadStatus.COMPLETED) continue

            val backend = if (latest.backendMode == SoulseekMode.NATIVE_P2P) {
                nativeBackend ?: slskdBackend
            } else {
                slskdBackend
            }

            val partFile = latest.localPartPath?.let { File(it) }
                ?: FilenameSanitizer.resolveSafeChild(partDir, "${latest.taskId}_${latest.fileName}.part")

            seekDownloadDao.upsertDownload(
                latest.copy(status = DownloadStatus.CONNECTING, updatedAtMs = System.currentTimeMillis()).toEntity()
            )

            try {
                onNotificationUpdate(latest.fileName, (latest.progress * 100).toInt())
                val downloadedPart = if (latest.isDirectArchive) {
                    internetArchiveClient.downloadFileWithResume(
                        url = latest.remotePath,
                        destinationPartFile = partFile,
                        expectedBytes = latest.totalBytes,
                    ) { bytes, total ->
                        val currentStatus = seekDownloadDao.getDownload(latest.taskId)?.status
                        if (currentStatus == DownloadStatus.CANCELLED.name) {
                            throw CancellationException("Download cancelled by user")
                        }
                        val updated = latest.copy(
                            downloadedBytes = bytes,
                            totalBytes = if (total > 0L) total else latest.totalBytes,
                            status = DownloadStatus.DOWNLOADING,
                            updatedAtMs = System.currentTimeMillis(),
                        )
                        seekDownloadDao.upsertDownload(updated.toEntity())
                        val pct = if (updated.totalBytes > 0L) ((bytes * 100L) / updated.totalBytes).toInt() else 0
                        onNotificationUpdate(latest.fileName, pct)
                    }.getOrThrow()
                } else {
                    backend.downloadToLocalFile(latest, partFile) { bytes, total, queuePos ->
                        val currentStatus = seekDownloadDao.getDownload(latest.taskId)?.status
                        if (currentStatus == DownloadStatus.CANCELLED.name) {
                            throw CancellationException("Download cancelled by user")
                        }
                        val updated = latest.copy(
                            downloadedBytes = bytes,
                            totalBytes = if (total > 0L) total else latest.totalBytes,
                            status = DownloadStatus.DOWNLOADING,
                            queuePosition = queuePos,
                            updatedAtMs = System.currentTimeMillis(),
                        )
                        seekDownloadDao.upsertDownload(updated.toEntity())
                        val pct = if (updated.totalBytes > 0L) ((bytes * 100L) / updated.totalBytes).toInt() else 0
                        onNotificationUpdate(latest.fileName, pct)
                    }.getOrThrow()
                }

                seekDownloadDao.upsertDownload(
                    latest.copy(
                        downloadedBytes = downloadedPart.length(),
                        totalBytes = downloadedPart.length(),
                        status = DownloadStatus.VERIFYING_TAGGING,
                        updatedAtMs = System.currentTimeMillis(),
                    ).toEntity()
                )

                val prefs = preferencesRepository.preferences.first()
                if (prefs.autoEmbedTagsOnDownload && latest.targetMetadata != null) {
                    val coverBytes = latest.targetMetadata.coverArtUrl?.let { fetchCoverBytes(it) }
                    tagLibHelper.writeMetadataToFile(downloadedPart, latest.targetMetadata, coverBytes)
                }

                fileIntoMusicLibrary(
                    sourceFile = downloadedPart,
                    fileName = latest.fileName,
                    metadata = latest.targetMetadata,
                    safTreeUriString = prefs.downloadTreeUri,
                )
                downloadedPart.delete()

                seekDownloadDao.upsertDownload(
                    latest.copy(
                        downloadedBytes = latest.totalBytes,
                        status = DownloadStatus.COMPLETED,
                        updatedAtMs = System.currentTimeMillis(),
                    ).toEntity()
                )
                localLibraryScanner.scanAll()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                seekDownloadDao.upsertDownload(
                    latest.copy(
                        downloadedBytes = if (partFile.exists()) partFile.length() else latest.downloadedBytes,
                        status = DownloadStatus.FAILED,
                        errorMessage = err.message ?: "Transfer failed",
                        updatedAtMs = System.currentTimeMillis(),
                    ).toEntity()
                )
            }
        }
    }

    private suspend fun fetchCoverBytes(coverUrl: String): ByteArray? = runCatching {
        rateLimiter.execute(
            provider = ApiProvider.COVER_ART_ARCHIVE,
            dedupeKey = "cover_bytes:$coverUrl",
            priority = RequestPriority.USER_ACTION,
        ) {
            val resp = httpClient.get(coverUrl)
            if (resp.status.value in 200..299) {
                val bytes = resp.readRawBytes()
                if (bytes.size <= 6 * 1024 * 1024) bytes else null
            } else null
        }
    }.getOrNull()

    private fun fileIntoMusicLibrary(
        sourceFile: File,
        fileName: String,
        metadata: PendingTagMetadata?,
        safTreeUriString: String?,
    ) {
        val safeFileName = FilenameSanitizer.sanitizeSegment(
            if (metadata != null && metadata.trackNumber > 0) {
                val ext = fileName.substringAfterLast('.', "flac")
                "%02d - %s.%s".format(metadata.trackNumber, metadata.title, ext)
            } else {
                fileName
            }
        )
        val artistFolder = FilenameSanitizer.sanitizeSegment(metadata?.albumArtist ?: "Unknown Artist")
        val albumFolder = FilenameSanitizer.sanitizeSegment(
            buildString {
                append(metadata?.album ?: "Downloads")
                metadata?.year?.take(4)?.let { append(" ($it)") }
            }
        )

        if (!safTreeUriString.isNullOrBlank()) {
            val treeRoot = DocumentFile.fromTreeUri(context, safTreeUriString.toUri())
            if (treeRoot != null) {
                val artistDir = treeRoot.findFile(artistFolder) ?: treeRoot.createDirectory(artistFolder)
                val albumDir = artistDir?.findFile(albumFolder) ?: artistDir?.createDirectory(albumFolder)
                val mime = guessMimeType(safeFileName)
                val destDoc = albumDir?.createFile(mime, safeFileName)
                if (destDoc != null) {
                    context.contentResolver.openOutputStream(destDoc.uri)?.use { out ->
                        sourceFile.inputStream().use { input -> input.copyTo(out) }
                    }
                    return
                }
            }
        }

        // Fallback: insert via MediaStore Music/Resonance
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, safeFileName)
                put(MediaStore.Audio.Media.MIME_TYPE, guessMimeType(safeFileName))
                put(
                    MediaStore.Audio.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MUSIC}/Resonance/$artistFolder/$albumFolder",
                )
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    sourceFile.inputStream().use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                return
            }
        }

        @Suppress("DEPRECATION")
        val musicDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "Resonance",
        )
        val finalTarget = FilenameSanitizer.resolveSafeChild(musicDir, artistFolder, albumFolder, safeFileName)
        finalTarget.parentFile?.mkdirs()
        sourceFile.copyTo(finalTarget, overwrite = true)
    }

    private fun guessMimeType(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        "m4a", "mp4", "aac" -> "audio/mp4"
        "opus" -> "audio/opus"
        "ogg", "oga" -> "audio/ogg"
        "wav" -> "audio/wav"
        else -> "audio/*"
    }
}
