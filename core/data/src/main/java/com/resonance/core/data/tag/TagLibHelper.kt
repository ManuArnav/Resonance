package com.resonance.core.data.tag

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.kyant.taglib.Picture
import com.kyant.taglib.TagLib
import com.resonance.core.data.model.PendingTagMetadata
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class ParsedAudioFile(
    val title: String?,
    val artist: String?,
    val albumArtist: String?,
    val album: String?,
    val discNumber: Int,
    val trackNumber: Int,
    val year: Int?,
    val durationMs: Long,
    val bitrateKbps: Int,
    val sampleRateHz: Int,
    val formatLabel: String,
    val mbRecordingId: String?,
    val mbTrackId: String?,
    val mbReleaseId: String?,
    val mbReleaseGroupId: String?,
    val mbArtistId: String?,
    val artworkCachePath: String?,
)

@Singleton
class TagLibHelper @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val artworkCacheDir: File by lazy {
        File(context.filesDir, "artwork_cache").apply { mkdirs() }
    }

    fun readAudioFile(uri: Uri, fallbackDisplayName: String?, fallbackMimeType: String?): ParsedAudioFile? {
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                readFromDescriptor(pfd, fallbackDisplayName, fallbackMimeType)
            }
        }.getOrNull()
    }

    fun readFromFile(file: File): ParsedAudioFile? {
        if (!file.exists()) return null
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                readFromDescriptor(pfd, file.name, null)
            }
        }.getOrNull()
    }

    private fun readFromDescriptor(
        pfd: ParcelFileDescriptor,
        fallbackName: String?,
        mimeType: String?,
    ): ParsedAudioFile {
        val propsFd = pfd.dup().detachFd()
        val audioProps = TagLib.getAudioProperties(propsFd)

        val metaFd = pfd.dup().detachFd()
        val metadata = TagLib.getMetadata(fd = metaFd, readPictures = true)
        val map = metadata?.propertyMap.orEmpty()

        fun firstOf(vararg keys: String): String? {
            for (k in keys) {
                val value = map[k]?.firstOrNull()?.trim()
                if (!value.isNullOrEmpty()) return value
            }
            return null
        }

        val title = firstOf("TITLE")
        val artist = firstOf("ARTIST")
        val albumArtist = firstOf("ALBUMARTIST", "ALBUM ARTIST")
        val album = firstOf("ALBUM")
        val discNumber = parseLeadingInt(firstOf("DISCNUMBER", "DISC")) ?: 1
        val trackNumber = parseLeadingInt(firstOf("TRACKNUMBER", "TRACK")) ?: 0
        val year = parseYear(firstOf("DATE", "YEAR", "ORIGINALDATE"))

        val mbRecordingId = firstOf("MUSICBRAINZ_TRACKID", "MUSICBRAINZ TRACK ID", "UFID:http://musicbrainz.org")
        val mbTrackId = firstOf("MUSICBRAINZ_RELEASETRACKID", "MUSICBRAINZ RELEASE TRACK ID")
        val mbReleaseId = firstOf("MUSICBRAINZ_ALBUMID", "MUSICBRAINZ ALBUM ID")
        val mbReleaseGroupId = firstOf("MUSICBRAINZ_RELEASEGROUPID", "MUSICBRAINZ RELEASE GROUP ID")
        val mbArtistId = firstOf("MUSICBRAINZ_ARTISTID", "MUSICBRAINZ ARTIST ID")

        val pictureBytes = metadata?.pictures?.firstOrNull()?.data
        val cachedArtPath = if (pictureBytes != null && pictureBytes.isNotEmpty()) {
            cacheArtworkBytes(pictureBytes)
        } else {
            null
        }

        val durationMs = (audioProps?.length?.toLong() ?: 0L).let { len ->
            // kyant0/taglib length is in milliseconds on 1.0.x; guard if seconds vs ms
            if (len in 1L..3600L) len * 1000L else len
        }

        return ParsedAudioFile(
            title = title,
            artist = artist,
            albumArtist = albumArtist,
            album = album,
            discNumber = discNumber,
            trackNumber = trackNumber,
            year = year,
            durationMs = durationMs,
            bitrateKbps = audioProps?.bitrate ?: 0,
            sampleRateHz = audioProps?.sampleRate ?: 0,
            formatLabel = inferFormatLabel(fallbackName, mimeType, audioProps?.bitrate ?: 0),
            mbRecordingId = mbRecordingId,
            mbTrackId = mbTrackId,
            mbReleaseId = mbReleaseId,
            mbReleaseGroupId = mbReleaseGroupId,
            mbArtistId = mbArtistId,
            artworkCachePath = cachedArtPath,
        )
    }

    /**
     * Writes metadata and optional cover art to a local file or writable SAF/MediaStore URI.
     * Callers MUST obtain explicit user confirmation before calling this on existing user files.
     */
    fun writeMetadataToFile(
        file: File,
        meta: PendingTagMetadata,
        coverArtBytes: ByteArray?,
    ): Boolean {
        if (!file.exists() || !file.canWrite()) return false
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE).use { pfd ->
                writeToDescriptor(pfd, meta, coverArtBytes)
            }
        }.getOrDefault(false)
    }

    fun writeMetadataToUri(
        uri: Uri,
        meta: PendingTagMetadata,
        coverArtBytes: ByteArray?,
    ): Boolean {
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                writeToDescriptor(pfd, meta, coverArtBytes)
            } ?: false
        }.getOrDefault(false)
    }

    private fun writeToDescriptor(
        pfd: ParcelFileDescriptor,
        meta: PendingTagMetadata,
        coverArtBytes: ByteArray?,
    ): Boolean {
        val readFd = pfd.dup().detachFd()
        val existing = TagLib.getMetadata(readFd, readPictures = false)?.propertyMap.orEmpty()
        val updated = HashMap<String, Array<String>>().apply {
            existing.forEach { (k, v) -> put(k, v) }
            put("TITLE", arrayOf(meta.title))
            put("ARTIST", arrayOf(meta.artist))
            put("ALBUMARTIST", arrayOf(meta.albumArtist))
            put("ALBUM", arrayOf(meta.album))
            put("DISCNUMBER", arrayOf(meta.discNumber.toString()))
            if (meta.trackNumber > 0) put("TRACKNUMBER", arrayOf(meta.trackNumber.toString()))
            meta.year?.take(4)?.let { put("DATE", arrayOf(it)) }
            put("RELEASETYPE", arrayOf(meta.releaseType.name.lowercase()))
            meta.mbRecordingId?.let { put("MUSICBRAINZ_TRACKID", arrayOf(it)) }
            meta.mbTrackId?.let { put("MUSICBRAINZ_RELEASETRACKID", arrayOf(it)) }
            meta.mbReleaseId?.let { put("MUSICBRAINZ_ALBUMID", arrayOf(it)) }
            meta.mbReleaseGroupId?.let { put("MUSICBRAINZ_RELEASEGROUPID", arrayOf(it)) }
            meta.mbArtistId?.let { put("MUSICBRAINZ_ARTISTID", arrayOf(it)) }
        }
        val propSaved = TagLib.savePropertyMap(pfd.dup().detachFd(), updated)
        if (!propSaved) return false

        if (coverArtBytes != null && coverArtBytes.isNotEmpty()) {
            val picture = Picture(
                data = coverArtBytes,
                description = "Front Cover",
                pictureType = "Front Cover",
                mimeType = "image/jpeg",
            )
            return TagLib.savePictures(pfd.dup().detachFd(), arrayOf(picture))
        }
        return true
    }

    fun cacheArtworkBytes(bytes: ByteArray): String {
        val hash = sha256Hex(bytes)
        val outFile = File(artworkCacheDir, "$hash.jpg")
        if (!outFile.exists()) {
            outFile.writeBytes(bytes)
        }
        return outFile.absolutePath
    }

    companion object {
        fun parseLeadingInt(raw: String?): Int? {
            if (raw.isNullOrBlank()) return null
            val digits = raw.trim().substringBefore('/').takeWhile { it.isDigit() }
            return digits.toIntOrNull()
        }

        fun parseYear(raw: String?): Int? {
            if (raw.isNullOrBlank()) return null
            val fourDigits = Regex("""\b(19\d{2}|20\d{2})\b""").find(raw)?.value
            return fourDigits?.toIntOrNull()
        }

        fun inferFormatLabel(name: String?, mimeType: String?, bitrateKbps: Int): String {
            val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
            val codec = when {
                ext == "flac" || mimeType?.contains("flac", true) == true -> "FLAC"
                ext == "opus" || mimeType?.contains("opus", true) == true -> "OPUS"
                ext == "m4a" || ext == "mp4" || ext == "aac" || mimeType?.contains("mp4", true) == true -> "M4A"
                ext == "mp3" || mimeType?.contains("mpeg", true) == true -> "MP3"
                ext == "ogg" || ext == "oga" -> "OGG"
                ext == "wav" -> "WAV"
                else -> ext.uppercase().ifBlank { "AUDIO" }
            }
            return if (codec == "FLAC" || codec == "WAV" || bitrateKbps <= 0) codec else "$codec ${bitrateKbps}k"
        }

        private fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }.take(24)
        }
    }
}
