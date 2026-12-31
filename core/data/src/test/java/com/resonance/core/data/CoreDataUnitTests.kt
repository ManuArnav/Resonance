package com.resonance.core.data

import com.resonance.core.data.matching.TrackMatchingEngine
import com.resonance.core.data.model.LocalTrack
import com.resonance.core.data.model.PreferredAudioFormat
import com.resonance.core.data.model.ReleaseType
import com.resonance.core.data.model.SeekSearchResult
import com.resonance.core.data.model.WebMedium
import com.resonance.core.data.model.WebReleaseHierarchy
import com.resonance.core.data.model.WebTrackSlot
import com.resonance.core.data.network.ApiProvider
import com.resonance.core.data.network.ApiRateLimitedException
import com.resonance.core.data.network.ApiRateLimiter
import com.resonance.core.data.network.MbMediumSummaryDto
import com.resonance.core.data.network.MbCoverArtFlagsDto
import com.resonance.core.data.network.MbReleaseSummaryDto
import com.resonance.core.data.network.MusicBrainzClient
import com.resonance.core.data.network.RequestPriority
import com.resonance.core.data.seek.SeekResultRanker
import com.resonance.core.data.util.FilenameSanitizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class CoreDataUnitTests {

    @Test
    fun `track matching prefers MBID then falls back to normalized title artist duration`() {
        val engine = TrackMatchingEngine()
        val localByMbid = LocalTrack(
            id = 1L,
            uri = "content://media/1",
            title = "Different Local Tag",
            artist = "Various",
            albumArtist = "Radiohead",
            album = "Kid A",
            discNumber = 1,
            trackNumber = 1,
            durationMs = 251_000L,
            mbRecordingId = "rec-1",
        )
        val localByFuzzy = LocalTrack(
            id = 2L,
            uri = "content://media/2",
            title = "Paranoid Android (2017 Remastered)",
            artist = "Radiohead",
            albumArtist = "Radiohead",
            album = "OK Computer",
            discNumber = 1,
            trackNumber = 2,
            durationMs = 386_500L,
        )

        val hierarchy = WebReleaseHierarchy(
            releaseMbid = "rel-1",
            releaseGroupMbid = "rg-1",
            title = "OK Computer OKNOTOK",
            artistName = "Radiohead",
            artistMbid = "art-1",
            releaseType = ReleaseType.ALBUM,
            mediums = listOf(
                WebMedium(
                    position = 1,
                    format = "CD",
                    tracks = listOf(
                        WebTrackSlot("rec-1", "trk-1", 1, 1, "1", "Everything In Its Right Place", "Radiohead", 251_000L),
                        WebTrackSlot("rec-2", "trk-2", 1, 2, "2", "Paranoid Android", "Radiohead", 386_000L),
                    ),
                ),
                WebMedium(
                    position = 2,
                    format = "CD",
                    title = "Bonus Disc",
                    tracks = listOf(
                        WebTrackSlot("rec-3", "trk-3", 2, 1, "1", "I Promise", "Radiohead", 239_000L),
                    ),
                ),
            ),
        )

        val overlaid = engine.overlayOwnedTracks(hierarchy, listOf(localByMbid, localByFuzzy))
        assertEquals(2, overlaid.mediums.size)
        assertNotNull(overlaid.mediums[0].tracks[0].localTrack)
        assertEquals(1L, overlaid.mediums[0].tracks[0].localTrack?.id)
        assertNotNull(overlaid.mediums[0].tracks[1].localTrack)
        assertEquals(2L, overlaid.mediums[0].tracks[1].localTrack?.id)
        assertNull(overlaid.mediums[1].tracks[0].localTrack)
    }

    @Test
    fun `release grouping classifies albums eps singles compilations and live correctly`() {
        assertEquals(ReleaseType.ALBUM, MusicBrainzClient.classifyReleaseType("Album", emptyList()))
        assertEquals(ReleaseType.EP, MusicBrainzClient.classifyReleaseType("EP", emptyList()))
        assertEquals(ReleaseType.SINGLE, MusicBrainzClient.classifyReleaseType("Single", emptyList()))
        assertEquals(ReleaseType.COMPILATION, MusicBrainzClient.classifyReleaseType("Album", listOf("Compilation")))
        assertEquals(ReleaseType.LIVE, MusicBrainzClient.classifyReleaseType("Album", listOf("Live")))
    }

    @Test
    fun `canonical release picker prefers official digital or cd with cover art`() {
        val bootleg = MbReleaseSummaryDto("r1", status = "Bootleg", coverArtArchive = MbCoverArtFlagsDto(true))
        val official = MbReleaseSummaryDto(
            id = "r2",
            status = "Official",
            date = "2020-01-01",
            coverArtArchive = MbCoverArtFlagsDto(front = true),
            media = listOf(MbMediumSummaryDto(1, "Digital Media", 12)),
        )
        val picked = MusicBrainzClient.pickCanonicalRelease(listOf(bootleg, official), expectedTrackCount = 12)
        assertEquals("r2", picked?.id)
    }

    @Test
    fun `rate limiter coalesces duplicate inflight keys and orders interactive before background`() = runBlocking {
        val limiter = ApiRateLimiter()
        val calls = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val d1 = async {
            limiter.execute(ApiProvider.WIKIDATA_WIKIPEDIA, "same-key", RequestPriority.INTERACTIVE) {
                calls.incrementAndGet()
                started.complete(Unit)
                release.await()
                "ok"
            }
        }
        started.await()
        val d2 = async {
            limiter.execute(ApiProvider.WIKIDATA_WIKIPEDIA, "same-key", RequestPriority.INTERACTIVE) {
                calls.incrementAndGet()
                "ok"
            }
        }
        Thread.sleep(60)
        release.complete(Unit)
        assertEquals("ok", d1.await())
        assertEquals("ok", d2.await())
        assertEquals(1, calls.get())

        // Verify INTERACTIVE jumps ahead of queued BACKGROUND jobs during MusicBrainz 1 req/s cooldown
        val order = mutableListOf<String>()
        val j0Done = CompletableDeferred<Unit>()
        val j0 = async {
            limiter.execute(ApiProvider.MUSICBRAINZ, "mb-0", RequestPriority.BACKGROUND) {
                synchronized(order) { order.add("j0") }
                j0Done.complete(Unit)
            }
        }
        j0Done.await()
        // Now MUSICBRAINZ is in its ~1050ms rate-limit cooldown; queue BACKGROUND first, then INTERACTIVE
        val bg = async {
            limiter.execute(ApiProvider.MUSICBRAINZ, "mb-bg", RequestPriority.BACKGROUND) {
                synchronized(order) { order.add("bg") }
            }
        }
        Thread.sleep(40)
        val interactive = async {
            limiter.execute(ApiProvider.MUSICBRAINZ, "mb-ui", RequestPriority.INTERACTIVE) {
                synchronized(order) { order.add("ui") }
            }
        }
        j0.await()
        interactive.await()
        bg.await()
        assertEquals(listOf("j0", "ui", "bg"), order)
    }

    @Test
    fun `rate limiter retries after 503 rate limit error`() = runTest {
        val limiter = ApiRateLimiter()
        val attempts = AtomicInteger(0)
        val result = limiter.execute(ApiProvider.WIKIDATA_WIKIPEDIA, "retry-key", RequestPriority.USER_ACTION) {
            if (attempts.incrementAndGet() == 1) {
                throw ApiRateLimitedException(ApiProvider.WIKIDATA_WIKIPEDIA, 503, retryAfterSeconds = 0)
            }
            "recovered"
        }
        assertEquals("recovered", result)
        assertEquals(2, attempts.get())
    }

    @Test
    fun `filename sanitizer strips traversal and invalid characters`() {
        assertEquals("01 - Song.flac", FilenameSanitizer.sanitizeSegment("../../../etc/01 - Song.flac"))
        assertEquals("Artist_Name__", FilenameSanitizer.sanitizeSegment("Artist:Name*?\u0000"))
        val root = File("/tmp/resonance_test_root")
        val child = FilenameSanitizer.resolveSafeChild(root, "../evil", "01.mp3")
        assertTrue(child.canonicalPath.startsWith(root.canonicalPath))
    }

    @Test
    fun `seek result ranker prioritizes preferred format free slot and matching duration`() {
        val mp3Busy = SeekSearchResult(
            id = "1",
            username = "u1",
            remotePath = "a.mp3",
            fileName = "a.mp3",
            folderPath = "dir",
            fileSizeBytes = 8_000_000L,
            extension = "mp3",
            bitrateKbps = 320,
            durationSec = 240,
            hasFreeSlot = false,
            queueLength = 20,
        )
        val flacFree = SeekSearchResult(
            id = "2",
            username = "u2",
            remotePath = "a.flac",
            fileName = "a.flac",
            folderPath = "dir",
            fileSizeBytes = 28_000_000L,
            extension = "flac",
            durationSec = 241,
            hasFreeSlot = true,
            queueLength = 0,
        )
        val ranked = SeekResultRanker.rankAll(
            results = listOf(mp3Busy, flacFree),
            preferredFormat = PreferredAudioFormat.FLAC,
            targetDurationSec = 240,
        )
        assertEquals("2", ranked.first().id)
        assertEquals(1050L, ApiProvider.MUSICBRAINZ.minIntervalMs)
        assertEquals(3050L, ApiProvider.ITUNES.minIntervalMs)
        assertEquals(400L, ApiProvider.INTERNET_ARCHIVE.minIntervalMs)
    }
}
