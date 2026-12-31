package com.resonance.core.data.local

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.resonance.core.data.db.LocalLibraryDao
import com.resonance.core.data.db.LocalTrackEntity
import com.resonance.core.data.db.SafFolderEntity
import com.resonance.core.data.tag.TagLibHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class ScanStatus(
    val isScanning: Boolean = false,
    val scannedCount: Int = 0,
    val lastCompletedAtMs: Long? = null,
    val lastError: String? = null,
)

@Singleton
class LocalLibraryScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val localLibraryDao: LocalLibraryDao,
    private val tagLibHelper: TagLibHelper,
) {
    private val _scanStatus = MutableStateFlow(ScanStatus())
    val scanStatus: StateFlow<ScanStatus> = _scanStatus.asStateFlow()

    suspend fun scanAll(): Result<Int> = withContext(Dispatchers.IO) {
        if (_scanStatus.value.isScanning) {
            return@withContext Result.success(_scanStatus.value.scannedCount)
        }
        val scanStartMs = System.currentTimeMillis()
        _scanStatus.value = ScanStatus(isScanning = true, scannedCount = 0)
        runCatching {
            val existingByUri = localLibraryDao.getAllTracksSnapshot().associateBy { it.uri }
            val discovered = LinkedHashMap<String, LocalTrackEntity>()

            scanMediaStore(scanStartMs, existingByUri, discovered)
            val safFolders = localLibraryDao.getSafFoldersSnapshot()
            for (folder in safFolders) {
                scanSafFolder(folder, scanStartMs, existingByUri, discovered)
            }

            if (discovered.isNotEmpty()) {
                discovered.values.chunked(100).forEach { batch ->
                    localLibraryDao.upsertTracks(batch)
                }
            }
            localLibraryDao.deleteStaleTracks(scanStartMs)
            val count = discovered.size
            _scanStatus.value = ScanStatus(
                isScanning = false,
                scannedCount = count,
                lastCompletedAtMs = System.currentTimeMillis(),
            )
            count
        }.onFailure { err ->
            _scanStatus.value = _scanStatus.value.copy(
                isScanning = false,
                lastError = err.message ?: "Local scan failed",
            )
        }
    }

    suspend fun addSafFolder(treeUri: Uri): SafFolderEntity = withContext(Dispatchers.IO) {
        val doc = DocumentFile.fromTreeUri(context, treeUri)
        val displayName = doc?.name ?: treeUri.lastPathSegment ?: "Music Folder"
        val entity = SafFolderEntity(
            treeUri = treeUri.toString(),
            displayName = displayName,
            addedAtMs = System.currentTimeMillis(),
        )
        localLibraryDao.upsertSafFolder(entity)
        entity
    }

    suspend fun removeSafFolder(treeUri: String) = withContext(Dispatchers.IO) {
        localLibraryDao.deleteSafFolder(treeUri)
    }

    private fun scanMediaStore(
        scanStartMs: Long,
        existingByUri: Map<String, LocalTrackEntity>,
        out: MutableMap<String, LocalTrackEntity>,
    ) {
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.TRACK)
            add(MediaStore.Audio.Media.YEAR)
            add(MediaStore.Audio.Media.MIME_TYPE)
            add(MediaStore.Audio.Media.SIZE)
            add(MediaStore.Audio.Media.DATE_ADDED)
            add(MediaStore.Audio.Media.DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Audio.Media.DATA)
            }
        }.toTypedArray()

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.MIME_TYPE} LIKE 'audio/%'"
        val cursor = runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                null,
            )
        }.getOrNull() ?: return

        cursor.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durationCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val trackCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val yearCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            val dateAddedCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val displayNameCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                c.getColumnIndex(MediaStore.Audio.Media.DATA)
            }

            while (c.moveToNext()) {
                val mediaId = c.getLong(idCol)
                val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)
                val uriString = uri.toString()
                val displayName = c.getString(displayNameCol)
                val mimeType = c.getString(mimeCol)
                val sizeBytes = c.getLong(sizeCol)
                val durationMs = c.getLong(durationCol)

                if (durationMs < 5000L && sizeBytes < 64_000L) continue

                val existing = existingByUri[uriString]
                val parsed = tagLibHelper.readAudioFile(uri, displayName, mimeType)

                val fallbackTitle = c.getString(titleCol)?.takeIf { it.isNotBlank() }
                    ?: displayName?.substringBeforeLast('.')
                    ?: "Unknown Track"
                val fallbackArtist = c.getString(artistCol)?.takeIf { it.isNotBlank() && it != "<unknown>" }
                    ?: "Unknown Artist"
                val fallbackAlbum = c.getString(albumCol)?.takeIf { it.isNotBlank() && it != "<unknown>" }
                    ?: "Unknown Album"
                val rawTrack = c.getInt(trackCol)
                val msDisc = if (rawTrack >= 1000) rawTrack / 1000 else 1
                val msTrack = if (rawTrack >= 1000) rawTrack % 1000 else rawTrack
                val msYear = c.getInt(yearCol).takeIf { it in 1900..2100 }
                val sourceFolder = if (pathCol >= 0) c.getString(pathCol) ?: "MediaStore" else "MediaStore"

                val title = parsed?.title ?: fallbackTitle
                val artist = parsed?.artist ?: fallbackArtist
                val albumArtist = parsed?.albumArtist ?: artist
                val album = parsed?.album ?: fallbackAlbum

                val entity = LocalTrackEntity(
                    id = existing?.id ?: 0L,
                    uri = uriString,
                    filePath = null,
                    title = title,
                    artist = artist,
                    albumArtist = albumArtist,
                    album = album,
                    discNumber = parsed?.discNumber ?: msDisc,
                    trackNumber = parsed?.trackNumber?.takeIf { it > 0 } ?: msTrack,
                    durationMs = parsed?.durationMs?.takeIf { it > 0L } ?: durationMs,
                    year = parsed?.year ?: msYear,
                    mimeType = mimeType,
                    formatLabel = parsed?.formatLabel ?: TagLibHelper.inferFormatLabel(displayName, mimeType, 0),
                    bitrateKbps = parsed?.bitrateKbps ?: 0,
                    sampleRateHz = parsed?.sampleRateHz ?: 0,
                    fileSizeBytes = sizeBytes,
                    artworkPath = parsed?.artworkCachePath ?: existing?.artworkPath,
                    mbRecordingId = parsed?.mbRecordingId ?: existing?.mbRecordingId,
                    mbTrackId = parsed?.mbTrackId ?: existing?.mbTrackId,
                    mbReleaseId = parsed?.mbReleaseId ?: existing?.mbReleaseId,
                    mbReleaseGroupId = parsed?.mbReleaseGroupId ?: existing?.mbReleaseGroupId,
                    mbArtistId = parsed?.mbArtistId ?: existing?.mbArtistId,
                    dateAddedSec = c.getLong(dateAddedCol),
                    sourceFolder = sourceFolder,
                    lastScannedAtMs = scanStartMs,
                )
                out[uriString] = entity
                _scanStatus.value = _scanStatus.value.copy(scannedCount = out.size)
            }
        }
    }

    private fun scanSafFolder(
        folder: SafFolderEntity,
        scanStartMs: Long,
        existingByUri: Map<String, LocalTrackEntity>,
        out: MutableMap<String, LocalTrackEntity>,
    ) {
        val rootDoc = runCatching { DocumentFile.fromTreeUri(context, folder.treeUri.toUri()) }.getOrNull() ?: return
        walkDocumentTree(rootDoc, folder.displayName, scanStartMs, existingByUri, out)
    }

    private fun walkDocumentTree(
        dir: DocumentFile,
        folderLabel: String,
        scanStartMs: Long,
        existingByUri: Map<String, LocalTrackEntity>,
        out: MutableMap<String, LocalTrackEntity>,
    ) {
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        val folderCover = findFolderCoverFile(children)

        for (doc in children) {
            if (doc.isDirectory) {
                walkDocumentTree(doc, folderLabel, scanStartMs, existingByUri, out)
            } else if (doc.isFile && isSupportedAudioFile(doc.name, doc.type)) {
                val uri = doc.uri
                val uriString = uri.toString()
                if (out.containsKey(uriString)) continue

                val existing = existingByUri[uriString]
                val parsed = tagLibHelper.readAudioFile(uri, doc.name, doc.type)
                val coverPath = parsed?.artworkCachePath ?: folderCover ?: existing?.artworkPath
                val artist = parsed?.artist ?: "Unknown Artist"

                val entity = LocalTrackEntity(
                    id = existing?.id ?: 0L,
                    uri = uriString,
                    filePath = null,
                    title = parsed?.title ?: doc.name?.substringBeforeLast('.') ?: "Unknown Track",
                    artist = artist,
                    albumArtist = parsed?.albumArtist ?: artist,
                    album = parsed?.album ?: dir.name ?: "Unknown Album",
                    discNumber = parsed?.discNumber ?: 1,
                    trackNumber = parsed?.trackNumber ?: 0,
                    durationMs = parsed?.durationMs ?: 0L,
                    year = parsed?.year,
                    mimeType = doc.type,
                    formatLabel = parsed?.formatLabel ?: TagLibHelper.inferFormatLabel(doc.name, doc.type, 0),
                    bitrateKbps = parsed?.bitrateKbps ?: 0,
                    sampleRateHz = parsed?.sampleRateHz ?: 0,
                    fileSizeBytes = doc.length(),
                    artworkPath = coverPath,
                    mbRecordingId = parsed?.mbRecordingId ?: existing?.mbRecordingId,
                    mbTrackId = parsed?.mbTrackId ?: existing?.mbTrackId,
                    mbReleaseId = parsed?.mbReleaseId ?: existing?.mbReleaseId,
                    mbReleaseGroupId = parsed?.mbReleaseGroupId ?: existing?.mbReleaseGroupId,
                    mbArtistId = parsed?.mbArtistId ?: existing?.mbArtistId,
                    dateAddedSec = doc.lastModified() / 1000L,
                    sourceFolder = folderLabel,
                    lastScannedAtMs = scanStartMs,
                )
                out[uriString] = entity
                _scanStatus.value = _scanStatus.value.copy(scannedCount = out.size)
            }
        }
    }

    private fun findFolderCoverFile(children: Array<DocumentFile>): String? {
        val coverDoc = children.firstOrNull { file ->
            val lower = file.name?.lowercase().orEmpty()
            file.isFile && (lower == "cover.jpg" || lower == "cover.png" || lower == "folder.jpg" || lower == "front.jpg")
        } ?: return null

        val bytes = runCatching {
            context.contentResolver.openInputStream(coverDoc.uri)?.use { it.readBytes() }
        }.getOrNull() ?: return null
        return if (bytes.isNotEmpty()) tagLibHelper.cacheArtworkBytes(bytes) else null
    }

    private fun isSupportedAudioFile(name: String?, mimeType: String?): Boolean {
        val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return ext in AUDIO_EXTENSIONS || mimeType?.startsWith("audio/") == true
    }

    companion object {
        private val AUDIO_EXTENSIONS = setOf("mp3", "flac", "m4a", "mp4", "aac", "opus", "ogg", "oga", "wav")
    }
}
