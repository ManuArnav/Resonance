package com.resonance.core.data.model

import kotlinx.serialization.Serializable

enum class ReleaseType {
    ALBUM,
    EP,
    SINGLE,
    COMPILATION,
    LIVE,
    OTHER,
}

enum class PlaybackSource {
    LOCAL_ONLY,
    NOT_OWNED,
}

@Serializable
data class LocalTrack(
    val id: Long,
    val uri: String,
    val filePath: String? = null,
    val title: String,
    val artist: String,
    val albumArtist: String,
    val album: String,
    val discNumber: Int = 1,
    val trackNumber: Int = 0,
    val durationMs: Long = 0L,
    val year: Int? = null,
    val mimeType: String? = null,
    val formatLabel: String = "AUDIO",
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val fileSizeBytes: Long = 0L,
    val artworkPath: String? = null,
    val mbRecordingId: String? = null,
    val mbTrackId: String? = null,
    val mbReleaseId: String? = null,
    val mbReleaseGroupId: String? = null,
    val mbArtistId: String? = null,
    val dateAddedSec: Long = 0L,
    val sourceFolder: String = "MediaStore",
)

data class LocalAlbumSummary(
    val albumKey: String,
    val title: String,
    val artistName: String,
    val year: Int?,
    val trackCount: Int,
    val coverPath: String?,
    val mbReleaseGroupId: String?,
    val mbReleaseId: String?,
)

data class LocalArtistSummary(
    val artistKey: String,
    val name: String,
    val albumCount: Int,
    val trackCount: Int,
    val mbArtistId: String?,
    val portraitUrl: String? = null,
    val fallbackCoverPath: String? = null,
)

@Serializable
data class WebArtistProfile(
    val mbid: String,
    val name: String,
    val sortName: String? = null,
    val disambiguation: String? = null,
    val country: String? = null,
    val beginYear: String? = null,
    val endYear: String? = null,
    val genres: List<String> = emptyList(),
    val bioSummary: String? = null,
    val bioSource: String? = null,
    val bioUrl: String? = null,
    val portraitUrl: String? = null,
    val portraitAttribution: String? = null,
    val deezerId: Long? = null,
    val wikidataQid: String? = null,
    val fetchedAtMs: Long = 0L,
)

@Serializable
data class WebReleaseGroup(
    val mbid: String,
    val artistMbid: String,
    val title: String,
    val releaseType: ReleaseType,
    val secondaryTypes: List<String> = emptyList(),
    val firstReleaseDate: String? = null,
    val coverArtUrl: String? = null,
    val canonicalReleaseMbid: String? = null,
    val ownedTrackCount: Int = 0,
    val totalTrackCount: Int = 0,
)

@Serializable
data class WebTrackSlot(
    val recordingMbid: String,
    val trackMbid: String? = null,
    val discNumber: Int,
    val position: Int,
    val numberLabel: String,
    val title: String,
    val artistCredits: String,
    val durationMs: Long,
    val localTrack: LocalTrack? = null,
) {
    val playbackSource: PlaybackSource
        get() = if (localTrack != null) PlaybackSource.LOCAL_ONLY else PlaybackSource.NOT_OWNED
}

@Serializable
data class WebMedium(
    val position: Int,
    val format: String? = null,
    val title: String? = null,
    val tracks: List<WebTrackSlot> = emptyList(),
)

@Serializable
data class WebReleaseHierarchy(
    val releaseMbid: String,
    val releaseGroupMbid: String,
    val title: String,
    val artistName: String,
    val artistMbid: String,
    val releaseType: ReleaseType,
    val date: String? = null,
    val label: String? = null,
    val country: String? = null,
    val coverArtUrl: String? = null,
    val mediums: List<WebMedium> = emptyList(),
    val fetchedAtMs: Long = 0L,
)

enum class SoulseekMode {
    SLSKD,
    NATIVE_P2P,
}

enum class PreferredAudioFormat {
    FLAC,
    MP3_320,
    ANY,
}

