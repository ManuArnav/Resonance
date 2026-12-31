package com.resonance.core.data.network

import com.resonance.core.data.model.PublicRecordingSearchHit
import com.resonance.core.data.model.PublicReleaseSearchHit
import com.resonance.core.data.model.ReleaseType
import com.resonance.core.data.model.WebArtistProfile
import com.resonance.core.data.model.WebMedium
import com.resonance.core.data.model.WebReleaseGroup
import com.resonance.core.data.model.WebReleaseHierarchy
import com.resonance.core.data.model.WebTrackSlot
import com.resonance.core.data.prefs.UserPreferencesRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MusicBrainzClient @Inject constructor(
    private val httpClient: HttpClient,
    private val rateLimiter: ApiRateLimiter,
    private val preferencesRepository: UserPreferencesRepository,
    private val json: Json,
) {
    internal var baseUrl: String = "https://musicbrainz.org/ws/2"
    internal var coverArtBaseUrl: String = "https://coverartarchive.org"
    internal var contactEmailOverride: String? = null

    private suspend fun userAgent(): String {
        val email = contactEmailOverride ?: preferencesRepository.preferences.first().contactEmail.ifBlank {
            "resonance-android@users.noreply.github.com"
        }
        return "Resonance/0.1.0 ( $email )"
    }

    private suspend fun getJsonText(
        provider: ApiProvider,
        dedupeKey: String,
        priority: RequestPriority,
        url: String,
        params: Map<String, String> = emptyMap(),
    ): String = rateLimiter.execute(provider, dedupeKey, priority) {
        val ua = userAgent()
        val response: HttpResponse = httpClient.get(url) {
            header(HttpHeaders.UserAgent, ua)
            header(HttpHeaders.Accept, "application/json")
            params.forEach { (k, v) -> parameter(k, v) }
        }
        when (response.status) {
            HttpStatusCode.TooManyRequests, HttpStatusCode.ServiceUnavailable -> {
                val retryAfter = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
                throw ApiRateLimitedException(provider, response.status.value, retryAfter)
            }
            else -> {
                if (response.status.value !in 200..299) {
                    throw IllegalStateException("HTTP ${response.status.value} from $url")
                }
                response.bodyAsText()
            }
        }
    }

    suspend fun searchArtists(
        query: String,
        limit: Int = 8,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): List<WebArtistProfile> {
        val cleanQuery = query.trim().replace("\"", "")
        if (cleanQuery.isBlank()) return emptyList()
        val body = getJsonText(
            provider = ApiProvider.MUSICBRAINZ,
            dedupeKey = "artist_search:${cleanQuery.lowercase()}:$limit",
            priority = priority,
            url = "$baseUrl/artist/",
            params = mapOf(
                "query" to "artist:\"$cleanQuery\"",
                "limit" to limit.toString(),
                "fmt" to "json",
            ),
        )
        val dto = json.decodeFromString<MbArtistSearchResponse>(body)
        return dto.artists.map { it.toProfile() }
    }

    suspend fun searchReleaseGroups(
        query: String,
        limit: Int = 20,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): List<PublicReleaseSearchHit> {
        val clean = sanitizeLuceneQuery(query)
        if (clean.isBlank()) return emptyList()
        val body = getJsonText(
            provider = ApiProvider.MUSICBRAINZ,
            dedupeKey = "rg_search:${clean.lowercase()}:$limit",
            priority = priority,
            url = "$baseUrl/release-group/",
            params = mapOf(
                "query" to clean,
                "limit" to limit.toString(),
                "fmt" to "json",
            ),
        )
        val dto = json.decodeFromString<MbReleaseGroupSearchResponse>(body)
        return dto.releaseGroups.map { rg ->
            val primaryArtist = rg.artistCredit.firstOrNull()?.artist
            val artistName = formatArtistCredits(rg.artistCredit).ifBlank { "Unknown Artist" }
            PublicReleaseSearchHit(
                releaseGroupMbid = rg.id,
                title = rg.title,
                artistMbid = primaryArtist?.id.orEmpty(),
                artistName = artistName,
                releaseType = classifyReleaseType(rg.primaryType, rg.secondaryTypes),
                firstReleaseDate = rg.firstReleaseDate?.takeIf { it.isNotBlank() },
                coverArtUrl = "$coverArtBaseUrl/release-group/${rg.id}/front-500",
            )
        }
    }

    suspend fun searchRecordings(
        query: String,
        limit: Int = 20,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): List<PublicRecordingSearchHit> {
        val clean = sanitizeLuceneQuery(query)
        if (clean.isBlank()) return emptyList()
        val body = getJsonText(
            provider = ApiProvider.MUSICBRAINZ,
            dedupeKey = "rec_search:${clean.lowercase()}:$limit",
            priority = priority,
            url = "$baseUrl/recording/",
            params = mapOf(
                "query" to clean,
                "limit" to limit.toString(),
                "fmt" to "json",
            ),
        )
        val dto = json.decodeFromString<MbRecordingSearchResponse>(body)
        return dto.recordings.map { rec ->
            val primaryArtist = rec.artistCredit.firstOrNull()?.artist
            val artistName = formatArtistCredits(rec.artistCredit).ifBlank { "Unknown Artist" }
            val firstRelease = rec.releases.firstOrNull {
                it.status.equals("Official", ignoreCase = true)
            } ?: rec.releases.firstOrNull()
            val rg = firstRelease?.releaseGroup
            PublicRecordingSearchHit(
                recordingMbid = rec.id,
                title = rec.title,
                artistMbid = primaryArtist?.id.orEmpty(),
                artistName = artistName,
                releaseGroupMbid = rg?.id,
                releaseTitle = rg?.title ?: firstRelease?.title,
                releaseType = classifyReleaseType(rg?.primaryType, rg?.secondaryTypes.orEmpty()),
                durationMs = rec.length ?: 0L,
            )
        }
    }

    suspend fun fetchArtistDetails(
        artistMbid: String,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): ArtistDetailsResult {
        val body = getJsonText(
            provider = ApiProvider.MUSICBRAINZ,
            dedupeKey = "artist_detail:$artistMbid",
            priority = priority,
            url = "$baseUrl/artist/$artistMbid",
            params = mapOf(
                "inc" to "url-rels+genres",
                "fmt" to "json",
            ),
        )
        val dto = json.decodeFromString<MbArtistDto>(body)
        var wikidataQid: String? = null
        var wikipediaTitle: String? = null
        for (rel in dto.relations) {
            val resource = rel.url?.resource ?: continue
            if (rel.type.equals("wikidata", ignoreCase = true) || resource.contains("wikidata.org/wiki/")) {
                wikidataQid = resource.substringAfterLast('/').takeIf { it.startsWith("Q") }
            }
            if (rel.type.equals("wikipedia", ignoreCase = true) || resource.contains("wikipedia.org/wiki/")) {
                wikipediaTitle = resource.substringAfter("/wiki/").takeIf { it.isNotBlank() }
            }
        }
        return ArtistDetailsResult(
            profile = dto.toProfile(wikidataQid = wikidataQid),
            wikipediaTitle = wikipediaTitle,
        )
    }

    /**
     * Pages through MusicBrainz release-groups (up to 100 per request) so full artist
     * discographies (Albums, EPs, Singles, Compilations, Live) are retrieved completely.
     */
    suspend fun fetchAllReleaseGroupsForArtist(
        artistMbid: String,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): List<WebReleaseGroup> {
        val allGroups = mutableListOf<WebReleaseGroup>()
        var offset = 0
        val pageSize = 100
        while (true) {
            val body = getJsonText(
                provider = ApiProvider.MUSICBRAINZ,
                dedupeKey = "rg_page:$artistMbid:$offset",
                priority = priority,
                url = "$baseUrl/release-group",
                params = mapOf(
                    "artist" to artistMbid,
                    "limit" to pageSize.toString(),
                    "offset" to offset.toString(),
                    "fmt" to "json",
                ),
            )
            val dto = json.decodeFromString<MbReleaseGroupListResponse>(body)
            val mapped = dto.releaseGroups.map { rg ->
                val releaseType = classifyReleaseType(rg.primaryType, rg.secondaryTypes)
                WebReleaseGroup(
                    mbid = rg.id,
                    artistMbid = artistMbid,
                    title = rg.title,
                    releaseType = releaseType,
                    secondaryTypes = rg.secondaryTypes,
                    firstReleaseDate = rg.firstReleaseDate?.takeIf { it.isNotBlank() },
                    coverArtUrl = "$coverArtBaseUrl/release-group/${rg.id}/front-500",
                )
            }
            allGroups += mapped
            val total = dto.releaseGroupCount
            offset += dto.releaseGroups.size
            if (dto.releaseGroups.isEmpty() || offset >= total) break
        }
        return allGroups.distinctBy { it.mbid }
    }

    suspend fun fetchReleaseHierarchyForGroup(
        releaseGroupMbid: String,
        artistMbid: String,
        artistName: String,
        releaseType: ReleaseType,
        expectedTrackCount: Int? = null,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): WebReleaseHierarchy? {
        val rgBody = getJsonText(
            provider = ApiProvider.MUSICBRAINZ,
            dedupeKey = "rg_releases:$releaseGroupMbid",
            priority = priority,
            url = "$baseUrl/release-group/$releaseGroupMbid",
            params = mapOf(
                "inc" to "releases+media",
                "fmt" to "json",
            ),
        )
        val rgDto = json.decodeFromString<MbReleaseGroupLookupDto>(rgBody)
        val canonicalRelease = pickCanonicalRelease(rgDto.releases, expectedTrackCount) ?: return null
        return fetchReleaseHierarchyByReleaseId(
            releaseMbid = canonicalRelease.id,
            releaseGroupMbid = releaseGroupMbid,
            artistMbid = artistMbid,
            artistName = artistName,
            releaseType = releaseType,
            priority = priority,
        )
    }

    suspend fun fetchReleaseHierarchyByReleaseId(
        releaseMbid: String,
        releaseGroupMbid: String,
        artistMbid: String,
        artistName: String,
        releaseType: ReleaseType,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): WebReleaseHierarchy {
        val body = getJsonText(
            provider = ApiProvider.MUSICBRAINZ,
            dedupeKey = "release_detail:$releaseMbid",
            priority = priority,
            url = "$baseUrl/release/$releaseMbid",
            params = mapOf(
                "inc" to "recordings+media+artist-credits+labels",
                "fmt" to "json",
            ),
        )
        val dto = json.decodeFromString<MbReleaseDetailDto>(body)
        val hasFrontCover = dto.coverArtArchive?.front == true
        val coverUrl = if (hasFrontCover) {
            "$coverArtBaseUrl/release/${dto.id}/front-500"
        } else {
            "$coverArtBaseUrl/release-group/$releaseGroupMbid/front-500"
        }

        val mediums = dto.media.sortedBy { it.position }.map { medium ->
            val tracks = medium.tracks.sortedBy { it.position }.map { tr ->
                val credits = formatArtistCredits(tr.recording?.artistCredit ?: dto.artistCredit)
                WebTrackSlot(
                    recordingMbid = tr.recording?.id ?: tr.id,
                    trackMbid = tr.id,
                    discNumber = medium.position,
                    position = tr.position,
                    numberLabel = tr.number.ifBlank { tr.position.toString() },
                    title = tr.title.ifBlank { tr.recording?.title ?: "Untitled Track" },
                    artistCredits = credits.ifBlank { artistName },
                    durationMs = tr.length ?: tr.recording?.length ?: 0L,
                )
            }
            WebMedium(
                position = medium.position,
                format = medium.format,
                title = medium.title?.takeIf { it.isNotBlank() },
                tracks = tracks,
            )
        }

        val labelName = dto.labelInfo.firstOrNull()?.label?.name
        val resolvedArtistName = formatArtistCredits(dto.artistCredit).ifBlank { artistName }
        return WebReleaseHierarchy(
            releaseMbid = dto.id,
            releaseGroupMbid = releaseGroupMbid,
            title = dto.title,
            artistName = resolvedArtistName,
            artistMbid = artistMbid,
            releaseType = releaseType,
            date = dto.date?.takeIf { it.isNotBlank() },
            label = labelName,
            country = dto.country?.takeIf { it.isNotBlank() },
            coverArtUrl = coverUrl,
            mediums = mediums,
            fetchedAtMs = System.currentTimeMillis(),
        )
    }

    suspend fun verifyCoverArtUrl(
        candidateUrl: String,
        priority: RequestPriority = RequestPriority.BACKGROUND,
    ): String? {
        return runCatching {
            rateLimiter.execute(
                provider = ApiProvider.COVER_ART_ARCHIVE,
                dedupeKey = "caa_head:$candidateUrl",
                priority = priority,
            ) {
                val ua = userAgent()
                val response = httpClient.head(candidateUrl) {
                    header(HttpHeaders.UserAgent, ua)
                }
                if (response.status.value in 200..399) candidateUrl else null
            }
        }.getOrNull()
    }

    companion object {
        fun classifyReleaseType(primaryType: String?, secondaryTypes: List<String>): ReleaseType {
            val secondaryLower = secondaryTypes.map { it.lowercase() }.toSet()
            return when {
                "live" in secondaryLower -> ReleaseType.LIVE
                "compilation" in secondaryLower -> ReleaseType.COMPILATION
                "remix" in secondaryLower || "soundtrack" in secondaryLower || "dj-mix" in secondaryLower ->
                    ReleaseType.COMPILATION
                primaryType.equals("Album", ignoreCase = true) -> ReleaseType.ALBUM
                primaryType.equals("EP", ignoreCase = true) -> ReleaseType.EP
                primaryType.equals("Single", ignoreCase = true) -> ReleaseType.SINGLE
                else -> ReleaseType.OTHER
            }
        }

        fun pickCanonicalRelease(
            releases: List<MbReleaseSummaryDto>,
            expectedTrackCount: Int?,
        ): MbReleaseSummaryDto? {
            if (releases.isEmpty()) return null
            return releases.maxByOrNull { r ->
                var score = 0
                if (r.status.equals("Official", ignoreCase = true)) score += 100
                if (r.coverArtArchive?.front == true) score += 25
                val formats = r.media.mapNotNull { it.format?.lowercase() }
                if (formats.any { it.contains("digital") || it.contains("cd") }) score += 20
                val trackTotal = r.media.sumOf { it.trackCount }
                if (expectedTrackCount != null && expectedTrackCount > 0 && trackTotal == expectedTrackCount) {
                    score += 30
                }
                if (!r.date.isNullOrBlank()) score += 5
                score
            }
        }

        private fun sanitizeLuceneQuery(raw: String): String =
            raw.trim().replace(Regex("""[+\-&|!(){}\[\]^"~*?:\\/]"""), " ").replace(Regex("""\s+"""), " ").trim()

        private fun formatArtistCredits(credits: List<MbArtistCreditDto>): String {
            if (credits.isEmpty()) return ""
            return buildString {
                credits.forEach { credit ->
                    append(credit.name.ifBlank { credit.artist?.name.orEmpty() })
                    if (!credit.joinphrase.isNullOrEmpty()) append(credit.joinphrase)
                }
            }.trim()
        }
    }
}

