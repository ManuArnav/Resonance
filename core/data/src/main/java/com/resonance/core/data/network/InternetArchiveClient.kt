package com.resonance.core.data.network

import com.resonance.core.data.model.ArchiveAudioFile
import com.resonance.core.data.model.ArchiveAudioItem
import com.resonance.core.data.model.ArchiveCollectionFilter
import com.resonance.core.data.prefs.UserPreferencesRepository
import com.resonance.core.data.util.FilenameSanitizer
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.RandomAccessFile
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Free, keyless client for Internet Archive's open-source & public-domain audio catalog.
 * Strictly downloads files for local playback (no streaming) with filename sanitization,
 * size caps, and HTTP Range resume support.
 */
@Singleton
class InternetArchiveClient @Inject constructor(
    private val httpClient: HttpClient,
    private val rateLimiter: ApiRateLimiter,
    private val preferencesRepository: UserPreferencesRepository,
    private val json: Json,
) {
    internal var baseUrl: String = "https://archive.org"
    internal var contactEmailOverride: String? = null

    private suspend fun userAgent(): String {
        val email = contactEmailOverride ?: preferencesRepository.preferences.first().contactEmail.ifBlank {
            "resonance-android@users.noreply.github.com"
        }
        return "Resonance/0.1.0 ( $email )"
    }

    suspend fun searchOpenMusic(
        query: String,
        collectionFilter: ArchiveCollectionFilter = ArchiveCollectionFilter.ALL_OPEN,
        limit: Int = 25,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): List<ArchiveAudioItem> {
        val clean = query.trim().replace(Regex("""["\\]"""), " ").replace(Regex("""\s+"""), " ").trim()
        if (clean.isBlank()) return emptyList()
        val cappedLimit = limit.coerceIn(1, MAX_SEARCH_ROWS)
        val lucene = buildString {
            append("mediatype:audio")
            collectionFilter.luceneClause?.let { append(" AND $it") }
            append(" AND ($clean)")
        }

        return rateLimiter.execute(
            provider = ApiProvider.INTERNET_ARCHIVE,
            dedupeKey = "ia_search:${collectionFilter.name}:${clean.lowercase()}:$cappedLimit",
            priority = priority,
        ) {
            val ua = userAgent()
            val resp = httpClient.get("$baseUrl/advancedsearch.php") {
                header(HttpHeaders.UserAgent, ua)
                parameter("q", lucene)
                parameter("fl[]", "identifier")
                parameter("fl[]", "title")
                parameter("fl[]", "creator")
                parameter("fl[]", "collection")
                parameter("fl[]", "year")
                parameter("fl[]", "downloads")
                parameter("fl[]", "licenseurl")
                parameter("sort[]", "downloads desc")
                parameter("rows", cappedLimit.toString())
                parameter("output", "json")
            }
            if (resp.status == HttpStatusCode.TooManyRequests || resp.status == HttpStatusCode.ServiceUnavailable) {
                val retry = resp.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
                throw ApiRateLimitedException(ApiProvider.INTERNET_ARCHIVE, resp.status.value, retry)
            }
            if (resp.status.value !in 200..299) {
                throw IllegalStateException("Internet Archive HTTP ${resp.status.value}")
            }
            val root = json.parseToJsonElement(resp.bodyAsText()).jsonObject
            val docs = root["response"]?.jsonObject?.get("docs")?.jsonArray ?: return@execute emptyList()
            docs.take(MAX_SEARCH_ROWS).mapNotNull { elem ->
                val obj = elem.jsonObject
                val id = obj["identifier"]?.jsonPrimitive?.content?.takeIf { SAFE_ID_REGEX.matches(it) }
                    ?: return@mapNotNull null
                val title = firstString(obj["title"]) ?: id
                val creator = firstString(obj["creator"]) ?: "Unknown Artist"
                val collection = firstString(obj["collection"])
                val year = firstString(obj["year"])?.take(4)
                val downloads = (obj["downloads"] as? JsonPrimitive)?.longOrNull ?: 0L
                val licenseUrl = firstString(obj["licenseurl"])?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ArchiveAudioItem(
                    identifier = id,
                    title = title,
                    creator = creator,
                    collection = collection,
                    year = year,
                    downloadsCount = downloads,
                    licenseUrl = licenseUrl,
                )
            }
        }
    }

    suspend fun fetchItemAudioFiles(
        identifier: String,
        priority: RequestPriority = RequestPriority.INTERACTIVE,
    ): List<ArchiveAudioFile> {
        require(SAFE_ID_REGEX.matches(identifier)) { "Unsafe Archive identifier: $identifier" }
        return rateLimiter.execute(
            provider = ApiProvider.INTERNET_ARCHIVE,
            dedupeKey = "ia_meta:$identifier",
            priority = priority,
        ) {
            val ua = userAgent()
            val resp = httpClient.get("$baseUrl/metadata/$identifier") {
                header(HttpHeaders.UserAgent, ua)
            }
            if (resp.status == HttpStatusCode.TooManyRequests || resp.status == HttpStatusCode.ServiceUnavailable) {
                val retry = resp.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
                throw ApiRateLimitedException(ApiProvider.INTERNET_ARCHIVE, resp.status.value, retry)
            }
            if (resp.status.value !in 200..299) {
                throw IllegalStateException("Internet Archive metadata HTTP ${resp.status.value}")
            }
            val root = json.parseToJsonElement(resp.bodyAsText()).jsonObject
            val files = root["files"]?.jsonArray ?: return@execute emptyList()
            files.take(MAX_FILES_PER_ITEM).mapNotNull { fileElem ->
                val f = fileElem.jsonObject
                val rawName = f["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
                if (rawName.contains("..")) return@mapNotNull null
                val safeName = FilenameSanitizer.sanitizeSegment(rawName)
                if (!FilenameSanitizer.isSafeAudioExtension(safeName)) return@mapNotNull null
                val sizeBytes = f["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L
                if (sizeBytes > MAX_DOWNLOAD_BYTES) return@mapNotNull null
                val formatLabel = f["format"]?.jsonPrimitive?.content
                    ?: safeName.substringAfterLast('.', "").uppercase()
                val lengthSec = f["length"]?.jsonPrimitive?.content?.substringBefore('.')?.toIntOrNull()
                val trackTitle = f["title"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }

                val encodedPath = rawName.split('/').joinToString("/") { seg ->
                    URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
                }
                ArchiveAudioFile(
                    identifier = identifier,
                    fileName = safeName,
                    downloadUrl = "$baseUrl/download/$identifier/$encodedPath",
                    formatLabel = formatLabel,
                    sizeBytes = sizeBytes,
                    durationSec = lengthSec,
                    trackTitle = trackTitle,
                )
            }
        }
    }

    suspend fun downloadFileWithResume(
        url: String,
        destinationPartFile: File,
        expectedBytes: Long,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<File> = runCatching {
        require(url.startsWith("$baseUrl/download/")) { "Refusing untrusted download URL" }
        val existingOffset = if (destinationPartFile.exists()) destinationPartFile.length() else 0L
        val ua = userAgent()

        httpClient.prepareGet(url) {
            header(HttpHeaders.UserAgent, ua)
            if (existingOffset > 0L) {
                header(HttpHeaders.Range, "bytes=$existingOffset-")
            }
        }.execute { response ->
            if (response.status != HttpStatusCode.OK && response.status != HttpStatusCode.PartialContent) {
                throw IllegalStateException("Archive download failed: HTTP ${response.status.value}")
            }
            val appendMode = response.status == HttpStatusCode.PartialContent && existingOffset > 0L
            val startPos = if (appendMode) existingOffset else 0L
            val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L
            val totalExpected = if (contentLength > 0L) startPos + contentLength else expectedBytes
            require(totalExpected <= MAX_DOWNLOAD_BYTES) { "File exceeds max allowed size (500 MB)" }

            destinationPartFile.parentFile?.mkdirs()
            RandomAccessFile(destinationPartFile, "rw").use { raf ->
                if (appendMode) raf.seek(startPos) else raf.setLength(0L)
                val channel = response.bodyAsChannel()
                val buffer = ByteArray(32 * 1024)
                var written = startPos
                while (!channel.isClosedForRead) {
                    val read = channel.readAvailable(buffer, 0, buffer.size)
                    if (read <= 0) break
                    written += read
                    require(written <= MAX_DOWNLOAD_BYTES) { "Download exceeded max allowed size" }
                    raf.write(buffer, 0, read)
                    onProgress(written, totalExpected)
                }
            }
        }
        destinationPartFile
    }

    private fun firstString(element: kotlinx.serialization.json.JsonElement?): String? = when (element) {
        is JsonPrimitive -> element.content.takeIf { it.isNotBlank() }
        is JsonArray -> element.firstOrNull()?.let { (it as? JsonPrimitive)?.content }?.takeIf { it.isNotBlank() }
        else -> null
    }

    companion object {
        private val SAFE_ID_REGEX = Regex("""^[A-Za-z0-9._-]{1,128}$""")
        private const val MAX_SEARCH_ROWS = 50
        private const val MAX_FILES_PER_ITEM = 500
        private const val MAX_DOWNLOAD_BYTES = 500L * 1024L * 1024L
    }
}
