package com.resonance.core.data.seek

import com.resonance.core.data.model.PreferredAudioFormat
import com.resonance.core.data.model.SeekSearchResult
import kotlin.math.abs
import kotlin.math.min

object SeekResultRanker {

    fun score(
        result: SeekSearchResult,
        preferredFormat: PreferredAudioFormat,
        targetDurationSec: Int? = null,
    ): Int {
        var score = 0
        val ext = result.extension.lowercase()
        val bitrate = result.bitrateKbps ?: 0

        score += when (preferredFormat) {
            PreferredAudioFormat.FLAC -> when {
                ext == "flac" -> 500
                ext == "wav" -> 420
                ext == "mp3" && bitrate >= 320 -> 340
                ext == "m4a" || ext == "opus" -> 300
                ext == "mp3" && bitrate >= 192 -> 220
                else -> 100
            }
            PreferredAudioFormat.MP3_320 -> when {
                ext == "mp3" && bitrate >= 320 -> 500
                ext == "flac" -> 440
                ext == "m4a" || ext == "opus" -> 360
                ext == "mp3" && bitrate >= 192 -> 260
                else -> 120
            }
            PreferredAudioFormat.ANY -> when {
                ext == "flac" -> 400
                ext == "mp3" && bitrate >= 320 -> 380
                ext == "m4a" || ext == "opus" -> 340
                else -> 200
            }
        }

        if (result.hasFreeSlot) {
            score += 300
        } else {
            score -= min(result.queueLength.coerceAtLeast(0), 60) * 5
        }

        if (targetDurationSec != null && targetDurationSec > 0 && result.durationSec != null && result.durationSec > 0) {
            val delta = abs(targetDurationSec - result.durationSec)
            when {
                delta <= 2 -> score += 150
                delta <= 5 -> score += 90
                delta > 15 -> score -= 120
            }
        }

        score += min((result.uploadSpeedBytesPerSec / 100_000L).toInt(), 50)
        return score
    }

    fun rankAll(
        results: List<SeekSearchResult>,
        preferredFormat: PreferredAudioFormat,
        targetDurationSec: Int? = null,
    ): List<SeekSearchResult> {
        return results
            .map { it.copy(qualityScore = score(it, preferredFormat, targetDurationSec)) }
            .sortedByDescending { it.qualityScore }
    }
}