data class ArtistDetailsResult(
    val profile: WebArtistProfile,
    val wikipediaTitle: String?,
)

@Serializable
data class MbArtistSearchResponse(
    val artists: List<MbArtistDto> = emptyList(),
)

@Serializable
data class MbArtistDto(
    val id: String,
    val name: String,
    @SerialName("sort-name") val sortName: String? = null,
    val disambiguation: String? = null,
    val country: String? = null,
    @SerialName("life-span") val lifeSpan: MbLifeSpanDto? = null,
    val genres: List<MbGenreDto> = emptyList(),
    val relations: List<MbRelationDto> = emptyList(),
) {
    fun toProfile(wikidataQid: String? = null): WebArtistProfile = WebArtistProfile(
        mbid = id,
        name = name,
        sortName = sortName,
        disambiguation = disambiguation?.takeIf { it.isNotBlank() },
        country = country?.takeIf { it.isNotBlank() },
        beginYear = lifeSpan?.begin?.take(4),
        endYear = lifeSpan?.end?.take(4),
        genres = genres.sortedByDescending { it.count }.take(6).map { it.name },
        wikidataQid = wikidataQid,
        fetchedAtMs = System.currentTimeMillis(),
    )
}

@Serializable
data class MbLifeSpanDto(
    val begin: String? = null,
    val end: String? = null,
)

