package com.resonance.core.data

import android.content.Context
import android.content.ContextWrapper
import com.resonance.core.data.model.DownloadStatus
import com.resonance.core.data.model.ReleaseType
import com.resonance.core.data.model.SeekDownloadTask
import com.resonance.core.data.model.SoulseekMode
import com.resonance.core.data.network.ApiRateLimiter
import com.resonance.core.data.network.MusicBrainzClient
import com.resonance.core.data.network.RequestPriority
import com.resonance.core.data.prefs.UserPreferencesRepository
import com.resonance.core.data.seek.SlskdSeekBackend
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class FakeApiServerTest {

    private lateinit var server: MockWebServer
    private lateinit var httpClient: HttpClient
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = HttpClient(OkHttp) {
            install(ContentNegotiation) { json(json) }
        }
    }

    @After
    fun tearDown() {
        httpClient.close()
        server.shutdown()
    }

    @Test
    fun `musicbrainz pages through release groups recovers from 503 and parses 2-disc hierarchy`() = runTest {
        val attempts = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/ws/2/release-group?") && path.contains("offset=0") -> {
                        if (attempts.incrementAndGet() == 1) {
                            MockResponse().setResponseCode(503).setHeader("Retry-After", "0")
                        } else {
                            MockResponse().setResponseCode(200).setBody(
                                """
                                {
                                  "release-group-count": 2,
                                  "release-groups": [
                                    { "id": "rg-album", "title": "Double Vision", "primary-type": "Album", "secondary-types": [], "first-release-date": "2020-05-01" }
                                  ]
                                }
                                """.trimIndent()
                            )
                        }
                    }
                    path.startsWith("/ws/2/release-group?") && path.contains("offset=1") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "release-group-count": 2,
                              "release-groups": [
                                { "id": "rg-ep", "title": "Mini EP", "primary-type": "EP", "secondary-types": [], "first-release-date": "2021-02-01" }
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/ws/2/release-group/rg-album") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "id": "rg-album",
                              "title": "Double Vision",
                              "releases": [
                                {
                                  "id": "rel-2disc",
                                  "status": "Official",
                                  "date": "2020-05-01",
                                  "cover-art-archive": { "front": true },
                                  "media": [
                                    { "position": 1, "format": "CD", "track-count": 1 },
                                    { "position": 2, "format": "CD", "track-count": 1 }
                                  ]
                                }
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/ws/2/release/rel-2disc") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "id": "rel-2disc",
                              "title": "Double Vision",
                              "date": "2020-05-01",
                              "cover-art-archive": { "front": true },
                              "artist-credit": [{ "name": "Test Artist", "artist": { "id": "art-1", "name": "Test Artist" } }],
                              "media": [
                                {
                                  "position": 1,
                                  "format": "CD",
                                  "title": "Main Album",
                                  "tracks": [
                                    { "id": "t1", "position": 1, "number": "1", "title": "Opening", "length": 180000, "recording": { "id": "rec1", "title": "Opening", "length": 180000 } }
                                  ]
                                },
                                {
                                  "position": 2,
                                  "format": "CD",
                                  "title": "Bonus Disc",
                                  "tracks": [
                                    { "id": "t2", "position": 1, "number": "1", "title": "Acoustic", "length": 210000, "recording": { "id": "rec2", "title": "Acoustic", "length": 210000 } }
                                  ]
                                }
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val fakePrefs = UserPreferencesRepository(FakePrefsContext())
        val client = MusicBrainzClient(httpClient, ApiRateLimiter(), fakePrefs, json).apply {
            baseUrl = server.url("/ws/2").toString().trimEnd('/')
            coverArtBaseUrl = server.url("/caa").toString().trimEnd('/')
            contactEmailOverride = "test@example.com"
        }

        val groups = client.fetchAllReleaseGroupsForArtist("art-1", RequestPriority.INTERACTIVE)
        assertEquals(2, groups.size)
        assertEquals(ReleaseType.ALBUM, groups[0].releaseType)
        assertEquals(ReleaseType.EP, groups[1].releaseType)
        assertTrue(attempts.get() >= 2)

        val hierarchy = client.fetchReleaseHierarchyForGroup(
            releaseGroupMbid = "rg-album",
            artistMbid = "art-1",
            artistName = "Test Artist",
            releaseType = ReleaseType.ALBUM,
        )
        assertEquals(2, hierarchy?.mediums?.size)
        assertEquals("Bonus Disc", hierarchy?.mediums?.get(1)?.title)
    }

    @Test
    fun `slskd file download resumes from partial file offset using HTTP Range`() = runTest {
        val fullPayload = ByteArray(1024) { (it % 127).toByte() }
        val partFile = File.createTempFile("slskd_resume_", ".part").apply {
            writeBytes(fullPayload.copyOfRange(0, 400))
            deleteOnExit()
        }

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/api/v0/transfers/downloads/peer1") -> {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "username": "peer1",
                              "directories": [
                                {
                                  "directory": "Music",
                                  "files": [
                                    {
                                      "id": "tr1",
                                      "filename": "Music\\track.flac",
                                      "size": ${fullPayload.size},
                                      "bytesTransferred": ${fullPayload.size},
                                      "state": "Completed, Succeeded"
                                    }
                                  ]
                                }
                              ]
                            }
                            """.trimIndent()
                        )
                    }
                    path.startsWith("/api/v0/files/downloads/files") -> {
                        val range = request.getHeader("Range")
                        assertEquals("bytes=400-", range)
                        val slice = fullPayload.copyOfRange(400, fullPayload.size)
                        MockResponse()
                            .setResponseCode(206)
                            .setHeader("Content-Length", slice.size.toString())
                            .setBody(okio.Buffer().write(slice))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val fakePrefs = UserPreferencesRepository(FakePrefsContext())
        val backend = SlskdSeekBackend(httpClient, fakePrefs, json).apply {
            overrideConfig = server.url("").toString().trimEnd('/') to "test-key"
        }
        val task = SeekDownloadTask(
            taskId = "task-1",
            backendMode = SoulseekMode.SLSKD,
            username = "peer1",
            remotePath = "Music\\track.flac",
            fileName = "track.flac",
            totalBytes = fullPayload.size.toLong(),
            downloadedBytes = 400L,
            status = DownloadStatus.QUEUED,
        )

        val result = backend.downloadToLocalFile(task, partFile) { _, _, _ -> }
        assertTrue(result.isSuccess)
        assertEquals(fullPayload.size, partFile.readBytes().size)
        assertTrue(fullPayload.contentEquals(partFile.readBytes()))
    }
}

private class FakePrefsContext : ContextWrapper(null) {
    private val tempDir = kotlin.io.path.createTempDirectory("prefs_test_").toFile().apply { deleteOnExit() }
    override fun getApplicationContext(): Context = this
    override fun getFilesDir(): File = tempDir
}
