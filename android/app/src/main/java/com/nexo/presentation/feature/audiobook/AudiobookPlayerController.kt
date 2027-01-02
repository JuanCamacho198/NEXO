package com.nexo.presentation.feature.audiobook

import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.data.audiobook.ParakeetTranscriptionEngine
import com.nexo.data.audiobook.TinyAsrTranscriptionEngine
import com.nexo.data.audiobook.TranscriptionModelManager
import com.nexo.data.local.dao.AudiobookEpubLinkDao
import com.nexo.data.local.dao.AudiobookTrackDao
import com.nexo.data.local.entity.AudiobookTrackEntity
import com.nexo.data.remote.supabase.SupabaseAudiobookTranscriptSync
import com.nexo.data.sync.AudiobookProgressCodec
import com.nexo.data.sync.AudiobookProgressRow
import com.nexo.data.sync.AudiobookProgressTrack
import com.nexo.domain.model.AudiobookHighlightRange
import com.nexo.domain.model.AudiobookTrack
import com.nexo.domain.model.ReadingProgress
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.Instant

private const val MINUTE_MS = 60_000L
private const val MILLIS_PER_SECOND = 1_000L
private const val SLEEP_TIMER_TICK_MS = 1_000L
private const val SLEEP_TIMER_FADE_TICK_MS = 250L
private const val FULL_VOLUME = 1.0f
private const val SPEED_EPSILON = 0.001f

/** Remote progress lookup seam; production reads Supabase, tests provide a fake. */
interface AudiobookRemoteProgressSource {
    suspend fun fetch(bookId: String): AudiobookProgressRow?
}

/**
 * App-scoped audiobook playback coordinator.
 *
 * Owns the Media3 engine, exposes the single reactive [state] consumed by the
 * full player and persistent mini-player, and writes canonical progress
 * (`AudiobookProgressCodec` + `reading_progress`) at every persistence point.
 */