@Serializable
data class MbGenreDto(
    val name: String,
    val count: Int = 0,
)

@Serializable
data class MbRelationDto(
    val type: String? = null,
    val url: MbUrlResourceDto? = null,
)

@Serializable
data class MbUrlResourceDto(
    val resource: String? = null,
)

@Serializable
data class MbReleaseGroupListResponse(
    @SerialName("release-group-count") val releaseGroupCount: Int = 0,
    @SerialName("release-groups") val releaseGroups: List<MbReleaseGroupDto> = emptyList(),
)

@Serializable
data class MbReleaseGroupDto(
    val id: String,
    val title: String,
    @SerialName("primary-type") val primaryType: String? = null,
    @SerialName("secondary-types") val secondaryTypes: List<String> = emptyList(),
    @SerialName("first-release-date") val firstReleaseDate: String? = null,
)

@Serializable
data class MbReleaseGroupLookupDto(
    val id: String,
    val title: String,
    val releases: List<MbReleaseSummaryDto> = emptyList(),
)

@Serializable
data class MbReleaseSummaryDto(
    val id: String,
    val title: String = "",
    val status: String? = null,
    val date: String? = null,
    val country: String? = null,
    @SerialName("cover-art-archive") val coverArtArchive: MbCoverArtFlagsDto? = null,
    val media: List<MbMediumSummaryDto> = emptyList(),
)

