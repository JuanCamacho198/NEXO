package com.nexo.presentation.feature.audiobook

import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.data.local.dao.AudiobookTrackDao
import com.nexo.data.local.entity.AudiobookTrackEntity
import com.nexo.data.sync.AudiobookProgressCodec
import com.nexo.data.sync.AudiobookProgressRow
import com.nexo.data.sync.AudiobookProgressTrack
import com.nexo.domain.model.AudiobookHighlightRange
import com.nexo.domain.model.Book
import com.nexo.domain.model.Bookmark
import com.nexo.domain.model.Highlight
import com.nexo.domain.model.ReadingProgress
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.testutil.TEST_USER_ID
import com.nexo.testutil.activeUserProviderFor
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AudiobookPlayerControllerTest {
    private val bookId = "book-audio-1"
    private val book =
        Book(
            id = bookId,
            title = "The Odyssey",
            author = "Homer",
            coverPath = "/covers/odyssey.jpg",
            filePath = "/audiobooks/book-audio-1",
            format = "audiobook",
            updatedAtEpochMillis = 1_000L,
        )
    private val trackEntities =
        listOf(
            AudiobookTrackEntity(
                id = "$bookId:0",
                bookId = bookId,
                trackIndex = 0,
                title = "Chapter 1",
                localPath = "/audiobooks/$bookId/001.mp3",
                remoteUrl = "https://example.invalid/001.mp3",
                durationMs = 60_000L,
                byteSize = 1_000L,
            ),
            AudiobookTrackEntity(
                id = "$bookId:1",
                bookId = bookId,
                trackIndex = 1,
                title = "Chapter 2",
                localPath = "/audiobooks/$bookId/002.mp3",
                remoteUrl = "https://example.invalid/002.mp3",
                durationMs = 120_000L,
                byteSize = 2_000L,
            ),
        )

    private class FakePlaybackEngine : AudiobookPlaybackEngine {
        private val _state = MutableStateFlow(AudiobookPlaybackEngineState())
        override val state: StateFlow<AudiobookPlaybackEngineState> = _state.asStateFlow()

        var lastRequest: AudiobookPlaybackRequest? = null
        val speedCalls = mutableListOf<Float>()
        val seekCalls = mutableListOf<Pair<Int, Long>>()
        val skipSilenceCalls = mutableListOf<Boolean>()
        val volumeBoostCalls = mutableListOf<Int>()
        val volumeCalls = mutableListOf<Float>()
        var stopCount: Int = 0
        private var durations: List<Long> = emptyList()

        override fun load(request: AudiobookPlaybackRequest) {
            lastRequest = request
            durations = request.items.map { it.durationMs }
            _state.value =
                AudiobookPlaybackEngineState(
                    isConnected = true,
                    currentTrackIndex = request.startIndex,
                    positionMs = request.startPositionMs,
                    durationMs = durations.getOrElse(request.startIndex) { 0L },
                    totalDurationMs = durations.sum(),
                    isPlaying = request.playWhenReady,
                    playbackSpeed = request.playbackSpeed,
                )
        }

        override fun play() {
            _state.update { it.copy(isPlaying = true, ended = false) }
        }

        override fun pause() {
            _state.update { it.copy(isPlaying = false) }
        }

        override fun seekTo(
            trackIndex: Int,
            positionMs: Long,
        ) {
            seekCalls += trackIndex to positionMs
            _state.update { state ->
                state.copy(
                    currentTrackIndex = trackIndex,
                    positionMs = positionMs,
                    durationMs = durations.getOrElse(trackIndex) { state.durationMs },
                    ended = false,
                )
            }
        }

        override fun setSpeed(speed: Float) {
            speedCalls += speed
            _state.update { it.copy(playbackSpeed = speed) }
        }

        override fun setSkipSilence(enabled: Boolean) {
            skipSilenceCalls += enabled
        }

        override fun setVolumeBoost(gainMillibels: Int) {
            volumeBoostCalls += gainMillibels
        }

        override fun setVolume(volume: Float) {
            volumeCalls += volume
        }

        override fun stop() {
            stopCount += 1
            _state.update { it.copy(isPlaying = false, ended = false) }
        }

        fun simulateProgress(
            trackIndex: Int,
            positionMs: Long,
            isPlaying: Boolean = _state.value.isPlaying,
        ) {
            _state.update { state ->
                state.copy(
                    currentTrackIndex = trackIndex,
                    positionMs = positionMs,
                    durationMs = durations.getOrElse(trackIndex) { state.durationMs },
                    isPlaying = isPlaying,
                )
            }
        }
    }

    private class FakeAudioSettingsStore(
        initial: AudiobookAudioSettings = AudiobookAudioSettings(),
    ) : AudiobookAudioSettingsStore {
        var current: AudiobookAudioSettings = initial
        val saved = mutableListOf<AudiobookAudioSettings>()

        override fun load(): AudiobookAudioSettings = current

        override fun save(settings: AudiobookAudioSettings) {
            current = settings
            saved += settings
        }
    }

    private val secondBookId = "book-audio-2"
    private val secondBook = book.copy(id = secondBookId, title = "The Iliad")

    private class FakePlaybackSpeedStore : AudiobookPlaybackSpeedStore {
        val speeds = mutableMapOf<String, Float>()

        override fun loadSpeed(bookId: String): Float? = speeds[bookId]

        override fun saveSpeed(
            bookId: String,
            speed: Float,
        ) {
            speeds[bookId] = speed
        }
    }

    private class Harness(
        val controller: AudiobookPlayerController,
        val engine: FakePlaybackEngine,
        val scope: CoroutineScope,
        val persisted: MutableList<ReadingProgress>,
        val persistedBookmarks: MutableList<Bookmark>,
        val persistedHighlights: MutableList<Highlight>,
        val remote: MutableStateFlow<AudiobookProgressRow?>,
        val readerRepository: ReaderRepository,
        val statsRepository: ReadingStatsRepository,
        val audioSettingsStore: FakeAudioSettingsStore,
        val playbackSpeedStore: FakePlaybackSpeedStore,
        val tracksState: MutableList<AudiobookTrackEntity>,
    )

    private fun createHarness(
        testScheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
        localProgress: ReadingProgress? = null,
        remoteRow: AudiobookProgressRow? = null,
        bookmarks: List<Bookmark> = emptyList(),
        audioSettings: AudiobookAudioSettings = AudiobookAudioSettings(),
        playbackSpeedStore: FakePlaybackSpeedStore = FakePlaybackSpeedStore(),
        initialTracks: List<AudiobookTrackEntity> = trackEntities,
        offlineDownloader: AudiobookDownloader? = null,
    ): Harness {
        val tracksState = initialTracks.toMutableList()
        val trackDao = mockk<AudiobookTrackDao>()
        coEvery { trackDao.getTracksForBook(bookId) } answers { tracksState.toList() }
        coEvery { trackDao.getTracksForBook(secondBookId) } returns trackEntities
        val libraryRepository = mockk<LibraryRepository>()
        coEvery { libraryRepository.getBookById(bookId, TEST_USER_ID) } returns book
        coEvery { libraryRepository.getBookById(secondBookId, TEST_USER_ID) } returns secondBook
        val persisted = mutableListOf<ReadingProgress>()
        val persistedBookmarks = mutableListOf<Bookmark>()
        val persistedHighlights = mutableListOf<Highlight>()
        val bookmarksFlow = MutableStateFlow(bookmarks)
        val readerRepository = mockk<ReaderRepository>()
        every { readerRepository.stampNowMillis() } returns 1_000L
        every { readerRepository.observeBookmarks(bookId, TEST_USER_ID) } returns bookmarksFlow
        every { readerRepository.observeBookmarks(secondBookId, TEST_USER_ID) } returns MutableStateFlow(emptyList())
        every { readerRepository.observeHighlights(bookId, TEST_USER_ID) } returns MutableStateFlow(emptyList())
        every { readerRepository.observeHighlights(secondBookId, TEST_USER_ID) } returns MutableStateFlow(emptyList())
        coEvery { readerRepository.upsertHighlight(any(), any()) } coAnswers {
            persistedHighlights += firstArg<Highlight>()
        }
        coEvery { readerRepository.getProgressForBook(bookId, TEST_USER_ID) } returns localProgress
        coEvery { readerRepository.getProgressForBook(secondBookId, TEST_USER_ID) } returns null
        coEvery { readerRepository.upsertProgress(any(), any()) } coAnswers {
            persisted += firstArg<ReadingProgress>()
        }
        coEvery { readerRepository.upsertBookmark(any(), any()) } coAnswers {
            val saved = firstArg<Bookmark>()
            persistedBookmarks += saved
            bookmarksFlow.value = bookmarksFlow.value.filterNot { it.id == saved.id } + saved
        }
        coEvery { readerRepository.updateBookReadingState(any(), any(), any(), any()) } returns Unit
        val remote = MutableStateFlow(remoteRow)
        val remoteSource =
            object : AudiobookRemoteProgressSource {
                override suspend fun fetch(id: String): AudiobookProgressRow? = if (id == bookId) remote.value else null
            }
        val engine = FakePlaybackEngine()
        val statsRepository = mockk<ReadingStatsRepository>()
        coEvery { statsRepository.updateReadingTime(any(), any(), any()) } returns Unit
        coEvery { statsRepository.recordReadingSession(any(), any(), any(), any()) } returns Unit
        val audioSettingsStore = FakeAudioSettingsStore(audioSettings)
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val controller =
            AudiobookPlayerController(
                trackDao = trackDao,
                libraryRepository = libraryRepository,
                readerRepository = readerRepository,
                activeUserProvider = activeUserProviderFor(TEST_USER_ID),
                remoteProgress = remoteSource,
                engine = engine,
                scope = scope,
                clock = { testScheduler.currentTime },
                persistIntervalMs = 10_000L,
                offlineDownloader = offlineDownloader,
                audioSettingsStore = audioSettingsStore,
                readingStatsRepository = statsRepository,
                playbackSpeedStore = playbackSpeedStore,
            )
        return Harness(
            controller,
            engine,
            scope,
            persisted,
            persistedBookmarks,
            persistedHighlights,
            remote,
            readerRepository,
            statsRepository,
            audioSettingsStore,
            playbackSpeedStore,
            tracksState,
        )
    }

    private fun expectedWrite(
        trackIndex: Int,
        positionMs: Long,
    ) = AudiobookProgressCodec.write(
        trackIndex = trackIndex,
        positionMs = positionMs,
        tracks = trackEntities.map { AudiobookProgressTrack(java.io.File(it.localPath.orEmpty()).name, it.durationMs) },
    )!!

    private fun ReadingProgress.toRow() =
        AudiobookProgressRow(
            cfiLocation = cfiLocation,
            updatedAt = Instant.ofEpochMilli(updatedAtEpochMillis).toString(),
        )

    @Test
    fun `playBook loads offline tracks and resumes the codec local position`() =
        runTest {
            val local =
                ReadingProgress(
                    id = "progress-$bookId",
                    bookId = bookId,
                    cfiLocation = "audio:1:30000",
                    percentage = 66.6f,
                    updatedAtEpochMillis = 2_000L,
                )
            val harness = createHarness(testScheduler, localProgress = local)
            try {
                harness.controller.playBook(bookId)

                val state = harness.controller.state.value
                assertEquals(bookId, state.bookId)
                assertEquals("The Odyssey", state.title)
                assertEquals("Homer", state.author)
                assertEquals("/covers/odyssey.jpg", state.coverPath)
                assertEquals(2, state.tracks.size)
                assertEquals(1, state.currentTrackIndex)
                assertEquals(30_000L, state.positionMs)
                assertEquals(120_000L, state.durationMs)
                assertEquals(180_000L, state.totalDurationMs)
                assertEquals(90_000L, state.totalElapsedMs)
                assertTrue(state.isPlaying)
                assertEquals(1.0f, state.playbackSpeed)
                assertNull(state.sleepTimerRemainingMs)

                val request = harness.engine.lastRequest!!
                assertEquals(1, request.startIndex)
                assertEquals(30_000L, request.startPositionMs)
                assertEquals(2, request.items.size)
                assertEquals("/audiobooks/$bookId/001.mp3", request.items[0].filePath)
                assertEquals("Chapter 1", request.items[0].title)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `playBook prefers a strictly newer remote progress row`() =
        runTest {
            val local =
                ReadingProgress(
                    id = "progress-$bookId",
                    bookId = bookId,
                    cfiLocation = "audio:0:1000",
                    percentage = 0.5f,
                    updatedAtEpochMillis = 1_000L,
                )
            val remote =
                AudiobookProgressRow(
                    cfiLocation = "audio:1:5000",
                    updatedAt = Instant.ofEpochMilli(5_000L).toString(),
                )
            val harness = createHarness(testScheduler, localProgress = local, remoteRow = remote)
            try {
                harness.controller.playBook(bookId)

                val state = harness.controller.state.value
                assertEquals(1, state.currentTrackIndex)
                assertEquals(5_000L, state.positionMs)
                assertEquals(65_000L, state.totalElapsedMs)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `playBook starts at the beginning when no progress exists`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)

                val state = harness.controller.state.value
                assertEquals(0, state.currentTrackIndex)
                assertEquals(0L, state.positionMs)
                assertEquals(0L, state.totalElapsedMs)
                assertEquals(0f, state.overallProgress, 0.0001f)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `togglePlayPause pauses playback and persists progress immediately`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 12_000L)
                assertTrue(harness.persisted.isEmpty())

                harness.controller.togglePlayPause()

                assertFalse(harness.controller.state.value.isPlaying)
                assertEquals(1, harness.persisted.size)
                val expected = expectedWrite(0, 12_000L)
                val saved = harness.persisted.single()
                assertEquals("progress-$bookId", saved.id)
                assertEquals("audio:0:12000", saved.cfiLocation)
                assertEquals(expected.cfiLocation, saved.cfiLocation)
                assertEquals(expected.percentage.toFloat(), saved.percentage, 0.0001f)
                assertEquals(expected.locatorJson, saved.locatorJson)
                coVerify {
                    harness.readerRepository.updateBookReadingState(bookId, TEST_USER_ID, expected.percentage.toFloat(), 1_000L)
                }
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `periodic persistence saves every ten seconds while playing and stops when paused`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 4_000L)

                advanceTimeBy(9_000L)
                runCurrent()
                assertTrue(harness.persisted.isEmpty())

                advanceTimeBy(1_000L)
                runCurrent()
                assertEquals(1, harness.persisted.size)
                assertEquals("audio:0:4000", harness.persisted.single().cfiLocation)

                harness.engine.simulateProgress(trackIndex = 0, positionMs = 8_000L)
                advanceTimeBy(10_000L)
                runCurrent()
                assertEquals(2, harness.persisted.size)
                assertEquals("audio:0:8000", harness.persisted.last().cfiLocation)

                harness.controller.togglePlayPause()
                harness.persisted.clear()
                advanceTimeBy(60_000L)
                runCurrent()
                assertTrue("no periodic writes while paused", harness.persisted.isEmpty())
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `seekTo clamps to the track and persists immediately`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)

                harness.controller.seekTo(trackIndex = 1, positionMs = 999_999L)

                val state = harness.controller.state.value
                assertEquals(1, state.currentTrackIndex)
                assertEquals(120_000L, state.positionMs)
                assertEquals(180_000L, state.totalElapsedMs)
                assertEquals(1 to 120_000L, harness.engine.seekCalls.last())
                assertEquals("audio:1:120000", harness.persisted.last().cfiLocation)

                harness.controller.seekTo(trackIndex = 5, positionMs = -20L)

                val clamped = harness.controller.state.value
                assertEquals(1, clamped.currentTrackIndex)
                assertEquals(0L, clamped.positionMs)
                assertEquals("audio:1:0", harness.persisted.last().cfiLocation)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `skip back and skip forward clamp within the current chapter`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 10_000L)

                harness.controller.skipBack15s()
                assertEquals(0L, harness.controller.state.value.positionMs)
                assertEquals(0 to 0L, harness.engine.seekCalls.last())

                harness.engine.simulateProgress(trackIndex = 0, positionMs = 20_000L)
                harness.controller.skipForward30s()
                assertEquals(50_000L, harness.controller.state.value.positionMs)
                assertEquals(0 to 50_000L, harness.engine.seekCalls.last())

                harness.engine.simulateProgress(trackIndex = 0, positionMs = 50_000L)
                harness.controller.skipForward30s()
                assertEquals(60_000L, harness.controller.state.value.positionMs)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `chapter navigation moves between tracks and persists the new chapter`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)

                harness.controller.nextChapter()
                assertEquals(1, harness.controller.state.value.currentTrackIndex)
                assertEquals(0L, harness.controller.state.value.positionMs)
                assertEquals("audio:1:0", harness.persisted.last().cfiLocation)

                harness.controller.nextChapter()
                assertEquals(1, harness.controller.state.value.currentTrackIndex)

                harness.controller.previousChapter()
                assertEquals(0, harness.controller.state.value.currentTrackIndex)
                assertEquals("audio:0:0", harness.persisted.last().cfiLocation)

                harness.controller.previousChapter()
                assertEquals(0, harness.controller.state.value.currentTrackIndex)
                assertEquals(0L, harness.controller.state.value.positionMs)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `a natural chapter transition persists the new track`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                assertTrue(harness.persisted.isEmpty())

                harness.engine.simulateProgress(trackIndex = 1, positionMs = 0L)

                assertEquals(1, harness.controller.state.value.currentTrackIndex)
                assertEquals("audio:1:0", harness.persisted.single().cfiLocation)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `speed control accepts supported speeds and ignores unsupported ones`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                assertEquals(listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f), AUDIOBOOK_PLAYBACK_SPEEDS)

                for (speed in AUDIOBOOK_PLAYBACK_SPEEDS) {
                    harness.controller.setPlaybackSpeed(speed)
                    assertEquals(speed, harness.controller.state.value.playbackSpeed)
                    assertEquals(speed, harness.engine.speedCalls.last())
                }

                harness.controller.setPlaybackSpeed(3.0f)
                assertEquals(2.5f, harness.controller.state.value.playbackSpeed)
                assertEquals(AUDIOBOOK_PLAYBACK_SPEEDS.size, harness.engine.speedCalls.size)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `playback speed is persisted per book and restored on reopen`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.controller.setPlaybackSpeed(1.5f)
                assertEquals(1.5f, harness.playbackSpeedStore.loadSpeed(bookId))
                assertNull(harness.playbackSpeedStore.loadSpeed(secondBookId))

                harness.controller.playBook(secondBookId)
                assertEquals(1.0f, harness.controller.state.value.playbackSpeed)
                harness.controller.setPlaybackSpeed(0.75f)
                assertEquals(0.75f, harness.playbackSpeedStore.loadSpeed(secondBookId))
                assertEquals(1.5f, harness.playbackSpeedStore.loadSpeed(bookId))

                harness.controller.playBook(bookId)
                assertEquals(1.5f, harness.controller.state.value.playbackSpeed)
                assertEquals(1.5f, harness.engine.lastRequest?.playbackSpeed)

                harness.controller.playBook(secondBookId)
                assertEquals(0.75f, harness.controller.state.value.playbackSpeed)
                assertEquals(0.75f, harness.engine.lastRequest?.playbackSpeed)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `sleep timer counts down and pauses with progress persisted at expiry`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 20_000L)
                harness.controller.setSleepTimer(15)

                assertEquals(15 * 60_000L, harness.controller.state.value.sleepTimerRemainingMs)
                assertEquals(15, harness.controller.state.value.sleepTimerPresetMinutes)
                assertFalse(harness.controller.state.value.sleepTimerEndOfChapter)

                advanceTimeBy(60_000L)
                runCurrent()
                assertEquals(14 * 60_000L, harness.controller.state.value.sleepTimerRemainingMs)
                assertTrue(harness.controller.state.value.isPlaying)

                val beforeExpiry = harness.persisted.size
                advanceTimeBy(14 * 60_000L)
                runCurrent()

                val state = harness.controller.state.value
                assertFalse(state.isPlaying)
                assertNull(state.sleepTimerRemainingMs)
                assertNull(state.sleepTimerPresetMinutes)
                assertTrue(harness.persisted.size > beforeExpiry)
                assertEquals("audio:0:20000", harness.persisted.last().cfiLocation)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `sleep timer can be turned off before expiry`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.controller.setSleepTimer(15)
                harness.controller.setSleepTimer(null)

                assertNull(harness.controller.state.value.sleepTimerRemainingMs)
                assertNull(harness.controller.state.value.sleepTimerPresetMinutes)

                advanceTimeBy(20 * 60_000L)
                runCurrent()
                assertTrue(harness.controller.state.value.isPlaying)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `skip silence and volume boost load, apply, persist and survive book load`() =
        runTest {
            val harness =
                createHarness(
                    testScheduler,
                    audioSettings = AudiobookAudioSettings(skipSilence = true, volumeBoost = AudiobookVolumeBoost.MEDIUM),
                )
            try {
                assertTrue(harness.controller.state.value.skipSilence)
                assertEquals(AudiobookVolumeBoost.MEDIUM, harness.controller.state.value.volumeBoost)
                assertTrue(harness.engine.skipSilenceCalls.last())
                assertEquals(600, harness.engine.volumeBoostCalls.last())

                harness.controller.setSkipSilence(false)
                harness.controller.setVolumeBoost(AudiobookVolumeBoost.HIGH)

                assertFalse(harness.controller.state.value.skipSilence)
                assertEquals(AudiobookVolumeBoost.HIGH, harness.controller.state.value.volumeBoost)
                assertFalse(harness.engine.skipSilenceCalls.last())
                assertEquals(1200, harness.engine.volumeBoostCalls.last())
                assertEquals(
                    listOf(
                        AudiobookAudioSettings(skipSilence = false, volumeBoost = AudiobookVolumeBoost.MEDIUM),
                        AudiobookAudioSettings(skipSilence = false, volumeBoost = AudiobookVolumeBoost.HIGH),
                    ),
                    harness.audioSettingsStore.saved,
                )

                harness.controller.playBook(bookId)
                assertFalse(harness.controller.state.value.skipSilence)
                assertEquals(AudiobookVolumeBoost.HIGH, harness.controller.state.value.volumeBoost)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `listening sessions tick every minute while playing and flush on pause`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                advanceTimeBy(60_000L)
                runCurrent()

                coVerify { harness.statsRepository.updateReadingTime(bookId, TEST_USER_ID, 1L) }
                coVerify { harness.statsRepository.recordReadingSession(bookId, 0L, 1, TEST_USER_ID) }

                advanceTimeBy(30_000L)
                runCurrent()
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 90_000L, isPlaying = false)
                runCurrent()

                coVerify { harness.statsRepository.recordReadingSession(bookId, 60_000L, 1, TEST_USER_ID) }

                advanceTimeBy(120_000L)
                runCurrent()
                coVerify(exactly = 2) { harness.statsRepository.recordReadingSession(any(), any(), any(), any()) }
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `addBookmark stores the current audio position and updates state`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 1, positionMs = 30_000L)

                harness.controller.bookmarks.addBookmark()
                runCurrent()

                val saved = harness.persistedBookmarks.single()
                assertEquals(bookId, saved.bookId)
                assertEquals("audio:1:30000", saved.cfiLocation)
                assertEquals("Chapter 2 · 0:30", saved.titleOrSnippet)
                assertNull(saved.deletedAtEpochMillis)
                assertEquals(
                    listOf(saved.id),
                    harness.controller.state.value.bookmarks
                        .map { it.id },
                )
                coVerify { harness.readerRepository.upsertBookmark(saved, TEST_USER_ID) }
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `seekToBookmark jumps to the saved audio position and filters non-audio bookmarks`() =
        runTest {
            val bookmark =
                Bookmark(
                    id = "bookmark-1",
                    bookId = bookId,
                    cfiLocation = "audio:1:45000",
                    titleOrSnippet = "Chapter 2 · 0:45",
                    updatedAtEpochMillis = 2_000L,
                    deletedAtEpochMillis = null,
                )
            val textBookmark =
                Bookmark(
                    id = "bookmark-text",
                    bookId = bookId,
                    cfiLocation = "epubcfi(/6/4)",
                    titleOrSnippet = "Chapter 1",
                    updatedAtEpochMillis = 3_000L,
                    deletedAtEpochMillis = null,
                )
            val harness = createHarness(testScheduler, bookmarks = listOf(bookmark, textBookmark))
            try {
                harness.controller.playBook(bookId)
                runCurrent()
                assertEquals(
                    listOf("bookmark-1"),
                    harness.controller.state.value.bookmarks
                        .map { it.id },
                )

                harness.engine.simulateProgress(trackIndex = 0, positionMs = 5_000L)
                harness.controller.bookmarks.seekToBookmark(bookmark)
                runCurrent()

                val state = harness.controller.state.value
                assertEquals(1, state.currentTrackIndex)
                assertEquals(45_000L, state.positionMs)
                assertEquals("audio:1:45000", harness.persisted.last().cfiLocation)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `end of chapter sleep timer pauses when the chapter changes`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 30_000L)
                harness.controller.setSleepTimerEndOfChapter()

                assertTrue(harness.controller.state.value.sleepTimerEndOfChapter)
                assertEquals(30_000L, harness.controller.state.value.sleepTimerRemainingMs)

                harness.engine.simulateProgress(trackIndex = 1, positionMs = 0L)
                advanceTimeBy(1_000L)
                runCurrent()

                val state = harness.controller.state.value
                assertFalse(state.isPlaying)
                assertNull(state.sleepTimerRemainingMs)
                assertFalse(state.sleepTimerEndOfChapter)
                assertEquals("audio:1:0", harness.persisted.last().cfiLocation)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `pauseForOverlay pauses playing audio and resumeAfterOverlay resumes it`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                assertTrue(harness.controller.state.value.isPlaying)

                harness.controller.pauseForOverlay()
                assertFalse(harness.controller.state.value.isPlaying)
                assertFalse(harness.engine.state.value.isPlaying)

                harness.controller.resumeAfterOverlay()
                assertTrue(harness.controller.state.value.isPlaying)
                assertTrue(harness.engine.state.value.isPlaying)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `pauseForOverlay does not resume playback that was already paused`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.controller.togglePlayPause()
                assertFalse(harness.controller.state.value.isPlaying)

                harness.controller.pauseForOverlay()
                harness.controller.resumeAfterOverlay()

                assertFalse(harness.controller.state.value.isPlaying)
                assertFalse(harness.engine.state.value.isPlaying)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `openAt seeks to the audiobook highlight timestamp on the loaded book`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                val range = AudiobookHighlightRange(trackIndex = 1, startMs = 42_000L, endMs = 45_000L)

                harness.controller.seekToHighlight(bookId, range)
                runCurrent()

                val state = harness.controller.state.value
                assertEquals(1, state.currentTrackIndex)
                assertEquals(42_000L, state.positionMs)
                assertEquals(1 to 42_000L, harness.engine.seekCalls.last())
                assertEquals("audio:1:42000", harness.persisted.last().cfiLocation)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `openAt applies a pending highlight seek once another book finishes loading`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                val range = AudiobookHighlightRange(trackIndex = 1, startMs = 15_000L, endMs = 16_000L)
                harness.controller.seekToHighlight(secondBookId, range)

                harness.controller.playBook(secondBookId)
                runCurrent()

                val state = harness.controller.state.value
                assertEquals(secondBookId, state.bookId)
                assertEquals(1, state.currentTrackIndex)
                assertEquals(15_000L, state.positionMs)
                val request = harness.engine.lastRequest!!
                assertEquals(1, request.startIndex)
                assertEquals(15_000L, request.startPositionMs)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `playFrom seeks to a phrase and starts playback`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.controller.togglePlayPause()
                assertFalse(harness.controller.state.value.isPlaying)

                harness.controller.playFrom(1, 5_000L)
                runCurrent()

                val state = harness.controller.state.value
                assertEquals(1, state.currentTrackIndex)
                assertEquals(5_000L, state.positionMs)
                assertTrue(state.isPlaying)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `addHighlight persists the canonical audio range with the book id`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                val range =
                    AudiobookHighlightRange(
                        trackIndex = 0,
                        startMs = 1_000L,
                        endMs = 2_500L,
                        charStart = 2,
                        charEnd = 8,
                    )

                harness.controller.addHighlight(range, "phrase", "#FACC15", note = "note")
                runCurrent()

                assertEquals(1, harness.persistedHighlights.size)
                val saved = harness.persistedHighlights.single()
                assertEquals(bookId, saved.bookId)
                assertEquals("audio:0:1000-2500:2-8", saved.cfiRange)
                assertEquals("phrase", saved.textContent)
                assertEquals("#FACC15", saved.color)
                assertEquals("note", saved.note)
                assertEquals(
                    listOf(saved.id),
                    harness.controller.state.value.highlights
                        .map { it.id },
                )
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `smart rewind rewinds 4 seconds when resuming after a 60 second pause`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 25_000L)

                harness.controller.togglePlayPause()
                assertFalse(harness.controller.state.value.isPlaying)

                advanceTimeBy(SMART_REWIND_THRESHOLD_MS)
                runCurrent()

                harness.controller.togglePlayPause()
                assertTrue(harness.controller.state.value.isPlaying)
                assertEquals(21_000L, harness.controller.state.value.positionMs)
                assertEquals(0 to 21_000L, harness.engine.seekCalls.last())
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `smart rewind clamps to zero when paused near the beginning of a chapter`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 2_000L)

                harness.controller.togglePlayPause()
                advanceTimeBy(SMART_REWIND_THRESHOLD_MS + 5_000L)
                runCurrent()

                harness.controller.togglePlayPause()
                assertEquals(0L, harness.controller.state.value.positionMs)
                assertEquals(0 to 0L, harness.engine.seekCalls.last())
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `smart rewind does not trigger after short pause or after manual seek`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 25_000L)

                // Short pause (< 60s) -> no rewind
                harness.controller.togglePlayPause()
                advanceTimeBy(30_000L)
                runCurrent()
                harness.controller.togglePlayPause()
                assertEquals(25_000L, harness.controller.state.value.positionMs)
                assertTrue(harness.engine.seekCalls.isEmpty())

                // Long pause with manual seek in between -> no rewind
                harness.controller.togglePlayPause()
                advanceTimeBy(SMART_REWIND_THRESHOLD_MS)
                runCurrent()
                harness.controller.seekTo(0, 40_000L)
                val seeksBeforeResume = harness.engine.seekCalls.size
                harness.controller.togglePlayPause()
                assertEquals(40_000L, harness.controller.state.value.positionMs)
                assertEquals(seeksBeforeResume, harness.engine.seekCalls.size)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `timed sleep timer fades volume in the last 5 seconds, pauses and restores full volume`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 15_000L)
                harness.controller.setSleepTimer(1)

                advanceTimeBy(60_000L)
                runCurrent()

                assertFalse(harness.controller.state.value.isPlaying)
                assertTrue("expected intermediate fade volume steps", harness.engine.volumeCalls.any { it in 0.01f..0.99f })
                assertTrue("expected volume to reach 0 before pause", harness.engine.volumeCalls.any { it == 0f })
                assertEquals(1.0f, harness.engine.volumeCalls.last(), 0.0001f)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `cancelling sleep timer mid-fade restores full volume`() =
        runTest {
            val harness = createHarness(testScheduler)
            try {
                harness.controller.playBook(bookId)
                harness.controller.setSleepTimer(1)

                advanceTimeBy(57_000L)
                runCurrent()
                assertTrue(harness.engine.volumeCalls.last() < 1.0f)

                harness.controller.clearSleepTimer()
                assertEquals(1.0f, harness.engine.volumeCalls.last(), 0.0001f)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `configurable skip intervals load, persist and drive skip back and forward`() =
        runTest {
            val harness =
                createHarness(
                    testScheduler,
                    audioSettings =
                        AudiobookAudioSettings(
                            skipBackSeconds = 10,
                            skipForwardSeconds = 45,
                        ),
                )
            try {
                assertEquals(10, harness.controller.state.value.skipBackSeconds)
                assertEquals(45, harness.controller.state.value.skipForwardSeconds)

                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 1, positionMs = 50_000L)

                harness.controller.skipBack15s()
                assertEquals(40_000L, harness.controller.state.value.positionMs)

                harness.controller.skipForward30s()
                assertEquals(85_000L, harness.controller.state.value.positionMs)

                harness.controller.setSkipBackSeconds(60)
                harness.controller.setSkipForwardSeconds(10)
                harness.controller.setSkipBackSeconds(99) // unsupported, ignored
                harness.controller.setSkipForwardSeconds(0) // unsupported, ignored

                assertEquals(60, harness.controller.state.value.skipBackSeconds)
                assertEquals(10, harness.controller.state.value.skipForwardSeconds)
                assertEquals(60, harness.audioSettingsStore.current.skipBackSeconds)
                assertEquals(10, harness.audioSettingsStore.current.skipForwardSeconds)

                harness.controller.skipForward30s()
                assertEquals(95_000L, harness.controller.state.value.positionMs)
                harness.controller.skipBack15s()
                assertEquals(35_000L, harness.controller.state.value.positionMs)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `dismiss stops playback, persists progress and clears active book while keeping audio settings`() =
        runTest {
            val harness =
                createHarness(
                    testScheduler,
                    audioSettings = AudiobookAudioSettings(skipSilence = true, skipBackSeconds = 30, skipForwardSeconds = 45),
                )
            try {
                harness.controller.playBook(bookId)
                harness.engine.simulateProgress(trackIndex = 0, positionMs = 18_000L)

                harness.controller.dismiss()
                runCurrent()

                val state = harness.controller.state.value
                assertNull(state.bookId)
                assertFalse(state.isPlaying)
                assertEquals(1, harness.engine.stopCount)
                assertEquals("audio:0:18000", harness.persisted.last().cfiLocation)
                assertTrue(state.skipSilence)
                assertEquals(30, state.skipBackSeconds)
                assertEquals(45, state.skipForwardSeconds)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `downloadChapter delegates to AudiobookDownloader and refreshes track state`() =
        runTest {
            val streamingTracks = trackEntities.map { it.copy(localPath = "") }
            val downloadedChapter1 = trackEntities[1]
            val downloader = mockk<AudiobookDownloader>()
            lateinit var harness: Harness
            coEvery { downloader.downloadChapter(bookId, 1, any()) } coAnswers {
                harness.tracksState[1] = downloadedChapter1
                Result.success(downloadedChapter1)
            }
            harness =
                createHarness(
                    testScheduler,
                    initialTracks = streamingTracks,
                    offlineDownloader = downloader,
                )
            try {
                harness.controller.playBook(bookId)
                assertFalse(harness.controller.state.value.hasRemovableOfflineAudio)

                harness.controller.downloadChapter(1)
                runCurrent()

                coVerify(exactly = 1) { downloader.downloadChapter(bookId, 1, any()) }
                val state = harness.controller.state.value
                assertEquals("", state.tracks[0].localPath)
                assertEquals(downloadedChapter1.localPath, state.tracks[1].localPath)
                assertTrue(state.downloadingChapterIndices.isEmpty())
                assertTrue(state.hasRemovableOfflineAudio)
                assertFalse(state.isOfflineDownloaded)
                assertFalse(state.offlineDownloadError)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `deleteChapterDownload delegates to AudiobookDownloader and refreshes track to streaming`() =
        runTest {
            val downloader = mockk<AudiobookDownloader>()
            lateinit var harness: Harness
            coEvery { downloader.deleteChapterDownload(bookId, 0) } coAnswers {
                harness.tracksState[0] = harness.tracksState[0].copy(localPath = "")
                true
            }
            harness =
                createHarness(
                    testScheduler,
                    initialTracks = trackEntities,
                    offlineDownloader = downloader,
                )
            try {
                harness.controller.playBook(bookId)
                assertTrue(harness.controller.state.value.hasRemovableOfflineAudio)

                harness.controller.deleteChapterDownload(0)
                runCurrent()

                coVerify(exactly = 1) { downloader.deleteChapterDownload(bookId, 0) }
                val state = harness.controller.state.value
                assertEquals("", state.tracks[0].localPath)
                assertEquals("https://example.invalid/001.mp3", state.tracks[0].remoteUrl)
                assertEquals(trackEntities[1].localPath, state.tracks[1].localPath)
                assertFalse(state.isOfflineDownloaded)
                assertTrue(state.hasRemovableOfflineAudio)
            } finally {
                harness.scope.cancel()
            }
        }

    @Test
    fun `removeOfflineAudio delegates to AudiobookDownloader and keeps tracks in streaming mode`() =
        runTest {
            val downloader = mockk<AudiobookDownloader>()
            lateinit var harness: Harness
            coEvery { downloader.removeOfflineAudio(bookId) } coAnswers {
                for (i in harness.tracksState.indices) {
                    if (!harness.tracksState[i].remoteUrl.isNullOrBlank()) {
                        harness.tracksState[i] = harness.tracksState[i].copy(localPath = "")
                    }
                }
                true
            }
            harness =
                createHarness(
                    testScheduler,
                    initialTracks = trackEntities,
                    offlineDownloader = downloader,
                )
            try {
                harness.controller.playBook(bookId)
                assertTrue(harness.controller.state.value.hasRemovableOfflineAudio)

                harness.controller.removeOfflineAudio()
                runCurrent()

                coVerify(exactly = 1) { downloader.removeOfflineAudio(bookId) }
                val state = harness.controller.state.value
                assertTrue(state.tracks.all { it.localPath.isNullOrBlank() })
                assertTrue(state.tracks.all { !it.remoteUrl.isNullOrBlank() })
                assertFalse(state.isOfflineDownloaded)
                assertFalse(state.hasRemovableOfflineAudio)
                assertFalse(state.isRemovingOfflineAudio)
            } finally {
                harness.scope.cancel()
            }
        }
}
