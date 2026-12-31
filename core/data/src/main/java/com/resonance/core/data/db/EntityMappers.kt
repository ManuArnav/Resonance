package com.resonance.core.data.db

import com.resonance.core.data.model.DownloadStatus
import com.resonance.core.data.model.LocalTrack
import com.resonance.core.data.model.PendingTagMetadata
import com.resonance.core.data.model.SeekDownloadTask
import com.resonance.core.data.model.SoulseekMode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val mapperJson = Json { ignoreUnknownKeys = true }

fun LocalTrackEntity.toDomain(): LocalTrack = LocalTrack(
    id = id,
    uri = uri,
    filePath = filePath,
    title = title,
    artist = artist,
    albumArtist = albumArtist,
    album = album,
    discNumber = discNumber,
    trackNumber = trackNumber,
    durationMs = durationMs,
    year = year,
    mimeType = mimeType,
    formatLabel = formatLabel,
    bitrateKbps = bitrateKbps,
    sampleRateHz = sampleRateHz,
    fileSizeBytes = fileSizeBytes,
    artworkPath = artworkPath,
    mbRecordingId = mbRecordingId,
    mbTrackId = mbTrackId,
    mbReleaseId = mbReleaseId,
    mbReleaseGroupId = mbReleaseGroupId,
    mbArtistId = mbArtistId,
    dateAddedSec = dateAddedSec,
    sourceFolder = sourceFolder,
)

fun LocalTrack.toEntity(lastScannedAtMs: Long): LocalTrackEntity = LocalTrackEntity(
    id = id,
    uri = uri,
    filePath = filePath,
    title = title,
    artist = artist,
    albumArtist = albumArtist,
    album = album,
    discNumber = discNumber,
    trackNumber = trackNumber,
    durationMs = durationMs,
    year = year,
    mimeType = mimeType,
    formatLabel = formatLabel,
    bitrateKbps = bitrateKbps,
    sampleRateHz = sampleRateHz,
    fileSizeBytes = fileSizeBytes,
    artworkPath = artworkPath,
    mbRecordingId = mbRecordingId,
    mbTrackId = mbTrackId,
    mbReleaseId = mbReleaseId,
    mbReleaseGroupId = mbReleaseGroupId,
    mbArtistId = mbArtistId,
    dateAddedSec = dateAddedSec,
    sourceFolder = sourceFolder,
    lastScannedAtMs = lastScannedAtMs,
)

fun SeekDownloadEntity.toDomain(): SeekDownloadTask = SeekDownloadTask(
    taskId = taskId,
    backendMode = if (backendMode == "DIRECT_ARCHIVE") {
        SoulseekMode.SLSKD
    } else {
        runCatching { SoulseekMode.valueOf(backendMode) }.getOrDefault(SoulseekMode.SLSKD)
    },
    isDirectArchive = backendMode == "DIRECT_ARCHIVE",
    remoteTransferId = remoteTransferId,
    username = username,
    remotePath = remotePath,
    fileName = fileName,
    totalBytes = totalBytes,
    downloadedBytes = downloadedBytes,
    status = runCatching { DownloadStatus.valueOf(status) }.getOrDefault(DownloadStatus.QUEUED),
    queuePosition = queuePosition,
    errorMessage = errorMessage,
    localPartPath = localPartPath,
    targetMetadata = targetMetadataJson?.let {
        runCatching { mapperJson.decodeFromString<PendingTagMetadata>(it) }.getOrNull()
    },
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs,
)

fun SeekDownloadTask.toEntity(): SeekDownloadEntity = SeekDownloadEntity(
    taskId = taskId,
    backendMode = if (isDirectArchive) "DIRECT_ARCHIVE" else backendMode.name,
    remoteTransferId = remoteTransferId,
    username = username,
    remotePath = remotePath,
    fileName = fileName,
    totalBytes = totalBytes,
    downloadedBytes = downloadedBytes,
    status = status.name,
    queuePosition = queuePosition,
    errorMessage = errorMessage,
    localPartPath = localPartPath,
    targetMetadataJson = targetMetadata?.let { mapperJson.encodeToString(it) },
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs,
)
