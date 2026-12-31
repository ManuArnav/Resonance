package com.resonance.core.data.network

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fallback album cover client using Apple's public iTunes Search API.
 * Strictly throttled via [ApiProvider.ITUNES] to <= 1 request per 3 seconds (~20 req/min limit).
 */
@Singleton
class ItunesSearchClient @Inject constructor(
    private val httpClient: HttpClient,
    private val rateLimiter: ApiRateLimiter,
    private val json: Json,
) {
    internal var baseUrl: String = "https://itunes.apple.com"

    suspend fun searchAlbumArtworkUrl(
        artistName: String,
        albumTitle: String,
        priority: RequestPriority = RequestPriority.BACKGROUND,
    ): String? = runCatching {
        val term = "$artistName $albumTitle".trim()
        if (term.isBlank()) return@runCatching null
        rateLimiter.execute(
            provider = ApiProvider.ITUNES,
            dedupeKey = "itunes_art:${term.lowercase()}",
            priority = priority,
        ) {
            val resp = httpClient.get("$baseUrl/search") {
                parameter("term", term)
                parameter("entity", "album")
                parameter("limit", "5")
            }
            if (resp.status == HttpStatusCode.TooManyRequests || resp.status == HttpStatusCode.Forbidden) {
                throw ApiRateLimitedException(ApiProvider.ITUNES, resp.status.value, retryAfterSeconds = 10)
            }
            if (resp.status.value !in 200..299) return@execute null
            val dto = json.decodeFromString<ItunesSearchResponse>(resp.bodyAsText())
            val best = dto.results.firstOrNull {
                it.collectionName.contains(albumTitle, ignoreCase = true)
            } ?: dto.results.firstOrNull() ?: return@execute null

            best.artworkUrl100
                ?.replace("100x100bb", "600x600bb")
                ?.replace("100x100", "600x600")
        }
    }.getOrNull()
}

@Serializable
private data class ItunesSearchResponse(
    val results: List<ItunesAlbumResult> = emptyList(),
)

@Serializable
private data class ItunesAlbumResult(
    val artistName: String = "",
    val collectionName: String = "",
    val artworkUrl100: String? = null,
)