@Suppress("TooManyFunctions")
class AudiobookPlayerController(
    private val trackDao: AudiobookTrackDao,
    internal val libraryRepository: LibraryRepository,
    private val readerRepository: ReaderRepository,
    internal val activeUserProvider: ActiveUserProvider,
    private val remoteProgress: AudiobookRemoteProgressSource,
    private val engine: AudiobookPlaybackEngine,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val persistIntervalMs: Long = DEFAULT_AUDIOBOOK_PERSIST_INTERVAL_MS,
    offlineDownloader: AudiobookDownloader? = null,
    private val audioSettingsStore: AudiobookAudioSettingsStore? = null,
    readingStatsRepository: ReadingStatsRepository? = null,
    transcriptionModelManager: TranscriptionModelManager? = null,
    parakeetEngine: ParakeetTranscriptionEngine = ParakeetTranscriptionEngine(),
    tinyAsrEngine: TinyAsrTranscriptionEngine = TinyAsrTranscriptionEngine(),
    transcriptSync: SupabaseAudiobookTranscriptSync? = null,
    private val playbackSpeedStore: AudiobookPlaybackSpeedStore? = null,
    private val backgroundDownloads: AudiobookBackgroundDownloadManager? = null,
    private val epubLinkDao: AudiobookEpubLinkDao? = null,
) {
    internal val linkDao: AudiobookEpubLinkDao? get() = epubLinkDao
    private val initialAudioSettings = audioSettingsStore?.load() ?: AudiobookAudioSettings()

    private val _state =
        MutableStateFlow(
            AudiobookPlaybackUiState(
                skipSilence = initialAudioSettings.skipSilence,
                volumeBoost = initialAudioSettings.volumeBoost,
                skipBackSeconds = initialAudioSettings.skipBackSeconds,
                skipForwardSeconds = initialAudioSettings.skipForwardSeconds,
            ),
        )
    val state: StateFlow<AudiobookPlaybackUiState> = _state.asStateFlow()

    val voiceLevels: StateFlow<FloatArray> = AudiobookPlaybackService.voiceLevels

    internal val transcriptionManager: TranscriptionModelManager? = transcriptionModelManager

    internal val parakeetEngine: ParakeetTranscriptionEngine = parakeetEngine

    internal val tinyAsrEngine: TinyAsrTranscriptionEngine = tinyAsrEngine

    internal val transcriptSync: SupabaseAudiobookTranscriptSync? = transcriptSync

    internal val listeningSessions =
        AudiobookListeningSessionRecorder(
            readingStatsRepository = readingStatsRepository,
            activeUserProvider = activeUserProvider,
            scope = scope,
            clock = clock,
        )

    private val _events = MutableSharedFlow<AudiobookPlayerEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<AudiobookPlayerEvent> = _events.asSharedFlow()

    internal val bookmarks =
        AudiobookPlayerBookmarks(
            readerRepository = readerRepository,
            activeUserProvider = activeUserProvider,
            scope = scope,
            state = _state,
            events = _events,
            seekTo = { index, positionMs -> seekTo(index, positionMs) },
        )

    internal val highlights =
        AudiobookPlayerHighlights(
            readerRepository = readerRepository,
            activeUserProvider = activeUserProvider,
            scope = scope,
            state = _state,
        )

    internal val offlineDownload =
        AudiobookPlayerOfflineDownload(
            downloader = offlineDownloader,
            activeUserProvider = activeUserProvider,
            scope = scope,
            state = _state,
            trackDao = trackDao,
            backgroundDownloads = backgroundDownloads,
        )

    private data class PendingSeek(
        val bookId: String,
        val trackIndex: Int,
        val positionMs: Long,
    )

    private val persistMutex = Mutex()
    private var sleepTimerJob: Job? = null
    private var pendingSeek: PendingSeek? = null
    private var wasPlayingBeforeOverlay = false
    private var pausedAtMs: Long? = null

    init {
        engine.setSkipSilence(initialAudioSettings.skipSilence)
        engine.setVolumeBoost(initialAudioSettings.volumeBoost.gainMillibels)
        scope.launch {
            engine.state.collect { snapshot -> onEngineState(snapshot) }
        }
        scope.launch {
            while (isActive) {
                delay(persistIntervalMs)
                if (_state.value.bookId != null && _state.value.isPlaying) {
                    persistProgress()
                }
            }
        }
    }

    fun playBook(bookId: String) {
        val loaded = _state.value
        if (loaded.bookId == bookId && loaded.tracks.isNotEmpty()) {
            pendingSeek = null
            if (!loaded.isPlaying) {
                applySmartRewindIfNeeded(loaded)
            }
            engine.play()
            return
        }
        if (pendingSeek != null && pendingSeek?.bookId != bookId) pendingSeek = null
        listeningSessions.stop()
        wasPlayingBeforeOverlay = false
        pausedAtMs = null
        val audioSettings = _state.value
        _state.update { it.copy(isLoading = true) }
        scope.launch {
            val previous = _state.value
            if (previous.bookId != null) {
                persistProgress()
            }
            val userId = activeUserProvider.requireUserId()
            val tracks =
                runCatching { trackDao.getTracksForBook(bookId) }
                    .getOrDefault(emptyList())
                    .map { it.toDomain() }
                    .filter { !it.localPath.isNullOrBlank() || !it.remoteUrl.isNullOrBlank() }
                    .sortedBy { it.trackIndex }
            if (tracks.isEmpty()) {
                _state.update { it.copy(isLoading = false) }
                return@launch
            }

            val book = runCatching { libraryRepository.getBookById(bookId, userId) }.getOrNull()
            val localRow =
                runCatching { readerRepository.getProgressForBook(bookId, userId) }
                    .getOrNull()
                    ?.toProgressRow()
            val remoteRow = runCatching { remoteProgress.fetch(bookId) }.getOrNull()
            val opened = AudiobookProgressCodec.open(localRow, remoteRow)
            val seekRequest = pendingSeek?.takeIf { it.bookId == bookId }
            if (seekRequest != null) pendingSeek = null
            val startIndex = (seekRequest?.trackIndex ?: opened?.trackIndex ?: 0).coerceIn(0, tracks.lastIndex)
            val startDuration = tracks[startIndex].durationMs.coerceAtLeast(0L)
            val startPosition = (seekRequest?.positionMs ?: opened?.positionMs ?: 0L).coerceIn(0L, startDuration)
            val totalDurationMs = tracks.sumOf { it.durationMs.coerceAtLeast(0L) }
            val speed =
                playbackSpeedStore
                    ?.loadSpeed(bookId)
                    ?.takeIf(::isSupportedPlaybackSpeed)
                    ?: DEFAULT_AUDIOBOOK_PLAYBACK_SPEED

            clearSleepTimer()
            _state.value =
                AudiobookPlaybackUiState(
                    bookId = bookId,
                    title = book?.title.orEmpty(),
                    author = book?.author,
                    coverPath = book?.coverPath,
                    tracks = tracks,
                    currentTrackIndex = startIndex,
                    positionMs = startPosition,
                    durationMs = startDuration,
                    totalDurationMs = totalDurationMs,
                    totalElapsedMs = tracks.take(startIndex).sumOf { it.durationMs.coerceAtLeast(0L) } + startPosition,
                    isPlaying = false,
                    playbackSpeed = speed,
                    sleepTimerRemainingMs = null,
                    sleepTimerEndOfChapter = false,
                    isLoading = false,
                    narrator = null,
                    language = book?.language,
                    sourceItemId = book?.sourceItemId,
                    bookProvider = book?.sourceAddonId,
                    skipSilence = audioSettings.skipSilence,
                    volumeBoost = audioSettings.volumeBoost,
                    skipBackSeconds = audioSettings.skipBackSeconds,
                    skipForwardSeconds = audioSettings.skipForwardSeconds,
                )
            bookmarks.observe(bookId, userId)
            highlights.observe(bookId, userId)
            offlineDownload.observeExisting()
            engine.load(
                AudiobookPlaybackRequest(
                    items =
                        tracks.map { track ->
                            AudiobookPlaybackItem(
                                trackId = track.id,
                                title = track.title,
                                bookTitle = book?.title.orEmpty(),
                                author = book?.author,
                                coverPath = book?.coverPath,
                                filePath = track.localPath.orEmpty(),
                                durationMs = track.durationMs,
                                remoteUrl = track.remoteUrl,
                            )
                        },
                    startIndex = startIndex,
                    startPositionMs = startPosition,
                    playbackSpeed = speed,
                    playWhenReady = true,
                ),
            )
        }
    }

    fun togglePlayPause() {
        val current = _state.value
        if (current.bookId == null) return
        if (current.isPlaying) {
            if (pausedAtMs == null) pausedAtMs = clock()
            engine.pause()
        } else {
            if (current.durationMs > 0L && current.positionMs >= current.durationMs) {
                pausedAtMs = null
                seekTo(current.currentTrackIndex, 0L)
            } else {
                applySmartRewindIfNeeded(current)
            }
            engine.play()
        }
    }

    fun dismiss() {
        val snapshot = _state.value
        clearSleepTimer()
        listeningSessions.stop()
        pendingSeek = null
        wasPlayingBeforeOverlay = false
        pausedAtMs = null
        engine.stop()
        _state.value =
            AudiobookPlaybackUiState(
                skipSilence = snapshot.skipSilence,
                volumeBoost = snapshot.volumeBoost,
                skipBackSeconds = snapshot.skipBackSeconds,
                skipForwardSeconds = snapshot.skipForwardSeconds,
            )
        if (snapshot.bookId != null) {
            scope.launch { persistProgress(snapshot) }
        }
    }

    fun seekTo(
        trackIndex: Int,
        positionMs: Long,
    ) {
        val current = _state.value
        if (current.bookId == null || current.tracks.isEmpty()) return
        pausedAtMs = null
        val index = trackIndex.coerceIn(0, current.tracks.lastIndex)
        val trackDuration = current.tracks[index].durationMs.coerceAtLeast(0L)
        val target = positionMs.coerceIn(0L, trackDuration)
        _state.value = optimisticSeek(current, index, target, trackDuration)
        engine.seekTo(index, target)
        scope.launch { persistProgress() }
    }

    private fun applySmartRewindIfNeeded(current: AudiobookPlaybackUiState) {
        val pausedSince = pausedAtMs ?: return
        pausedAtMs = null
        if (clock() - pausedSince < SMART_REWIND_THRESHOLD_MS) return
        if (current.positionMs <= 0L) return
        val target = (current.positionMs - SMART_REWIND_DELTA_MS).coerceAtLeast(0L)
        seekTo(current.currentTrackIndex, target)
    }

    fun playFrom(
        trackIndex: Int,
        positionMs: Long,
    ) {
        val current = _state.value
        if (current.bookId == null || current.tracks.isEmpty()) return
        seekTo(trackIndex, positionMs)
        if (!_state.value.isPlaying) engine.play()
    }

    fun openAt(
        bookId: String,
        trackIndex: Int,
        positionMs: Long,
    ) {
        val current = _state.value
        if (current.bookId == bookId && current.tracks.isNotEmpty()) {
            pendingSeek = null
            seekTo(trackIndex, positionMs)
            return
        }
        pendingSeek = PendingSeek(bookId, trackIndex, positionMs)
    }

    fun seekToHighlight(
        bookId: String,
        range: AudiobookHighlightRange,
    ) = openAt(bookId, range.trackIndex, range.startMs)

    fun addHighlight(
        range: AudiobookHighlightRange,
        text: String,
        color: String,
        note: String? = null,
    ) = highlights.add(range = range, text = text, color = color, note = note)

    fun downloadChapter(trackIndex: Int) = offlineDownload.downloadChapter(trackIndex)

    fun deleteChapterDownload(trackIndex: Int) = offlineDownload.deleteChapterDownload(trackIndex)

    fun removeOfflineAudio() = offlineDownload.removeOfflineAudio()

    fun pauseForOverlay() {
        if (wasPlayingBeforeOverlay) return
        val current = _state.value
        if (current.bookId == null) return
        if (current.isPlaying) {
            wasPlayingBeforeOverlay = true
            engine.pause()
        }
    }

    fun resumeAfterOverlay() {
        if (!wasPlayingBeforeOverlay) return
        wasPlayingBeforeOverlay = false
        if (_state.value.bookId == null) return
        engine.play()
    }

    fun skipBack15s() {
        val current = _state.value
        if (current.bookId == null) return
        val deltaMs = current.skipBackSeconds * MILLIS_PER_SECOND
        seekTo(current.currentTrackIndex, (current.positionMs - deltaMs).coerceAtLeast(0L))
    }

    fun skipForward30s() {
        val current = _state.value
        if (current.bookId == null) return
        val duration = effectiveDuration(current)
        val deltaMs = current.skipForwardSeconds * MILLIS_PER_SECOND
        seekTo(current.currentTrackIndex, (current.positionMs + deltaMs).coerceAtMost(duration))
    }

    fun setSkipBackSeconds(seconds: Int) {
        if (seconds !in AUDIOBOOK_SKIP_INTERVAL_SECONDS) return
        _state.update { it.copy(skipBackSeconds = seconds) }
        persistAudioSettings()
    }

    fun setSkipForwardSeconds(seconds: Int) {
        if (seconds !in AUDIOBOOK_SKIP_INTERVAL_SECONDS) return
        _state.update { it.copy(skipForwardSeconds = seconds) }
        persistAudioSettings()
    }

    fun nextChapter() {
        val current = _state.value
        if (current.bookId == null || current.tracks.isEmpty()) return
        if (current.currentTrackIndex < current.tracks.lastIndex) {
            seekTo(current.currentTrackIndex + 1, 0L)
        }
    }

    fun previousChapter() {
        val current = _state.value
        if (current.bookId == null || current.tracks.isEmpty()) return
        val targetIndex = (current.currentTrackIndex - 1).coerceAtLeast(0)
        seekTo(targetIndex, 0L)
    }

    fun setPlaybackSpeed(speed: Float) {
        if (!isSupportedPlaybackSpeed(speed)) return
        val bookId = _state.value.bookId ?: return
        _state.update { it.copy(playbackSpeed = speed) }
        engine.setSpeed(speed)
        playbackSpeedStore?.saveSpeed(bookId, speed)
    }

    fun setSkipSilence(enabled: Boolean) {
        _state.update { it.copy(skipSilence = enabled) }
        engine.setSkipSilence(enabled)
        persistAudioSettings()
    }

    fun setVolumeBoost(level: AudiobookVolumeBoost) {
        _state.update { it.copy(volumeBoost = level) }
        engine.setVolumeBoost(level.gainMillibels)
        persistAudioSettings()
    }

    private fun persistAudioSettings() {
        val current = _state.value
        audioSettingsStore?.save(
            AudiobookAudioSettings(
                skipSilence = current.skipSilence,
                volumeBoost = current.volumeBoost,
                skipBackSeconds = current.skipBackSeconds,
                skipForwardSeconds = current.skipForwardSeconds,
            ),
        )
    }

    fun setSleepTimer(minutes: Int?) {
        if (minutes == null || minutes <= 0) {
            clearSleepTimer()
            return
        }
        val current = _state.value
        if (current.bookId == null) return
        val durationMs = minutes * MINUTE_MS
        launchSleepTimer(
            initialRemainingMs = durationMs,
            endOfChapter = false,
            deadlineMs = clock() + durationMs,
            startTrackIndex = current.currentTrackIndex,
            presetMinutes = minutes,
        )
    }

    fun setSleepTimerEndOfChapter() {
        val current = _state.value
        if (current.bookId == null || current.tracks.isEmpty()) return
        val startIndex = current.currentTrackIndex
        val remaining = (effectiveDuration(current) - current.positionMs).coerceAtLeast(0L)
        launchSleepTimer(
            initialRemainingMs = remaining,
            endOfChapter = true,
            deadlineMs = null,
            startTrackIndex = startIndex,
            presetMinutes = null,
        )
    }

    fun clearSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        engine.setVolume(FULL_VOLUME)
        _state.update {
            it.copy(
                sleepTimerRemainingMs = null,
                sleepTimerEndOfChapter = false,
                sleepTimerPresetMinutes = null,
            )
        }
    }

    private fun launchSleepTimer(
        initialRemainingMs: Long,
        endOfChapter: Boolean,
        deadlineMs: Long?,
        startTrackIndex: Int,
        presetMinutes: Int?,
    ) {
        sleepTimerJob?.cancel()
        engine.setVolume(FULL_VOLUME)
        _state.update {
            it.copy(
                sleepTimerRemainingMs = initialRemainingMs,
                sleepTimerEndOfChapter = endOfChapter,
                sleepTimerPresetMinutes = presetMinutes,
            )
        }
        sleepTimerJob =
            scope.launch {
                while (isActive) {
                    val snapshot = _state.value
                    if (snapshot.bookId == null) {
                        clearSleepTimer()
                        break
                    }
                    if (endOfChapter) {
                        val chapterChanged = snapshot.currentTrackIndex != startTrackIndex
                        val atChapterEnd = snapshot.durationMs > 0L && snapshot.positionMs >= snapshot.durationMs
                        if (chapterChanged || atChapterEnd) {
                            expireSleepTimer(faded = false)
                            break
                        }
                        val remaining = (effectiveDuration(snapshot) - snapshot.positionMs).coerceAtLeast(0L)
                        _state.update { it.copy(sleepTimerRemainingMs = remaining) }
                        if (remaining <= 0L) {
                            expireSleepTimer(faded = false)
                            break
                        }
                        delay(SLEEP_TIMER_TICK_MS)
                    } else {
                        val remaining = ((deadlineMs ?: 0L) - clock()).coerceAtLeast(0L)
                        _state.update { it.copy(sleepTimerRemainingMs = remaining) }
                        if (remaining <= 0L) {
                            expireSleepTimer(faded = true)
                            break
                        }
                        if (remaining <= SLEEP_TIMER_FADE_DURATION_MS) {
                            val volume = (remaining.toFloat() / SLEEP_TIMER_FADE_DURATION_MS.toFloat()).coerceIn(0f, FULL_VOLUME)
                            engine.setVolume(volume)
                        }
                        val stepDelay = if (remaining <= SLEEP_TIMER_FADE_DURATION_MS) SLEEP_TIMER_FADE_TICK_MS else SLEEP_TIMER_TICK_MS
                        delay(minOf(stepDelay, remaining))
                    }
                }
            }
    }

    private fun expireSleepTimer(faded: Boolean = false) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _state.update {
            it.copy(
                sleepTimerRemainingMs = null,
                sleepTimerEndOfChapter = false,
                sleepTimerPresetMinutes = null,
            )
        }
        if (faded) {
            engine.setVolume(0f)
        }
        if (pausedAtMs == null) pausedAtMs = clock()
        engine.pause()
        engine.setVolume(FULL_VOLUME)
        scope.launch { persistProgress() }
    }

    private suspend fun onEngineState(engineState: AudiobookPlaybackEngineState) {
        val before = _state.value
        val tracks = before.tracks
        if (before.bookId == null || tracks.isEmpty()) {
            listeningSessions.onPlaybackChanged(null, false)
            _state.update {
                it.copy(
                    isPlaying = engineState.isPlaying && !engineState.ended,
                    playbackSpeed = engineState.playbackSpeed.takeIf { speed -> speed > 0f } ?: it.playbackSpeed,
                )
            }
            return
        }
        val index = engineState.currentTrackIndex.coerceIn(0, tracks.lastIndex)
        val trackDuration = tracks[index].durationMs.coerceAtLeast(0L)
        val durationMs = engineState.durationMs.takeIf { it > 0L } ?: trackDuration
        val positionMs = engineState.positionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        val totalDurationMs = tracks.sumOf { it.durationMs.coerceAtLeast(0L) }
        val elapsedBefore = tracks.take(index).sumOf { it.durationMs.coerceAtLeast(0L) }
        val isPlaying = engineState.isPlaying && !engineState.ended
        _state.value =
            before.copy(
                currentTrackIndex = index,
                positionMs = positionMs,
                durationMs = durationMs,
                totalDurationMs = totalDurationMs,
                totalElapsedMs = (elapsedBefore + positionMs).coerceIn(0L, totalDurationMs),
                isPlaying = isPlaying,
                playbackSpeed = engineState.playbackSpeed.takeIf { it > 0f } ?: before.playbackSpeed,
            )
        listeningSessions.onPlaybackChanged(before.bookId, isPlaying)
        val chapterChanged = index != before.currentTrackIndex
        val paused = before.isPlaying && !isPlaying
        if (paused && pausedAtMs == null) {
            pausedAtMs = clock()
        } else if (isPlaying) {
            pausedAtMs = null
        }
        if (chapterChanged || paused) {
            persistProgress()
        }
    }

    private suspend fun persistProgress(snapshot: AudiobookPlaybackUiState = _state.value) {
        persistMutex.withLock {
            val bookId = snapshot.bookId ?: return
            val userId = activeUserProvider.currentUserId() ?: return
            if (snapshot.tracks.isEmpty()) return
            val tracks =
                snapshot.tracks.map { track ->
                    AudiobookProgressTrack(
                        fileName =
                            track.localPath
                                ?.let { File(it).name }
                                .orEmpty()
                                .ifBlank { track.id },
                        durationMs = track.durationMs,
                    )
                }
            val write =
                AudiobookProgressCodec.write(
                    trackIndex = snapshot.currentTrackIndex,
                    positionMs = snapshot.positionMs,
                    tracks = tracks,
                ) ?: return
            val stamp = readerRepository.stampNowMillis()
            val progress =
                ReadingProgress(
                    id = "progress-$bookId",
                    bookId = bookId,
                    cfiLocation = write.cfiLocation,
                    percentage = write.percentage.toFloat(),
                    updatedAtEpochMillis = stamp,
                    locatorJson = write.locatorJson,
                )
            readerRepository.upsertProgress(progress, userId)
            readerRepository.updateBookReadingState(bookId, userId, write.percentage.toFloat(), stamp)
        }
    }
}

