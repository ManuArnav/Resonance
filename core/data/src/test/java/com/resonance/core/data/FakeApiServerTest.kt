package com.resonance.core.data

import android.content.Context
import android.content.ContextWrapper
import com.resonance.core.data.model.ArchiveCollectionFilter
import com.resonance.core.data.model.DownloadStatus
import com.resonance.core.data.model.ReleaseType
import com.resonance.core.data.model.SeekDownloadTask
import com.resonance.core.data.model.SoulseekMode
import com.resonance.core.data.network.ApiRateLimiter
import com.resonance.core.data.network.InternetArchiveClient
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

    @Test
    fun `musicbrainz global release-group and recording search parses hits cleanly`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/ws/2/release-group/") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "release-groups": [
                            {
                              "id": "rg-public-1",
                              "title": "Geogaddi",
                              "primary-type": "Album",
                              "secondary-types": [],
                              "first-release-date": "2002-02-18",
                              "artist-credit": [{ "name": "Boards of Canada", "artist": { "id": "art-boc", "name": "Boards of Canada" } }]
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/ws/2/recording/") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "recordings": [
                            {
                              "id": "rec-public-1",
                              "title": "Music Is Math",
                              "length": 321000,
                              "artist-credit": [{ "name": "Boards of Canada", "artist": { "id": "art-boc", "name": "Boards of Canada" } }],
                              "releases": [
                                {
                                  "id": "rel-1",
                                  "title": "Geogaddi",
                                  "status": "Official",
                                  "release-group": { "id": "rg-public-1", "title": "Geogaddi", "primary-type": "Album", "secondary-types": [] }
                                }
                              ]
                            }
                          ]
                        }
                        """.trimIndent()
                    )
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

        val releases = client.searchReleaseGroups("Geogaddi")
        assertEquals(1, releases.size)
        assertEquals("Boards of Canada", releases[0].artistName)
        assertEquals(ReleaseType.ALBUM, releases[0].releaseType)

        val recordings = client.searchRecordings("Music Is Math")
        assertEquals(1, recordings.size)
        assertEquals("rec-public-1", recordings[0].recordingMbid)
        assertEquals("rg-public-1", recordings[0].releaseGroupMbid)
    }

    @Test
    fun `internet archive filters unsafe files and resumes direct download over HTTP Range`() = runTest {
        val fullBytes = ByteArray(1000) { (it * 3 and 0xFF).toByte() }
        val partFile = File.createTempFile("ia_resume_", ".part").apply {
            writeBytes(fullBytes.copyOfRange(0, 250))
            deleteOnExit()
        }

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/advancedsearch.php") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "response": {
                            "docs": [
                              {
                                "identifier": "cc_ambient_2025",
                                "title": "Ambient Commons",
                                "creator": "Open Artist",
                                "collection": ["netlabels"],
                                "year": "2025",
                                "downloads": 420,
                                "licenseurl": "https://creativecommons.org/licenses/by/4.0/"
                              }
                            ]
                          }
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/metadata/cc_ambient_2025") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "files": [
                            { "name": "../evil.exe", "size": "100", "format": "Binary" },
                            { "name": "01_open_track.flac", "size": "${fullBytes.size}", "format": "Flac", "length": "185.0", "title": "Open Track" }
                          ]
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/download/cc_ambient_2025/01_open_track.flac") -> {
                        assertEquals("bytes=250-", request.getHeader("Range"))
                        val slice = fullBytes.copyOfRange(250, fullBytes.size)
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
        val client = InternetArchiveClient(httpClient, ApiRateLimiter(), fakePrefs, json).apply {
            baseUrl = server.url("").toString().trimEnd('/')
            contactEmailOverride = "test@example.com"
        }

        val items = client.searchOpenMusic("ambient", ArchiveCollectionFilter.NETLABELS)
        assertEquals(1, items.size)
        assertEquals("cc_ambient_2025", items[0].identifier)

        val files = client.fetchItemAudioFiles("cc_ambient_2025")
        assertEquals(1, files.size)
        assertEquals("01_open_track.flac", files[0].fileName)

        val dl = client.downloadFileWithResume(files[0].downloadUrl, partFile, files[0].sizeBytes) { _, _ -> }
        assertTrue(dl.isSuccess)
        assertEquals(fullBytes.size, partFile.readBytes().size)
        assertTrue(fullBytes.contentEquals(partFile.readBytes()))
    }
}

private class FakePrefsContext : ContextWrapper(null) {
    private val tempDir = kotlin.io.path.createTempDirectory("prefs_test_").toFile().apply { deleteOnExit() }
    override fun getApplicationContext(): Context = this
    override fun getFilesDir(): File = tempDir
}
