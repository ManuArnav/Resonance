package com.resonance.core.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.os.bundleOf
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.resonance.core.data.model.LocalTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

enum class RepeatOption {
    OFF,
    ALL,
    ONE,
}

data class PlayerUiState(
    val currentTrack: LocalTrack? = null,
    val queue: List<LocalTrack> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatOption: RepeatOption = RepeatOption.OFF,
) {
    val progress: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}

@Singleton
class PlayerController @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private var positionTickerJob: Job? = null

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val queueLookup = mutableMapOf<String, LocalTrack>()

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) startPositionTicker() else stopPositionTicker()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncCurrentItem()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            syncCurrentItem()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _state.update { it.copy(shuffleEnabled = shuffleModeEnabled) }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _state.update { it.copy(repeatOption = mapRepeatMode(repeatMode)) }
        }
    }

    init {
        connectController()
    }

    private fun connectController() {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future
        scope.launch {
            runCatching { future.await() }.onSuccess { controller ->
                mediaController = controller
                controller.addListener(playerListener)
                syncCurrentItem()
            }
        }
    }

    private suspend fun awaitController(): MediaController? {
        mediaController?.let { return it }
        val future = controllerFuture ?: return null
        return runCatching { future.await() }.getOrNull()?.also {
            mediaController = it
            it.addListener(playerListener)
        }
    }

    /**
     * Plays strictly local audio tracks. Remote-only tracks are never passed to ExoPlayer.
     */
    fun playQueue(tracks: List<LocalTrack>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        scope.launch {
            val controller = awaitController() ?: return@launch
            queueLookup.clear()
            val mediaItems = tracks.map { track ->
                val mediaId = track.id.toString()
                queueLookup[mediaId] = track
                track.toMediaItem(mediaId)
            }
            _state.update {
                it.copy(
                    queue = tracks,
                    currentIndex = safeIndex,
                    currentTrack = tracks[safeIndex],
                    durationMs = tracks[safeIndex].durationMs,
                    positionMs = 0L,
                )
            }
            controller.setMediaItems(mediaItems, safeIndex, 0L)
            controller.prepare()
            controller.play()
        }
    }

    fun togglePlayPause() {
        val controller = mediaController ?: return
        if (controller.isPlaying) controller.pause() else controller.play()
    }

    fun seekTo(positionMs: Long) {
        val controller = mediaController ?: return
        controller.seekTo(positionMs.coerceAtLeast(0L))
        _state.update { it.copy(positionMs = controller.currentPosition.coerceAtLeast(0L)) }
    }

    fun skipNext() {
        val controller = mediaController ?: return
        if (controller.hasNextMediaItem()) controller.seekToNextMediaItem()
    }

    fun skipPrevious() {
        val controller = mediaController ?: return
        if (controller.currentPosition > 3_000L) {
            controller.seekTo(0L)
        } else if (controller.hasPreviousMediaItem()) {
            controller.seekToPreviousMediaItem()
        } else {
            controller.seekTo(0L)
        }
    }

    fun skipToQueueIndex(index: Int) {
        val controller = mediaController ?: return
        if (index in 0 until controller.mediaItemCount) {
            controller.seekToDefaultPosition(index)
            controller.play()
        }
    }

    fun toggleShuffle() {
        val controller = mediaController ?: return
        controller.shuffleModeEnabled = !controller.shuffleModeEnabled
    }

    fun cycleRepeatMode() {
        val controller = mediaController ?: return
        controller.repeatMode = when (controller.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    private fun syncCurrentItem() {
        val controller = mediaController ?: return
        val index = controller.currentMediaItemIndex
        val mediaId = controller.currentMediaItem?.mediaId
        val track = mediaId?.let { queueLookup[it] } ?: _state.value.queue.getOrNull(index)
        val duration = controller.duration.takeIf { it > 0L } ?: track?.durationMs ?: 0L
        _state.update {
            it.copy(
                currentTrack = track,
                currentIndex = index,
                isPlaying = controller.isPlaying,
                positionMs = controller.currentPosition.coerceAtLeast(0L),
                durationMs = duration,
                shuffleEnabled = controller.shuffleModeEnabled,
                repeatOption = mapRepeatMode(controller.repeatMode),
            )
        }
        if (controller.isPlaying) startPositionTicker() else stopPositionTicker()
    }

    private fun mapRepeatMode(mode: Int): RepeatOption = when (mode) {
        Player.REPEAT_MODE_ALL -> RepeatOption.ALL
        Player.REPEAT_MODE_ONE -> RepeatOption.ONE
        else -> RepeatOption.OFF
    }

    private fun startPositionTicker() {
        if (positionTickerJob?.isActive == true) return
        positionTickerJob = scope.launch {
            while (isActive) {
                val controller = mediaController
                if (controller != null && controller.isPlaying) {
                    val duration = controller.duration.takeIf { it > 0L } ?: _state.value.durationMs
                    _state.update {
                        it.copy(
                            positionMs = controller.currentPosition.coerceAtLeast(0L),
                            durationMs = duration,
                        )
                    }
                }
                delay(350L)
            }
        }
    }

    private fun stopPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = null
    }

    private fun LocalTrack.toMediaItem(mediaId: String): MediaItem {
        val artworkUri = artworkPath?.let { path ->
            val file = File(path)
            if (file.exists()) Uri.fromFile(file) else null
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumArtist(albumArtist)
            .setAlbumTitle(album)
            .setTrackNumber(trackNumber.takeIf { it > 0 })
            .setDiscNumber(discNumber.takeIf { it > 0 })
            .setArtworkUri(artworkUri)
            .setExtras(bundleOf("formatLabel" to formatLabel))
            .build()

        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setUri(Uri.parse(uri))
            .setMediaMetadata(metadata)
            .build()
    }
}