enum class ThemePreference {
    SYSTEM,
    LIGHT,
    DARK,
}

@Serializable
data class PendingTagMetadata(
    val title: String,
    val artist: String,
    val albumArtist: String,
    val album: String,
    val discNumber: Int = 1,
    val trackNumber: Int = 0,
    val year: String? = null,
    val releaseType: ReleaseType = ReleaseType.ALBUM,
    val mbRecordingId: String? = null,
    val mbTrackId: String? = null,
    val mbReleaseId: String? = null,
    val mbReleaseGroupId: String? = null,
    val mbArtistId: String? = null,
    val coverArtUrl: String? = null,
)

@Serializable
data class SeekSearchResult(
    val id: String,
    val username: String,
    val remotePath: String,
    val fileName: String,
    val folderPath: String,
    val fileSizeBytes: Long,
    val extension: String,
    val bitrateKbps: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val durationSec: Int? = null,
    val hasFreeSlot: Boolean = false,
    val queueLength: Int = Int.MAX_VALUE,
    val uploadSpeedBytesPerSec: Long = 0L,
    val qualityScore: Int = 0,
)

@Serializable
data class RemoteShareEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L,
    val extension: String = "",
    val bitrateKbps: Int? = null,
    val durationSec: Int? = null,
    val children: List<RemoteShareEntry> = emptyList(),
)

enum class DownloadStatus {
    QUEUED,
    CONNECTING,
    DOWNLOADING,
    PAUSED,
    VERIFYING_TAGGING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

@Serializable
data class SeekDownloadTask(
    val taskId: String,
    val backendMode: SoulseekMode,
    val isDirectArchive: Boolean = false,
    val remoteTransferId: String? = null,
    val username: String,
    val remotePath: String,
    val fileName: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val status: DownloadStatus,
    val queuePosition: Int? = null,
    val errorMessage: String? = null,
    val localPartPath: String? = null,
    val targetMetadata: PendingTagMetadata? = null,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
) {
    val progress: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

sealed interface SeekConnectionState {
    data object Disconnected : SeekConnectionState
    data object Connecting : SeekConnectionState
    data class Connected(val identity: String, val listeningPort: Int? = null) : SeekConnectionState
    data class Error(val message: String) : SeekConnectionState
}

@Serializable
data class PublicReleaseSearchHit(
    val releaseGroupMbid: String,
    val title: String,
    val artistMbid: String,
    val artistName: String,
    val releaseType: ReleaseType,
    val firstReleaseDate: String? = null,
    val coverArtUrl: String? = null,
    val ownedTrackCount: Int = 0,
)

@Serializable
data class PublicRecordingSearchHit(
    val recordingMbid: String,
    val title: String,
    val artistMbid: String,
    val artistName: String,
    val releaseGroupMbid: String? = null,
    val releaseTitle: String? = null,
    val releaseType: ReleaseType = ReleaseType.ALBUM,
    val durationMs: Long = 0L,
    val localTrack: LocalTrack? = null,
)

enum class ArchiveCollectionFilter(val label: String, val luceneClause: String?) {
    ALL_OPEN("All Open Audio", "(collection:opensource_audio OR collection:netlabels OR collection:etree OR collection:78rpm)"),
    NETLABELS("Netlabels", "collection:netlabels"),
    LIVE_CONCERTS("Live Concerts", "collection:etree"),
    PUBLIC_DOMAIN_78("Public Domain 78rpm", "collection:78rpm"),
}

@Serializable
data class ArchiveAudioItem(
    val identifier: String,
    val title: String,
    val creator: String,
    val collection: String? = null,
    val year: String? = null,
    val downloadsCount: Long = 0L,
    val licenseUrl: String? = null,
)

@Serializable
data class ArchiveAudioFile(
    val identifier: String,
    val fileName: String,
    val downloadUrl: String,
    val formatLabel: String,
    val sizeBytes: Long,
    val durationSec: Int? = null,
    val trackTitle: String? = null,
)
