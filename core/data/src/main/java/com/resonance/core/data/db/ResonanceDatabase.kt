package com.resonance.core.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        LocalTrackEntity::class,
        SafFolderEntity::class,
        ArtistOverrideEntity::class,
        CachedArtistProfileEntity::class,
        CachedReleaseGroupEntity::class,
        CachedReleaseHierarchyEntity::class,
        SeekDownloadEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class ResonanceDatabase : RoomDatabase() {
    abstract fun localLibraryDao(): LocalLibraryDao
    abstract fun webMetadataDao(): WebMetadataDao
    abstract fun seekDownloadDao(): SeekDownloadDao
}