@Serializable
data class MbMediumSummaryDto(
    val position: Int = 1,
    val format: String? = null,
    @SerialName("track-count") val trackCount: Int = 0,
)

@Serializable
data class MbCoverArtFlagsDto(
    val front: Boolean = false,
    val back: Boolean = false,
)

@Serializable
data class MbReleaseDetailDto(
    val id: String,
    val title: String,
    val date: String? = null,
    val country: String? = null,
    @SerialName("cover-art-archive") val coverArtArchive: MbCoverArtFlagsDto? = null,
    @SerialName("artist-credit") val artistCredit: List<MbArtistCreditDto> = emptyList(),
    @SerialName("label-info") val labelInfo: List<MbLabelInfoDto> = emptyList(),
    val media: List<MbMediumDetailDto> = emptyList(),
)

@Serializable
data class MbLabelInfoDto(
    val label: MbLabelDto? = null,
)

@Serializable
data class MbLabelDto(
    val name: String? = null,
)

@Serializable
data class MbMediumDetailDto(
    val position: Int = 1,
    val format: String? = null,
    val title: String? = null,
    val tracks: List<MbTrackDto> = emptyList(),
)

@Serializable
data class MbTrackDto(
    val id: String,
    val position: Int = 1,
    val number: String = "",
    val title: String = "",
    val length: Long? = null,
    val recording: MbRecordingDto? = null,
)

