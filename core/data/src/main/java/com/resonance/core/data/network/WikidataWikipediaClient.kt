package com.resonance.core.data.network

import com.resonance.core.data.prefs.UserPreferencesRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

data class WikiBioAndPortrait(
    val bioSummary: String?,
    val bioSource: String?,
    val bioUrl: String?,
    val portraitUrl: String?,
    val portraitAttribution: String?,
)

@Singleton
class WikidataWikipediaClient @Inject constructor(
    private val httpClient: HttpClient,
    private val rateLimiter: ApiRateLimiter,
    private val preferencesRepository: UserPreferencesRepository,
    private val json: Json,
) {
    internal var wikidataEntityBaseUrl = "https://www.wikidata.org/wiki/Special:EntityData"
    internal var wikidataSparqlUrl = "https://query.wikidata.org/sparql"
    internal var wikipediaSummaryBaseUrl = "https://en.wikipedia.org/api/rest_v1/page/summary"

    private suspend fun userAgent(): String {
        val email = preferencesRepository.preferences.first().contactEmail.ifBlank {
            "resonance-android@users.noreply.github.com"
        }
        return "Resonance/0.1.0 ( $email )"
    }

    suspend fun fetchArtistBioAndPortrait(
        artistMbid: String,
        wikidataQid: String?,
        wikipediaTitle: String?,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): WikiBioAndPortrait {
        var resolvedTitle = wikipediaTitle
        var commonsImageUrl: String? = null

        val qid = wikidataQid ?: resolveQidByMbid(artistMbid, priority)
        if (!qid.isNullOrBlank()) {
            val wd = fetchWikidataEntity(qid, priority)
            if (resolvedTitle.isNullOrBlank()) resolvedTitle = wd.first
            commonsImageUrl = wd.second
        }

        val summaryResult = resolvedTitle?.let { fetchWikipediaSummary(it, priority) }
        val finalPortrait = commonsImageUrl ?: summaryResult?.thumbnailUrl
        val attribution = when {
            commonsImageUrl != null -> "Wikimedia Commons (Open License)"
            summaryResult?.thumbnailUrl != null -> "Wikipedia / Wikimedia Commons"
            else -> null
        }

        return WikiBioAndPortrait(
            bioSummary = summaryResult?.extract,
            bioSource = if (summaryResult?.extract != null) "Wikipedia (CC BY-SA 4.0)" else null,
            bioUrl = summaryResult?.pageUrl,
            portraitUrl = finalPortrait,
            portraitAttribution = attribution,
        )
    }

    private suspend fun resolveQidByMbid(artistMbid: String, priority: RequestPriority): String? {
        val sparql = """
            SELECT ?item WHERE {
              ?item wdt:P434 "$artistMbid" .
            } LIMIT 1
        """.trimIndent()
        return runCatching {
            rateLimiter.execute(
                provider = ApiProvider.WIKIDATA_WIKIPEDIA,
                dedupeKey = "wd_sparql_mbid:$artistMbid",
                priority = priority,
            ) {
                val ua = userAgent()
                val resp = httpClient.get(wikidataSparqlUrl) {
                    header(HttpHeaders.UserAgent, ua)
                    header(HttpHeaders.Accept, "application/sparql-results+json")
                    parameter("query", sparql)
                    parameter("format", "json")
                }
                if (resp.status.value !in 200..299) return@execute null
                val root = json.parseToJsonElement(resp.bodyAsText()).jsonObject
                val bindings = root["results"]?.jsonObject?.get("bindings")?.jsonArray
                val uri = bindings?.firstOrNull()?.jsonObject?.get("item")?.jsonObject?.get("value")?.jsonPrimitive?.content
                uri?.substringAfterLast('/')?.takeIf { it.startsWith("Q") }
            }
        }.getOrNull()
    }

    private suspend fun fetchWikidataEntity(
        qid: String,
        priority: RequestPriority,
    ): Pair<String?, String?> = runCatching {
        rateLimiter.execute(
            provider = ApiProvider.WIKIDATA_WIKIPEDIA,
            dedupeKey = "wd_entity:$qid",
            priority = priority,
        ) {
            val ua = userAgent()
            val resp = httpClient.get("$wikidataEntityBaseUrl/$qid.json") {
                header(HttpHeaders.UserAgent, ua)
            }
            if (resp.status.value !in 200..299) return@execute (null to null)
            val root = json.parseToJsonElement(resp.bodyAsText()).jsonObject
            val entity = root["entities"]?.jsonObject?.get(qid)?.jsonObject
            val enTitle = entity?.get("sitelinks")?.jsonObject?.get("enwiki")?.jsonObject?.get("title")?.jsonPrimitive?.content
            val p18Filename = entity?.get("claims")?.jsonObject?.get("P18")?.jsonArray
                ?.firstOrNull()?.jsonObject?.get("mainsnak")?.jsonObject
                ?.get("datavalue")?.jsonObject?.get("value")?.jsonPrimitive?.content
            val imageUrl = p18Filename?.let { name ->
                val encoded = URLEncoder.encode(name.replace(' ', '_'), "UTF-8").replace("+", "%20")
                "https://commons.wikimedia.org/wiki/Special:FilePath/$encoded?width=800"
            }
            enTitle to imageUrl
        }
    }.getOrDefault(null to null)

    private data class WikiSummary(val extract: String?, val thumbnailUrl: String?, val pageUrl: String?)

    private suspend fun fetchWikipediaSummary(
        rawTitle: String,
        priority: RequestPriority,
    ): WikiSummary? = runCatching {
        val normalized = rawTitle.trim().replace(' ', '_')
        rateLimiter.execute(
            provider = ApiProvider.WIKIDATA_WIKIPEDIA,
            dedupeKey = "wiki_sum:$normalized",
            priority = priority,
        ) {
            val ua = userAgent()
            val encoded = URLEncoder.encode(normalized, "UTF-8").replace("+", "%20")
            val resp = httpClient.get("$wikipediaSummaryBaseUrl/$encoded") {
                header(HttpHeaders.UserAgent, ua)
            }
            if (resp.status == HttpStatusCode.TooManyRequests) {
                throw ApiRateLimitedException(ApiProvider.WIKIDATA_WIKIPEDIA, 429)
            }
            if (resp.status.value !in 200..299) return@execute null
            val obj = json.parseToJsonElement(resp.bodyAsText()).jsonObject
            val extract = obj["extract"]?.jsonPrimitive?.content
            val thumb = obj["thumbnail"]?.jsonObject?.get("source")?.jsonPrimitive?.content
            val pageUrl = obj["content_urls"]?.jsonObject?.get("desktop")?.jsonObject?.get("page")?.jsonPrimitive?.content
            WikiSummary(extract, thumb, pageUrl)
        }
    }.getOrNull()
}