private fun optimisticSeek(
    current: AudiobookPlaybackUiState,
    index: Int,
    positionMs: Long,
    durationMs: Long,
): AudiobookPlaybackUiState {
    val totalDurationMs = current.totalDurationMs
    val elapsedBefore = current.tracks.take(index).sumOf { it.durationMs.coerceAtLeast(0L) }
    return current.copy(
        currentTrackIndex = index,
        positionMs = positionMs,
        durationMs = durationMs,
        totalElapsedMs = (elapsedBefore + positionMs).coerceIn(0L, totalDurationMs),
    )
}

private fun effectiveDuration(state: AudiobookPlaybackUiState): Long =
    state.durationMs.takeIf { it > 0L }
        ?: state.tracks
            .getOrNull(state.currentTrackIndex)
            ?.durationMs
            ?.coerceAtLeast(0L)
        ?: 0L

private fun AudiobookTrackEntity.toDomain(): AudiobookTrack =
    AudiobookTrack(
        id = id,
        bookId = bookId,
        trackIndex = trackIndex,
        title = title,
        localPath = localPath,
        remoteUrl = remoteUrl,
        durationMs = durationMs,
        byteSize = byteSize,
    )

private fun ReadingProgress.toProgressRow(): AudiobookProgressRow =
    AudiobookProgressRow(
        cfiLocation = cfiLocation,
        updatedAt = Instant.ofEpochMilli(updatedAtEpochMillis).toString(),
    )

private fun isSupportedPlaybackSpeed(speed: Float): Boolean = AUDIOBOOK_PLAYBACK_SPEEDS.any { kotlin.math.abs(it - speed) < SPEED_EPSILON }
