package com.resonance.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LocalLibraryDao {
    @Query("SELECT * FROM local_tracks ORDER BY title COLLATE NOCASE ASC")
    fun observeAllTracks(): Flow<List<LocalTrackEntity>>

    @Query("SELECT * FROM local_tracks")
    suspend fun getAllTracksSnapshot(): List<LocalTrackEntity>

    @Query("SELECT * FROM local_tracks WHERE id = :id")
    suspend fun getTrackById(id: Long): LocalTrackEntity?

    @Query("SELECT * FROM local_tracks WHERE uri = :uri")
    suspend fun getTrackByUri(uri: String): LocalTrackEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(tracks: List<LocalTrackEntity>)

    @Query("DELETE FROM local_tracks WHERE lastScannedAtMs < :cutoffMs")
    suspend fun deleteStaleTracks(cutoffMs: Long)

    @Query("SELECT * FROM saf_folders ORDER BY addedAtMs DESC")
    fun observeSafFolders(): Flow<List<SafFolderEntity>>

    @Query("SELECT * FROM saf_folders")
    suspend fun getSafFoldersSnapshot(): List<SafFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSafFolder(folder: SafFolderEntity)

    @Query("DELETE FROM saf_folders WHERE treeUri = :treeUri")
    suspend fun deleteSafFolder(treeUri: String)
}

@Dao
interface WebMetadataDao {
    @Query("SELECT * FROM artist_overrides WHERE artistKey = :artistKey")
    suspend fun getArtistOverride(artistKey: String): ArtistOverrideEntity?

    @Query("SELECT * FROM artist_overrides")
    fun observeArtistOverrides(): Flow<List<ArtistOverrideEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArtistOverride(override: ArtistOverrideEntity)

    @Query("DELETE FROM artist_overrides WHERE artistKey = :artistKey")
    suspend fun deleteArtistOverride(artistKey: String)

    @Query("SELECT * FROM cached_artist_profiles WHERE mbid = :mbid")
    suspend fun getArtistProfile(mbid: String): CachedArtistProfileEntity?

    @Query("SELECT * FROM cached_artist_profiles WHERE mbid = :mbid")
    fun observeArtistProfile(mbid: String): Flow<CachedArtistProfileEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArtistProfile(profile: CachedArtistProfileEntity)

    @Query("SELECT * FROM cached_release_groups WHERE artistMbid = :artistMbid")
    suspend fun getReleaseGroupsForArtist(artistMbid: String): List<CachedReleaseGroupEntity>

    @Query("SELECT * FROM cached_release_groups WHERE artistMbid = :artistMbid")
    fun observeReleaseGroupsForArtist(artistMbid: String): Flow<List<CachedReleaseGroupEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReleaseGroups(groups: List<CachedReleaseGroupEntity>)

    @Query("DELETE FROM cached_release_groups WHERE artistMbid = :artistMbid")
    suspend fun deleteReleaseGroupsForArtist(artistMbid: String)

    @Query("SELECT * FROM cached_release_hierarchies WHERE releaseGroupMbid = :rgMbid LIMIT 1")
    suspend fun getReleaseHierarchyByGroup(rgMbid: String): CachedReleaseHierarchyEntity?

    @Query("SELECT * FROM cached_release_hierarchies WHERE releaseMbid = :releaseMbid LIMIT 1")
    suspend fun getReleaseHierarchyByRelease(releaseMbid: String): CachedReleaseHierarchyEntity?

    @Query("SELECT * FROM cached_release_hierarchies WHERE releaseGroupMbid = :rgMbid LIMIT 1")
    fun observeReleaseHierarchyByGroup(rgMbid: String): Flow<CachedReleaseHierarchyEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReleaseHierarchy(hierarchy: CachedReleaseHierarchyEntity)
}

@Dao
interface SeekDownloadDao {
    @Query("SELECT * FROM seek_downloads ORDER BY createdAtMs DESC")
    fun observeAllDownloads(): Flow<List<SeekDownloadEntity>>

    @Query("SELECT * FROM seek_downloads WHERE taskId = :taskId")
    suspend fun getDownload(taskId: String): SeekDownloadEntity?

    @Query("SELECT * FROM seek_downloads WHERE status IN ('QUEUED', 'CONNECTING', 'DOWNLOADING', 'PAUSED')")
    suspend fun getActiveOrPausedDownloads(): List<SeekDownloadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDownload(download: SeekDownloadEntity)

    @Query("DELETE FROM seek_downloads WHERE taskId = :taskId")
    suspend fun deleteDownload(taskId: String)
}
