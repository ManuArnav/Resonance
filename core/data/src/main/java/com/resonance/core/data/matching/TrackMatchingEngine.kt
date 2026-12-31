package com.resonance.core.data.matching

import com.resonance.core.data.model.LocalTrack
import com.resonance.core.data.model.WebReleaseHierarchy
import com.resonance.core.data.model.WebTrackSlot
import java.text.Normalizer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class TrackMatchingEngine @Inject constructor() {

    fun overlayOwnedTracks(
        hierarchy: WebReleaseHierarchy,
        localTracks: List<LocalTrack>,
    ): WebReleaseHierarchy {
        if (localTracks.isEmpty()) return hierarchy

        val byRecordingId = localTracks.mapNotNull { t ->
            t.mbRecordingId?.takeIf { it.isNotBlank() }?.let { it to t }
        }.toMap()

        val byTrackId = localTracks.mapNotNull { t ->
            t.mbTrackId?.takeIf { it.isNotBlank() }?.let { it to t }
        }.toMap()

        val normalizedLocal = localTracks.map { track ->
            IndexedLocal(
                track = track,
                normTitle = normalizeTitle(track.title),
                normArtist = normalizeArtist(track.artist),
                normAlbumArtist = normalizeArtist(track.albumArtist),
            )
        }

        val updatedMediums = hierarchy.mediums.map { medium ->
            val updatedTracks = medium.tracks.map { slot ->
                val matched = findBestMatch(
                    slot = slot,
                    releaseArtist = hierarchy.artistName,
                    byRecordingId = byRecordingId,
                    byTrackId = byTrackId,
                    indexedLocals = normalizedLocal,
                )
                slot.copy(localTrack = matched)
            }
            medium.copy(tracks = updatedTracks)
        }
        return hierarchy.copy(mediums = updatedMediums)
    }

    fun findBestMatch(
        slot: WebTrackSlot,
        releaseArtist: String,
        byRecordingId: Map<String, LocalTrack>,
        byTrackId: Map<String, LocalTrack>,
        indexedLocals: List<IndexedLocal>,
    ): LocalTrack? {
        // Priority 1: Tagged MusicBrainz IDs
        byRecordingId[slot.recordingMbid]?.let { return it }
        slot.trackMbid?.let { tId -> byTrackId[tId]?.let { return it } }

        // Priority 2: Normalized title + artist + duration
        val targetTitle = normalizeTitle(slot.title)
        if (targetTitle.isBlank()) return null
        val targetArtist = normalizeArtist(slot.artistCredits)
        val fallbackArtist = normalizeArtist(releaseArtist)

        var bestScore = 0
        var bestTrack: LocalTrack? = null

        for (candidate in indexedLocals) {
            if (candidate.normTitle != targetTitle) continue

            val artistMatches = candidate.normArtist == targetArtist ||
                candidate.normAlbumArtist == targetArtist ||
                candidate.normArtist == fallbackArtist ||
                candidate.normAlbumArtist == fallbackArtist ||
                candidate.normArtist.contains(fallbackArtist) ||
                fallbackArtist.contains(candidate.normArtist)

            if (!artistMatches) continue

            val durationDiff = if (slot.durationMs > 0L && candidate.track.durationMs > 0L) {
                abs(slot.durationMs - candidate.track.durationMs)
            } else {
                0L
            }
            if (slot.durationMs > 0L && candidate.track.durationMs > 0L && durationDiff > 6_000L) {
                continue
            }

            var score = 100
            if (durationDiff <= 2_000L) score += 20
            if (candidate.track.discNumber == slot.discNumber && candidate.track.trackNumber == slot.position) {
                score += 15
            }
            if (score > bestScore) {
                bestScore = score
                bestTrack = candidate.track
            }
        }
        return bestTrack
    }

    data class IndexedLocal(
        val track: LocalTrack,
        val normTitle: String,
        val normArtist: String,
        val normAlbumArtist: String,
    )

    companion object {
        private val FEAT_REGEX = Regex("""\s*[\(\[](feat\.?|ft\.?|featuring|with)\s+[^\)\]]+[\)\]]""", RegexOption.IGNORE_CASE)
        private val EDITION_REGEX = Regex("""\s*[\(\[]((\d{4}\s+)?remaster(ed)?(\s+\d{4})?|deluxe|bonus track|explicit|clean)[^\)\]]*[\)\]]""", RegexOption.IGNORE_CASE)
        private val NON_ALNUM = Regex("""[^\p{L}\p{N}\s]""")
        private val MULTI_SPACE = Regex("""\s+""")

        fun normalizeTitle(raw: String): String {
            val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFKD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            return decomposed
                .replace(FEAT_REGEX, "")
                .replace(EDITION_REGEX, "")
                .lowercase()
                .replace("&", " and ")
                .replace(NON_ALNUM, " ")
                .replace(MULTI_SPACE, " ")
                .trim()
        }

        fun normalizeArtist(raw: String): String {
            val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFKD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            return decomposed
                .lowercase()
                .removePrefix("the ")
                .replace("&", " and ")
                .replace(NON_ALNUM, " ")
                .replace(MULTI_SPACE, " ")
                .trim()
        }
    }
}