@Serializable
data class MbRecordingDto(
    val id: String,
    val title: String = "",
    val length: Long? = null,
    @SerialName("artist-credit") val artistCredit: List<MbArtistCreditDto> = emptyList(),
)

@Serializable
data class MbArtistCreditDto(
    val name: String = "",
    val joinphrase: String? = null,
    val artist: MbArtistRefDto? = null,
)

@Serializable
data class MbArtistRefDto(
    val id: String,
    val name: String,
)

@Serializable
data class MbReleaseGroupSearchResponse(
    @SerialName("release-groups") val releaseGroups: List<MbReleaseGroupSearchItemDto> = emptyList(),
)

@Serializable
data class MbReleaseGroupSearchItemDto(
    val id: String,
    val title: String,
    @SerialName("primary-type") val primaryType: String? = null,
    @SerialName("secondary-types") val secondaryTypes: List<String> = emptyList(),
    @SerialName("first-release-date") val firstReleaseDate: String? = null,
    @SerialName("artist-credit") val artistCredit: List<MbArtistCreditDto> = emptyList(),
)

@Serializable
data class MbRecordingSearchResponse(
    val recordings: List<MbRecordingSearchItemDto> = emptyList(),
)

@Serializable
data class MbRecordingSearchItemDto(
    val id: String,
    val title: String = "",
    val length: Long? = null,
    @SerialName("artist-credit") val artistCredit: List<MbArtistCreditDto> = emptyList(),
    val releases: List<MbRecordingReleaseRefDto> = emptyList(),
)

@Serializable
data class MbRecordingReleaseRefDto(
    val id: String = "",
    val title: String = "",
    val status: String? = null,
    @SerialName("release-group") val releaseGroup: MbReleaseGroupDto? = null,
)
