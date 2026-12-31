package com.resonance.core.data.network

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DeezerPublicClient @Inject constructor(
    private val httpClient: HttpClient,
    private val rateLimiter: ApiRateLimiter,
    private val json: Json,
) {
    internal var baseUrl: String = "https://api.deezer.com"

    suspend fun searchArtistPortrait(
        artistName: String,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): Pair<Long, String?>? = runCatching {
        val clean = artistName.trim()
        if (clean.isBlank()) return@runCatching null
        rateLimiter.execute(
            provider = ApiProvider.DEEZER,
            dedupeKey = "dz_artist:${clean.lowercase()}",
            priority = priority,
        ) {
            val resp = httpClient.get("$baseUrl/search/artist") {
                parameter("q", clean)
                parameter("limit", "3")
            }
            if (resp.status == HttpStatusCode.TooManyRequests) {
                throw ApiRateLimitedException(ApiProvider.DEEZER, 429)
            }
            if (resp.status.value !in 200..299) return@execute null
            val dto = json.decodeFromString<DeezerArtistSearchDto>(resp.bodyAsText())
            val best = dto.data.firstOrNull { it.name.equals(clean, ignoreCase = true) }
                ?: dto.data.firstOrNull()
                ?: return@execute null
            best.id to (best.pictureXl ?: best.pictureBig ?: best.pictureMedium)
        }
    }.getOrNull()

    suspend fun searchAlbumCover(
        artistName: String,
        albumTitle: String,
        priority: RequestPriority = RequestPriority.BACKGROUND,
    ): String? = runCatching {
        val q = "$artistName $albumTitle".trim()
        if (q.isBlank()) return@runCatching null
        rateLimiter.execute(
            provider = ApiProvider.DEEZER,
            dedupeKey = "dz_album:${q.lowercase()}",
            priority = priority,
        ) {
            val resp = httpClient.get("$baseUrl/search/album") {
                parameter("q", q)
                parameter("limit", "3")
            }
            if (resp.status == HttpStatusCode.TooManyRequests) {
                throw ApiRateLimitedException(ApiProvider.DEEZER, 429)
            }
            if (resp.status.value !in 200..299) return@execute null
            val dto = json.decodeFromString<DeezerAlbumSearchDto>(resp.bodyAsText())
            val first = dto.data.firstOrNull() ?: return@execute null
            first.coverXl ?: first.coverBig ?: first.coverMedium
        }
    }.getOrNull()
}

@Serializable
private data class DeezerArtistSearchDto(
    val data: List<DeezerArtistItemDto> = emptyList(),
)

@Serializable
private data class DeezerArtistItemDto(
    val id: Long,
    val name: String = "",
    @SerialName("picture_medium") val pictureMedium: String? = null,
    @SerialName("picture_big") val pictureBig: String? = null,
    @SerialName("picture_xl") val pictureXl: String? = null,
)

@Serializable
private data class DeezerAlbumSearchDto(
    val data: List<DeezerAlbumItemDto> = emptyList(),
)

@Serializable
private data class DeezerAlbumItemDto(
    val id: Long,
    val title: String = "",
    @SerialName("cover_medium") val coverMedium: String? = null,
    @SerialName("cover_big") val coverBig: String? = null,
    @SerialName("cover_xl") val coverXl: String? = null,
)
