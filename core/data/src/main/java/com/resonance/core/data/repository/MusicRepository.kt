package com.resonance.core.data.repository

import android.net.Uri
import com.resonance.core.data.db.ArtistOverrideEntity
import com.resonance.core.data.db.CachedArtistProfileEntity
import com.resonance.core.data.db.CachedReleaseGroupEntity
import com.resonance.core.data.db.CachedReleaseHierarchyEntity
import com.resonance.core.data.db.LocalLibraryDao
import com.resonance.core.data.db.SafFolderEntity
import com.resonance.core.data.db.WebMetadataDao
import com.resonance.core.data.db.toDomain
import com.resonance.core.data.local.LocalLibraryScanner
import com.resonance.core.data.local.ScanStatus
import com.resonance.core.data.matching.TrackMatchingEngine
import com.resonance.core.data.model.ArchiveAudioFile
import com.resonance.core.data.model.ArchiveAudioItem
import com.resonance.core.data.model.ArchiveCollectionFilter
import com.resonance.core.data.model.LocalAlbumSummary
import com.resonance.core.data.model.LocalArtistSummary
import com.resonance.core.data.model.LocalTrack
import com.resonance.core.data.model.PendingTagMetadata
import com.resonance.core.data.model.PublicRecordingSearchHit
import com.resonance.core.data.model.PublicReleaseSearchHit
import com.resonance.core.data.model.ReleaseType
import com.resonance.core.data.model.WebArtistProfile
import com.resonance.core.data.model.WebReleaseGroup
import com.resonance.core.data.model.WebReleaseHierarchy
import com.resonance.core.data.network.DeezerPublicClient
import com.resonance.core.data.network.InternetArchiveClient
import com.resonance.core.data.network.ItunesSearchClient
import com.resonance.core.data.network.MusicBrainzClient
import com.resonance.core.data.network.RequestPriority
import com.resonance.core.data.network.WikidataWikipediaClient
import com.resonance.core.data.tag.TagLibHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MusicRepository @Inject constructor(
    private val localLibraryDao: LocalLibraryDao,
    private val webMetadataDao: WebMetadataDao,
    private val localScanner: LocalLibraryScanner,
    private val musicBrainzClient: MusicBrainzClient,
    private val wikidataWikipediaClient: WikidataWikipediaClient,
    private val deezerPublicClient: DeezerPublicClient,
    private val itunesSearchClient: ItunesSearchClient,
    private val internetArchiveClient: InternetArchiveClient,
    private val trackMatchingEngine: TrackMatchingEngine,
    private val tagLibHelper: TagLibHelper,
    private val json: Json,
) {
    val scanStatus: StateFlow<ScanStatus> = localScanner.scanStatus

    fun observeAllLocalTracks(): Flow<List<LocalTrack>> =
        localLibraryDao.observeAllTracks().map { entities -> entities.map { it.toDomain() } }

    fun observeSafFolders(): Flow<List<SafFolderEntity>> = localLibraryDao.observeSafFolders()

    fun observeLocalAlbums(): Flow<List<LocalAlbumSummary>> = observeAllLocalTracks().map { tracks ->
        tracks.groupBy { track ->
            "${TrackMatchingEngine.normalizeArtist(track.albumArtist)}::${TrackMatchingEngine.normalizeTitle(track.album)}"
        }.map { (key, albumTracks) ->
            val first = albumTracks.first()
            LocalAlbumSummary(
                albumKey = key,
                title = first.album,
                artistName = first.albumArtist,
                year = albumTracks.mapNotNull { it.year }.maxOrNull(),
                trackCount = albumTracks.size,
                coverPath = albumTracks.firstNotNullOfOrNull { it.artworkPath },
                mbReleaseGroupId = albumTracks.firstNotNullOfOrNull { it.mbReleaseGroupId },
                mbReleaseId = albumTracks.firstNotNullOfOrNull { it.mbReleaseId },
            )
        }.sortedBy { it.title.lowercase() }
    }

    fun observeLocalArtists(): Flow<List<LocalArtistSummary>> = combine(
        observeAllLocalTracks(),
        webMetadataDao.observeArtistOverrides(),
    ) { tracks, overrides ->
        val overrideMap = overrides.associateBy { it.artistKey }
        tracks.groupBy { track ->
            TrackMatchingEngine.normalizeArtist(track.albumArtist)
        }.map { (artistKey, artistTracks) ->
            val displayName = overrideMap[artistKey]?.artistDisplayName
                ?: artistTracks.first().albumArtist
            val albumCount = artistTracks.map { TrackMatchingEngine.normalizeTitle(it.album) }.distinct().size
            val mbid = overrideMap[artistKey]?.mbArtistId
                ?: artistTracks.firstNotNullOfOrNull { it.mbArtistId }
            LocalArtistSummary(
                artistKey = artistKey,
                name = displayName,
                albumCount = albumCount,
                trackCount = artistTracks.size,
                mbArtistId = mbid,
                fallbackCoverPath = artistTracks.firstNotNullOfOrNull { it.artworkPath },
            )
        }.sortedBy { it.name.lowercase() }
    }

    suspend fun rescanLocalLibrary(): Result<Int> = localScanner.scanAll()

    suspend fun addSafFolder(treeUri: Uri): SafFolderEntity {
        val folder = localScanner.addSafFolder(treeUri)
        localScanner.scanAll()
        return folder
    }

    suspend fun removeSafFolder(treeUri: String) {
        localScanner.removeSafFolder(treeUri)
        localScanner.scanAll()
    }

    suspend fun resolveArtistMbid(artistKey: String, artistName: String): String? {
        webMetadataDao.getArtistOverride(artistKey)?.let { return it.mbArtistId }
        val localTracks = localLibraryDao.getAllTracksSnapshot().map { it.toDomain() }
        val taggedMbid = localTracks.firstOrNull {
            TrackMatchingEngine.normalizeArtist(it.albumArtist) == artistKey && !it.mbArtistId.isNullOrBlank()
        }?.mbArtistId
        if (!taggedMbid.isNullOrBlank()) return taggedMbid

        val matches = runCatching {
            musicBrainzClient.searchArtists(artistName, limit = 5, priority = RequestPriority.INTERACTIVE)
        }.getOrDefault(emptyList())
        return matches.firstOrNull()?.mbid
    }

    suspend fun searchArtistCandidates(query: String): List<WebArtistProfile> =
        runCatching {
            musicBrainzClient.searchArtists(query, limit = 12, priority = RequestPriority.USER_ACTION)
        }.getOrDefault(emptyList())

    suspend fun searchPublicReleases(query: String): List<PublicReleaseSearchHit> = withContext(Dispatchers.IO) {
        val hits = musicBrainzClient.searchReleaseGroups(query, limit = 20, priority = RequestPriority.INTERACTIVE)
        val localTracks = localLibraryDao.getAllTracksSnapshot().map { it.toDomain() }
        hits.map { hit ->
            val owned = localTracks.count {
                it.mbReleaseGroupId == hit.releaseGroupMbid ||
                    (TrackMatchingEngine.normalizeTitle(it.album) == TrackMatchingEngine.normalizeTitle(hit.title) &&
                        TrackMatchingEngine.normalizeArtist(it.albumArtist) == TrackMatchingEngine.normalizeArtist(hit.artistName))
            }
            hit.copy(ownedTrackCount = owned)
        }
    }

    suspend fun searchPublicRecordings(query: String): List<PublicRecordingSearchHit> = withContext(Dispatchers.IO) {
        val hits = musicBrainzClient.searchRecordings(query, limit = 20, priority = RequestPriority.INTERACTIVE)
        val localTracks = localLibraryDao.getAllTracksSnapshot().map { it.toDomain() }
        val byRec = localTracks.mapNotNull { t -> t.mbRecordingId?.let { it to t } }.toMap()
        val indexed = localTracks.map { t ->
            TrackMatchingEngine.IndexedLocal(
                track = t,
                normTitle = TrackMatchingEngine.normalizeTitle(t.title),
                normArtist = TrackMatchingEngine.normalizeArtist(t.artist),
                normAlbumArtist = TrackMatchingEngine.normalizeArtist(t.albumArtist),
            )
        }
        hits.map { hit ->
            val slot = com.resonance.core.data.model.WebTrackSlot(
                recordingMbid = hit.recordingMbid,
                trackMbid = null,
                discNumber = 1,
                position = 1,
                numberLabel = "1",
                title = hit.title,
                artistCredits = hit.artistName,
                durationMs = hit.durationMs,
            )
            val matched = trackMatchingEngine.findBestMatch(
                slot = slot,
                releaseArtist = hit.artistName,
                byRecordingId = byRec,
                byTrackId = emptyMap(),
                indexedLocals = indexed,
            )
            hit.copy(localTrack = matched)
        }
    }

    suspend fun searchArchiveAudio(
        query: String,
        filter: ArchiveCollectionFilter,
    ): List<ArchiveAudioItem> =
        internetArchiveClient.searchOpenMusic(query, filter, limit = 25, priority = RequestPriority.INTERACTIVE)

    suspend fun getArchiveItemFiles(identifier: String): List<ArchiveAudioFile> =
        internetArchiveClient.fetchItemAudioFiles(identifier, priority = RequestPriority.INTERACTIVE)

    suspend fun overrideArtistMatch(artistKey: String, displayName: String, newMbid: String) {
        webMetadataDao.upsertArtistOverride(
            ArtistOverrideEntity(
                artistKey = artistKey,
                artistDisplayName = displayName,
                mbArtistId = newMbid,
                updatedAtMs = System.currentTimeMillis(),
            )
        )
    }

    suspend fun getArtistDiscography(
        artistMbid: String,
        forceRefresh: Boolean = false,
    ): ArtistDiscographyResult = withContext(Dispatchers.IO) {
        val cachedProfileEntity = webMetadataDao.getArtistProfile(artistMbid)
        val cachedGroups = webMetadataDao.getReleaseGroupsForArtist(artistMbid)
        val now = System.currentTimeMillis()
        val isFresh = cachedProfileEntity != null &&
            cachedGroups.isNotEmpty() &&
            (now - cachedProfileEntity.fetchedAtMs) < CACHE_TTL_MS

        val profile: WebArtistProfile?
        val releaseGroups: List<WebReleaseGroup>

        if (!forceRefresh && isFresh) {
            profile = json.decodeFromString<WebArtistProfile>(cachedProfileEntity!!.profileJson)
            releaseGroups = cachedGroups.map { json.decodeFromString<WebReleaseGroup>(it.releaseGroupJson) }
        } else {
            val details = runCatching {
                musicBrainzClient.fetchArtistDetails(artistMbid, RequestPriority.INTERACTIVE)
            }.getOrNull()
            val enrichedProfile = details?.let { d ->
                val wiki = runCatching {
                    wikidataWikipediaClient.fetchArtistBioAndPortrait(
                        artistMbid = artistMbid,
                        wikidataQid = d.profile.wikidataQid,
                        wikipediaTitle = d.wikipediaTitle,
                        priority = RequestPriority.INTERACTIVE,
                    )
                }.getOrNull()
                val deezer = if (wiki?.portraitUrl == null) {
                    deezerPublicClient.searchArtistPortrait(d.profile.name, RequestPriority.INTERACTIVE)
                } else null
                d.profile.copy(
                    bioSummary = wiki?.bioSummary,
                    bioSource = wiki?.bioSource,
                    bioUrl = wiki?.bioUrl,
                    portraitUrl = wiki?.portraitUrl ?: deezer?.second,
                    portraitAttribution = wiki?.portraitAttribution ?: if (deezer?.second != null) "Deezer Public API" else null,
                    deezerId = deezer?.first,
                )
            }
            val groups = runCatching {
                musicBrainzClient.fetchAllReleaseGroupsForArtist(artistMbid, RequestPriority.INTERACTIVE)
            }.getOrNull()

            profile = enrichedProfile ?: cachedProfileEntity?.let {
                json.decodeFromString<WebArtistProfile>(it.profileJson)
            }
            releaseGroups = groups ?: cachedGroups.map {
                json.decodeFromString<WebReleaseGroup>(it.releaseGroupJson)
            }

            if (enrichedProfile != null) {
                webMetadataDao.upsertArtistProfile(
                    CachedArtistProfileEntity(
                        mbid = artistMbid,
                        profileJson = json.encodeToString(enrichedProfile),
                        fetchedAtMs = now,
                    )
                )
            }
            if (groups != null) {
                webMetadataDao.deleteReleaseGroupsForArtist(artistMbid)
                webMetadataDao.upsertReleaseGroups(
                    groups.map { rg ->
                        CachedReleaseGroupEntity(
                            mbid = rg.mbid,
                            artistMbid = artistMbid,
                            releaseGroupJson = json.encodeToString(rg),
                            fetchedAtMs = now,
                        )
                    }
                )
            }
        }

        val localTracks = localLibraryDao.getAllTracksSnapshot().map { it.toDomain() }
        val sortedGroups = releaseGroups
            .map { rg ->
                val ownedCount = localTracks.count {
                    it.mbReleaseGroupId == rg.mbid ||
                        TrackMatchingEngine.normalizeTitle(it.album) == TrackMatchingEngine.normalizeTitle(rg.title)
                }
                rg.copy(ownedTrackCount = ownedCount)
            }
            .sortedByDescending { it.firstReleaseDate ?: "" }

        ArtistDiscographyResult(
            profile = profile,
            releaseGroups = sortedGroups,
            localTracks = localTracks.filter {
                it.mbArtistId == artistMbid ||
                    (profile != null && TrackMatchingEngine.normalizeArtist(it.albumArtist) == TrackMatchingEngine.normalizeArtist(profile.name))
            },
        )
    }

    suspend fun getReleaseHierarchy(
        releaseGroupMbid: String,
        artistMbid: String,
        artistName: String,
        releaseType: ReleaseType,
        forceRefresh: Boolean = false,
    ): WebReleaseHierarchy? = withContext(Dispatchers.IO) {
        val cached = webMetadataDao.getReleaseHierarchyByGroup(releaseGroupMbid)
        val now = System.currentTimeMillis()
        val rawHierarchy = if (!forceRefresh && cached != null && (now - cached.fetchedAtMs) < CACHE_TTL_MS) {
            json.decodeFromString<WebReleaseHierarchy>(cached.hierarchyJson)
        } else {
            val fetched = runCatching {
                musicBrainzClient.fetchReleaseHierarchyForGroup(
                    releaseGroupMbid = releaseGroupMbid,
                    artistMbid = artistMbid,
                    artistName = artistName,
                    releaseType = releaseType,
                    priority = RequestPriority.INTERACTIVE,
                )
            }.getOrNull()?.let { raw ->
                val verifiedCaa = raw.coverArtUrl?.let { url ->
                    musicBrainzClient.verifyCoverArtUrl(url, RequestPriority.INTERACTIVE)
                }
                val fallbackCover = verifiedCaa
                    ?: deezerPublicClient.searchAlbumCover(raw.artistName, raw.title, RequestPriority.INTERACTIVE)
                    ?: itunesSearchClient.searchAlbumArtworkUrl(raw.artistName, raw.title, RequestPriority.INTERACTIVE)
                raw.copy(coverArtUrl = fallbackCover ?: raw.coverArtUrl)
            } ?: cached?.let { json.decodeFromString<WebReleaseHierarchy>(it.hierarchyJson) }

            if (fetched != null) {
                webMetadataDao.upsertReleaseHierarchy(
                    CachedReleaseHierarchyEntity(
                        releaseMbid = fetched.releaseMbid,
                        releaseGroupMbid = releaseGroupMbid,
                        hierarchyJson = json.encodeToString(fetched),
                        fetchedAtMs = now,
                    )
                )
            }
            fetched
        } ?: return@withContext null

        val localTracks = localLibraryDao.getAllTracksSnapshot().map { it.toDomain() }
        trackMatchingEngine.overlayOwnedTracks(rawHierarchy, localTracks)
    }

    /**
     * Explicit user-confirmed tag write-back on an existing local file URI.
     */
    suspend fun writeTagsAfterUserConfirmation(
        trackUri: Uri,
        metadata: PendingTagMetadata,
        coverArtBytes: ByteArray?,
    ): Boolean = withContext(Dispatchers.IO) {
        val ok = tagLibHelper.writeMetadataToUri(trackUri, metadata, coverArtBytes)
        if (ok) {
            localScanner.scanAll()
        }
        ok
    }

    companion object {
        private const val CACHE_TTL_MS = 30L * 24L * 60L * 60L * 1000L // 30 days
    }
}

data class ArtistDiscographyResult(
    val profile: WebArtistProfile?,
    val releaseGroups: List<WebReleaseGroup>,
    val localTracks: List<LocalTrack>,
)
