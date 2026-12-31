package com.resonance.core.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "local_tracks",
    indices = [
        Index("uri", unique = true),
        Index("artist"),
        Index("albumArtist"),
        Index("album"),
        Index("mbRecordingId"),
        Index("mbArtistId"),
    ],
)
data class LocalTrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val uri: String,
    val filePath: String?,
    val title: String,
    val artist: String,
    val albumArtist: String,
    val album: String,
    val discNumber: Int,
    val trackNumber: Int,
    val durationMs: Long,
    val year: Int?,
    val mimeType: String?,
    val formatLabel: String,
    val bitrateKbps: Int,
    val sampleRateHz: Int,
    val fileSizeBytes: Long,
    val artworkPath: String?,
    val mbRecordingId: String?,
    val mbTrackId: String?,
    val mbReleaseId: String?,
    val mbReleaseGroupId: String?,
    val mbArtistId: String?,
    val dateAddedSec: Long,
    val sourceFolder: String,
    val lastScannedAtMs: Long,
)

@Entity(tableName = "saf_folders")
data class SafFolderEntity(
    @PrimaryKey val treeUri: String,
    val displayName: String,
    val addedAtMs: Long,
)

@Entity(tableName = "artist_overrides")
data class ArtistOverrideEntity(
    @PrimaryKey val artistKey: String,
    val artistDisplayName: String,
    val mbArtistId: String,
    val updatedAtMs: Long,
)

@Entity(tableName = "cached_artist_profiles")
data class CachedArtistProfileEntity(
    @PrimaryKey val mbid: String,
    val profileJson: String,
    val fetchedAtMs: Long,
)

@Entity(
    tableName = "cached_release_groups",
    indices = [Index("artistMbid")],
)
data class CachedReleaseGroupEntity(
    @PrimaryKey val mbid: String,
    val artistMbid: String,
    val releaseGroupJson: String,
    val fetchedAtMs: Long,
)

@Entity(
    tableName = "cached_release_hierarchies",
    indices = [Index("releaseGroupMbid")],
)
data class CachedReleaseHierarchyEntity(
    @PrimaryKey val releaseMbid: String,
    val releaseGroupMbid: String,
    val hierarchyJson: String,
    val fetchedAtMs: Long,
)

@Entity(tableName = "seek_downloads")
data class SeekDownloadEntity(
    @PrimaryKey val taskId: String,
    val backendMode: String,
    val remoteTransferId: String?,
    val username: String,
    val remotePath: String,
    val fileName: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val status: String,
    val queuePosition: Int?,
    val errorMessage: String?,
    val localPartPath: String?,
    val targetMetadataJson: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)
