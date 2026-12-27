package com.nexo.presentation.feature.audiobook

import com.nexo.domain.model.AudiobookTrack
import com.nexo.domain.model.Bookmark
import com.nexo.domain.model.Highlight
import kotlinx.coroutines.flow.StateFlow

val AUDIOBOOK_PLAYBACK_SPEEDS: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f)

const val DEFAULT_AUDIOBOOK_PLAYBACK_SPEED: Float = 1.0f

const val DEFAULT_AUDIOBOOK_PERSIST_INTERVAL_MS: Long = 10_000L

val AUDIOBOOK_SKIP_INTERVAL_SECONDS: List<Int> = listOf(10, 15, 30, 45, 60)

const val DEFAULT_SKIP_BACK_SECONDS: Int = 15

const val DEFAULT_SKIP_FORWARD_SECONDS: Int = 30

const val SKIP_BACK_MS: Long = DEFAULT_SKIP_BACK_SECONDS * 1_000L

const val SKIP_FORWARD_MS: Long = DEFAULT_SKIP_FORWARD_SECONDS * 1_000L

const val SMART_REWIND_THRESHOLD_MS: Long = 60_000L

const val SMART_REWIND_DELTA_MS: Long = 4_000L

const val SLEEP_TIMER_FADE_DURATION_MS: Long = 5_000L

/** Everything the full player and the persistent mini-player render. */
data class AudiobookPlaybackUiState(
    val bookId: String? = null,
    val title: String = "",
    val author: String? = null,
    val coverPath: String? = null,
    val tracks: List<AudiobookTrack> = emptyList(),
    val currentTrackIndex: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val totalElapsedMs: Long = 0L,
    val isPlaying: Boolean = false,
    val playbackSpeed: Float = DEFAULT_AUDIOBOOK_PLAYBACK_SPEED,
    val sleepTimerRemainingMs: Long? = null,
    val sleepTimerEndOfChapter: Boolean = false,
    val sleepTimerPresetMinutes: Int? = null,
    val isLoading: Boolean = false,
    val narrator: String? = null,
    val language: String? = null,
    val bookmarks: List<Bookmark> = emptyList(),
    val highlights: List<Highlight> = emptyList(),
    val sourceItemId: String? = null,
    val bookProvider: String? = null,
    val isDownloadingOffline: Boolean = false,
    val isOfflineDownloaded: Boolean = false,
    val offlineDownloadError: Boolean = false,
    val downloadingChapterIndices: Set<Int> = emptySet(),
    val isRemovingOfflineAudio: Boolean = false,
    val skipSilence: Boolean = false,
    val volumeBoost: AudiobookVolumeBoost = AudiobookVolumeBoost.OFF,
    val skipBackSeconds: Int = DEFAULT_SKIP_BACK_SECONDS,
    val skipForwardSeconds: Int = DEFAULT_SKIP_FORWARD_SECONDS,
) {
    val hasStreamingTracks: Boolean get() = tracks.any { it.localPath.isNullOrBlank() }
    val hasRemovableOfflineAudio: Boolean
        get() = tracks.any { !it.localPath.isNullOrBlank() && !it.remoteUrl.isNullOrBlank() }
    val currentTrack: AudiobookTrack? get() = tracks.getOrNull(currentTrackIndex)

    val overallProgress: Float
        get() =
            if (totalDurationMs <= 0L) {
                0f
            } else {
                (totalElapsedMs.toDouble() / totalDurationMs.toDouble()).toFloat().coerceIn(0f, 1f)
            }
}

/** One playlist entry handed to a playback engine (already resolved to a local file). */
data class AudiobookPlaybackItem(
    val trackId: String,
    val title: String,
    val bookTitle: String,
    val author: String?,
    val coverPath: String?,
    val filePath: String,
    val durationMs: Long,
    val remoteUrl: String? = null,
)

data class AudiobookPlaybackRequest(
    val items: List<AudiobookPlaybackItem>,
    val startIndex: Int,
    val startPositionMs: Long,
    val playbackSpeed: Float,
    val playWhenReady: Boolean,
)

/** Engine-level snapshot; the controller layers book metadata and sleep timer on top. */
data class AudiobookPlaybackEngineState(
    val isConnected: Boolean = false,
    val currentTrackIndex: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val isPlaying: Boolean = false,
    val playbackSpeed: Float = DEFAULT_AUDIOBOOK_PLAYBACK_SPEED,
    val ended: Boolean = false,
)

/** One-shot player events consumed by the screen (for example the bookmark snackbar). */
sealed interface AudiobookPlayerEvent {
    data class BookmarkSaved(
        val bookmarkId: String,
    ) : AudiobookPlayerEvent
}

/** Thin seam over Media3 so the controller's state, timers and persistence are unit-testable. */
interface AudiobookPlaybackEngine {
    val state: StateFlow<AudiobookPlaybackEngineState>

    fun load(request: AudiobookPlaybackRequest)

    fun play()

    fun pause()

    fun seekTo(
        trackIndex: Int,
        positionMs: Long,
    )

    fun setSpeed(speed: Float)

    fun setSkipSilence(enabled: Boolean) {}

    fun setVolumeBoost(gainMillibels: Int) {}

    fun setVolume(volume: Float) {}

    fun stop() {
        pause()
    }
}
