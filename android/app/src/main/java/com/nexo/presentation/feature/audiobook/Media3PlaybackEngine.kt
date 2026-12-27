package com.nexo.presentation.feature.audiobook

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

private const val POSITION_TICK_MS = 500L

/** Production engine backed by a [MediaController] connected to [AudiobookPlaybackService]. */
@OptIn(UnstableApi::class)
class Media3PlaybackEngine(
    private val context: Context,
) : AudiobookPlaybackEngine {
    private val _state = MutableStateFlow(AudiobookPlaybackEngineState())
    override val state: StateFlow<AudiobookPlaybackEngineState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var controller: MediaController? = null
    private var pendingRequest: AudiobookPlaybackRequest? = null
    private var trackDurationsMs: List<Long> = emptyList()

    private val playerListener =
        object : Player.Listener {
            override fun onEvents(
                player: Player,
                events: Player.Events,
            ) {
                publish(player)
            }
        }

    init {
        val token = SessionToken(context, ComponentName(context, AudiobookPlaybackService::class.java))
        val controllerFuture = MediaController.Builder(context, token).buildAsync()
        controllerFuture.addListener(
            {
                val connected =
                    runCatching { controllerFuture.get() }
                        .getOrElse { return@addListener }
                onConnected(connected)
            },
            ContextCompat.getMainExecutor(context),
        )
        scope.launch {
            while (isActive) {
                delay(POSITION_TICK_MS)
                controller?.let(::publish)
            }
        }
    }

    private fun onConnected(connected: MediaController) {
        controller = connected
        connected.addListener(playerListener)
        _state.update { it.copy(isConnected = true) }
        pendingRequest?.let { request ->
            pendingRequest = null
            applyRequest(connected, request)
        }
        publish(connected)
    }

    override fun load(request: AudiobookPlaybackRequest) {
        trackDurationsMs = request.items.map { it.durationMs }
        val connected = controller
        if (connected == null) {
            pendingRequest = request
            return
        }
        applyRequest(connected, request)
    }

    private fun applyRequest(
        connected: MediaController,
        request: AudiobookPlaybackRequest,
    ) {
        val items = request.items.map(::toMediaItem)
        connected.setMediaItems(items, request.startIndex, request.startPositionMs)
        connected.setPlaybackSpeed(request.playbackSpeed)
        connected.prepare()
        if (request.playWhenReady) connected.play() else connected.pause()
        publish(connected)
    }

    private fun toMediaItem(item: AudiobookPlaybackItem): MediaItem {
        val metadataBuilder =
            MediaMetadata
                .Builder()
                .setTitle(item.title)
                .setAlbumTitle(item.bookTitle)
        item.author?.takeIf { it.isNotBlank() }?.let(metadataBuilder::setArtist)
        item.coverPath?.takeIf { it.isNotBlank() }?.let { path ->
            val uri = if (path.startsWith("http://") || path.startsWith("https://")) Uri.parse(path) else Uri.fromFile(File(path))
            metadataBuilder.setArtworkUri(uri)
        }
        val localFile = item.filePath.takeIf { it.isNotBlank() }?.let(::File)
        val mediaUri =
            when {
                localFile != null && localFile.exists() -> Uri.fromFile(localFile)
                !item.remoteUrl.isNullOrBlank() -> Uri.parse(item.remoteUrl)
                localFile != null -> Uri.fromFile(localFile)
                else -> Uri.EMPTY
            }
        return MediaItem
            .Builder()
            .setMediaId(item.trackId)
            .setUri(mediaUri)
            .setMediaMetadata(metadataBuilder.build())
            .build()
    }

    override fun play() {
        controller?.play()
    }

    override fun pause() {
        controller?.pause()
    }

    override fun seekTo(
        trackIndex: Int,
        positionMs: Long,
    ) {
        val connected = controller ?: return
        if (connected.mediaItemCount == 0) return
        val index = trackIndex.coerceIn(0, connected.mediaItemCount - 1)
        connected.seekTo(index, positionMs.coerceAtLeast(0L))
    }

    override fun setSpeed(speed: Float) {
        controller?.setPlaybackSpeed(speed)
    }

    override fun setSkipSilence(enabled: Boolean) {
        AudiobookPlaybackService.setSkipSilenceEnabled(enabled)
    }

    override fun setVolumeBoost(gainMillibels: Int) {
        AudiobookPlaybackService.setVolumeBoostMillibels(gainMillibels)
    }

    override fun setVolume(volume: Float) {
        controller?.volume = volume.coerceIn(0f, 1f)
    }

    override fun stop() {
        controller?.let {
            it.pause()
            it.stop()
            it.clearMediaItems()
        }
        _state.update {
            it.copy(
                currentTrackIndex = 0,
                positionMs = 0L,
                durationMs = 0L,
                totalDurationMs = 0L,
                isPlaying = false,
                ended = false,
            )
        }
    }

    private fun publish(player: Player) {
        val index =
            if (player.mediaItemCount == 0) {
                0
            } else {
                player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1)
            }
        val fallbackDuration = trackDurationsMs.getOrNull(index) ?: 0L
        val durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: fallbackDuration
        val positionMs =
            if (player.duration != C.TIME_UNSET && player.duration > 0L) {
                player.currentPosition.coerceIn(0L, player.duration)
            } else {
                player.currentPosition.coerceAtLeast(0L)
            }
        val totalDurationMs =
            if (trackDurationsMs.isNotEmpty()) {
                trackDurationsMs.sumOf { it.coerceAtLeast(0L) }
            } else {
                if (player.duration != C.TIME_UNSET && player.duration > 0L) player.duration else 0L
            }
        _state.update {
            it.copy(
                isConnected = true,
                currentTrackIndex = index,
                positionMs = positionMs,
                durationMs = durationMs,
                totalDurationMs = totalDurationMs,
                isPlaying = player.isPlaying,
                playbackSpeed = player.playbackParameters.speed,
                ended = player.playbackState == Player.STATE_ENDED,
            )
        }
    }
}
