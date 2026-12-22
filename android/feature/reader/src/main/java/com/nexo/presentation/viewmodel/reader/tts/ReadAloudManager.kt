package com.nexo.presentation.viewmodel.reader.tts

import android.util.Log
import com.nexo.presentation.viewmodel.reader.SleepTimerManager
import com.nexo.presentation.viewmodel.reader.htmlToPlainText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType

/**
 * Orchestrates Read Aloud playback state, sentence progression, 1-sentence neural
 * lookahead prefetch, Readium ephemeral highlight locator, auto-page-turn,
 * chapter advancement, voice selection, and [SleepTimerManager] integration
 * (`docs/READ-ALOUD-CONTRACT.md` §2, §4).
 */
class ReadAloudManager(
    private val scope: CoroutineScope,
    private val ttsEngine: TtsEngine,
    val voicePackManager: VoicePackManager,
    private val sleepTimerManager: SleepTimerManager,
    private val preferences: ReadAloudPreferences? = null,
    private val neuralEngine: PcmTtsEngine? = null,
    private val onNavigateToLocator: (Locator) -> Unit = {},
    private val onAdvanceChapter: () -> Boolean = { false },
    private val onPreviousChapter: () -> Boolean = { false },
    private val onNotice: (String) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state =
        MutableStateFlow(
            ReadAloudUiState(
                speed = preferences?.loadSpeed() ?: 1.0f,
                selectedPackId =
                    preferences
                        ?.loadSelectedPackId()
                        ?.takeIf { voicePackManager.isInstalled(it) }
                        ?: VoicePackCatalog.DEVICE_ID,
                selectedSpeakerId = preferences?.loadSelectedSpeakerId(),
            ),
        )
    val state: StateFlow<ReadAloudUiState> = _state.asStateFlow()

    val voicePackStatuses: StateFlow<Map<String, VoicePackStatus>> = voicePackManager.statuses
    val totalStorageBytes: StateFlow<Long> = voicePackManager.totalStorageBytes

    private data class PrefetchKey(
        val chapterIndex: Int,
        val sentenceIndex: Int,
        val packId: String,
        val speakerIndex: Int,
        val speed: Float,
    )

    private data class PrefetchSlot(
        val key: PrefetchKey,
        val deferred: Deferred<Result<SynthesizedAudio>>,
    )

    private var sentences: List<SpokenSentence> = emptyList()
    private var activePublication: Publication? = null
    private var activeChapterLink: Link? = null
    private var activeChapterIndex: Int = -1
    private var playbackJob: Job? = null
    private var previewJob: Job? = null
    private var prefetchSlot: PrefetchSlot? = null
    private var lastLoadedBookId: String? = null
    private var neuralFallbackNotified: Boolean = false

    init {
        // Hook into existing SleepTimerManager: when the sleep timer finishes,
        // pause playback cleanly.
        scope.launch {
            sleepTimerManager.state.collect { timerState ->
                if (timerState.isFinished && _state.value.isPlaying) {
                    pause()
                }
            }
        }
    }

    /**
     * Toggles the Read Aloud bar from the reader top bar button (§2.1).
     * Opening starts reading from the first visible sentence on the current page
     * (or resumes if paused on the same book).
     */
    fun toggleReadAloud(
        bookId: String?,
        publication: Publication?,
        currentLocator: Locator?,
    ) {
        if (_state.value.isBarVisible) {
            close()
            return
        }
        _state.update { it.copy(isBarVisible = true, errorMessage = null) }
        if (bookId != null && bookId == lastLoadedBookId && _state.value.status == ReadAloudStatus.PAUSED && sentences.isNotEmpty()) {
            resume()
        } else {
            lastLoadedBookId = bookId
            startFromLocator(publication, currentLocator)
        }
    }

    fun togglePlayPause(
        publication: Publication?,
        currentLocator: Locator?,
    ) {
        when (_state.value.status) {
            ReadAloudStatus.PLAYING -> pause()
            ReadAloudStatus.PAUSED -> {
                if (sentences.isNotEmpty()) {
                    resume()
                } else {
                    startFromLocator(publication, currentLocator)
                }
            }
            ReadAloudStatus.IDLE, ReadAloudStatus.ERROR -> startFromLocator(publication, currentLocator)
            ReadAloudStatus.LOADING -> Unit
        }
    }

    fun startFromLocator(
        publication: Publication?,
        currentLocator: Locator?,
    ) {
        if (publication == null) {
            setError("No readable EPUB chapter available yet.")
            return
        }
        playbackJob?.cancel()
        cancelPrefetch()
        stopAllEngines()
        activePublication = publication

        playbackJob =
            scope.launch {
                _state.update { it.copy(status = ReadAloudStatus.LOADING, errorMessage = null) }
                val loaded = loadChapterSentences(publication, currentLocator)
                if (loaded == null || loaded.sentences.isEmpty()) {
                    setError("No readable text found on this chapter.")
                    return@launch
                }
                activeChapterLink = loaded.link
                activeChapterIndex = loaded.readingOrderIndex
                sentences = loaded.sentences
                playFromIndex(loaded.startIndex)
            }
    }

    /**
     * Starts playback directly from a pre-segmented sentence list.
     * Used by unit tests to exercise the prefetch & playback state machine
     * deterministically without a Readium EPUB publication.
     */
    internal fun startWithSentences(
        sentenceList: List<SpokenSentence>,
        startIndex: Int = 0,
        chapterIndex: Int = 0,
    ) {
        playbackJob?.cancel()
        cancelPrefetch()
        stopAllEngines()
        activePublication = null
        activeChapterLink = null
        activeChapterIndex = chapterIndex
        sentences = sentenceList
        if (sentenceList.isEmpty()) return
        val clampedStart = startIndex.coerceIn(sentenceList.indices)
        _state.update { it.copy(isBarVisible = true, errorMessage = null) }
        playbackJob = scope.launch { playFromIndex(clampedStart) }
    }

    fun pause() {
        playbackJob?.cancel()
        playbackJob = null
        cancelPrefetch()
        stopAllEngines()
        _state.update {
            if (it.status == ReadAloudStatus.PLAYING || it.status == ReadAloudStatus.LOADING) {
                it.copy(status = ReadAloudStatus.PAUSED)
            } else {
                it
            }
        }
    }

    fun resume() {
        if (sentences.isEmpty()) return
        playbackJob?.cancel()
        cancelPrefetch()
        val idx = _state.value.currentSentenceIndex.coerceIn(sentences.indices)
        playbackJob = scope.launch { playFromIndex(idx) }
    }

    fun nextSentence() {
        if (sentences.isEmpty()) return
        cancelPrefetch()
        val nextIdx = _state.value.currentSentenceIndex + 1
        if (nextIdx < sentences.size) {
            jumpToSentence(nextIdx)
        } else {
            advanceToNextChapter(autoPlay = _state.value.isPlaying)
        }
    }

    fun previousSentence() {
        if (sentences.isEmpty()) return
        cancelPrefetch()
        val curIdx = _state.value.currentSentenceIndex
        if (curIdx > 0) {
            jumpToSentence(curIdx - 1)
        } else {
            val pub = activePublication ?: return
            val prevChapterIdx = activeChapterIndex - 1
            if (prevChapterIdx >= 0 && prevChapterIdx < pub.readingOrder.size) {
                val wasPlaying = _state.value.isPlaying
                playbackJob?.cancel()
                stopAllEngines()
                onPreviousChapter()
                playbackJob =
                    scope.launch {
                        val prevLink = pub.readingOrder[prevChapterIdx]
                        val loaded = loadLinkSentences(pub, prevLink, prevChapterIdx, startAtEnd = true)
                        if (loaded != null && loaded.sentences.isNotEmpty()) {
                            activeChapterLink = loaded.link
                            activeChapterIndex = loaded.readingOrderIndex
                            sentences = loaded.sentences
                            if (wasPlaying) {
                                playFromIndex(loaded.startIndex)
                            } else {
                                showPausedSentence(loaded.startIndex)
                            }
                        }
                    }
            }
        }
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 2.0f)
        preferences?.saveSpeed(clamped)
        cancelPrefetch()
        val wasPlaying = _state.value.isPlaying
        _state.update { it.copy(speed = clamped) }
        if (wasPlaying) {
            val curIdx = _state.value.currentSentenceIndex
            jumpToSentence(curIdx)
        }
    }

    fun cycleSpeed() {
        val options = VoicePackCatalog.SPEED_OPTIONS
        val currentIdx = options.indexOfFirst { kotlin.math.abs(it - _state.value.speed) < 0.01f }
        val nextSpeed = options[(currentIdx + 1) % options.size]
        setSpeed(nextSpeed)
    }

    fun selectVoice(
        packId: String,
        speakerId: String? = null,
    ) {
        if (!voicePackManager.isInstalled(packId)) return
        val pack = VoicePackCatalog.findById(packId) ?: return
        val resolvedSpeaker = speakerId ?: pack.speakers.firstOrNull()?.id
        preferences?.saveSelectedPackId(packId)
        preferences?.saveSelectedSpeakerId(resolvedSpeaker)
        cancelPrefetch()
        neuralFallbackNotified = false
        val wasPlaying = _state.value.isPlaying
        _state.update {
            it.copy(
                selectedPackId = packId,
                selectedSpeakerId = resolvedSpeaker,
                errorMessage = null,
            )
        }
        if (wasPlaying) {
            jumpToSentence(_state.value.currentSentenceIndex)
        }
    }

    fun previewVoice(
        packId: String,
        speakerId: String?,
        sampleText: String,
    ) {
        val wasPlaying = _state.value.isPlaying
        if (wasPlaying) pause()
        previewJob?.cancel()
        previewJob =
            scope.launch {
                val pack = VoicePackCatalog.findById(packId)
                val speaker = pack?.speakers?.firstOrNull { it.id == speakerId } ?: pack?.speakers?.firstOrNull()
                val speed = _state.value.speed

                if (pack != null && !pack.isBuiltIn && voicePackManager.isInstalled(pack.id) && neuralEngine != null) {
                    val speakerIdx = speaker?.speakerIndex ?: 0
                    val synthResult = neuralEngine.synthesize(sampleText, pack.id, speakerIdx, speed)
                    val audio = synthResult.getOrNull()
                    if (audio != null) {
                        val playResult = neuralEngine.playPcm(audio)
                        if (playResult.isSuccess) return@launch
                        val err = playResult.exceptionOrNull()
                        if (err is CancellationException) throw err
                        runCatching { Log.w(TAG, "Neural preview playback failed", err) }
                        onNotice(err?.message ?: "Neural preview failed; falling back to device voice.")
                    } else {
                        val err = synthResult.exceptionOrNull()
                        if (err is CancellationException) throw err
                        runCatching { Log.w(TAG, "Neural preview synthesis failed", err) }
                        onNotice(err?.message ?: "Neural preview failed; falling back to device voice.")
                    }
                }

                val lang = speaker?.languageTag ?: pack?.language
                val result = ttsEngine.speak(sampleText, lang, speed)
                result.onFailure { err ->
                    runCatching { Log.w(TAG, "Preview synthesis failed", err) }
                    onNotice(err.message ?: "TTS preview failed")
                }
            }
    }

    fun openVoicePicker() {
        voicePackManager.refreshStatuses()
        _state.update { it.copy(showVoicePicker = true) }
    }

    fun dismissVoicePicker() {
        previewJob?.cancel()
        _state.update { it.copy(showVoicePicker = false) }
    }

    /**
     * Called when the user manually turns pages or jumps via TOC while playing (§2.3).
     * Pauses cleanly so Read Aloud never fights the reader's manual navigation.
     */
    fun onManualNavigation() {
        if (_state.value.isPlaying) {
            pause()
        }
    }

    fun close() {
        playbackJob?.cancel()
        playbackJob = null
        previewJob?.cancel()
        previewJob = null
        cancelPrefetch()
        stopAllEngines()
        sentences = emptyList()
        _state.update {
            it.copy(
                isBarVisible = false,
                status = ReadAloudStatus.IDLE,
                currentSentenceIndex = 0,
                totalSentences = 0,
                currentSentence = null,
                activeHighlightLocator = null,
                errorMessage = null,
                showVoicePicker = false,
            )
        }
    }

    fun onCleared() {
        close()
        ttsEngine.shutdown()
        neuralEngine?.shutdown()
    }

    internal fun hasPendingPrefetch(): Boolean = prefetchSlot?.deferred?.isActive == true

    private fun cancelPrefetch() {
        prefetchSlot?.deferred?.cancel()
        prefetchSlot = null
    }

    private fun stopAllEngines() {
        ttsEngine.stop()
        neuralEngine?.stop()
    }

    private fun jumpToSentence(index: Int) {
        if (index !in sentences.indices) return
        val wasPlaying = _state.value.isPlaying
        playbackJob?.cancel()
        cancelPrefetch()
        stopAllEngines()
        if (wasPlaying) {
            playbackJob = scope.launch { playFromIndex(index) }
        } else {
            showPausedSentence(index)
        }
    }

    private fun showPausedSentence(index: Int) {
        val sentence = sentences.getOrNull(index) ?: return
        val locator = activeChapterLink?.let { buildSentenceLocator(it, sentence) }
        _state.update {
            it.copy(
                status = ReadAloudStatus.PAUSED,
                currentSentenceIndex = index,
                totalSentences = sentences.size,
                currentSentence = sentence,
                activeHighlightLocator = locator,
                errorMessage = null,
            )
        }
        if (locator != null) {
            onNavigateToLocator(locator)
        }
    }

    private suspend fun playFromIndex(startIndex: Int) {
        var idx = startIndex
        while (scope.isActive && idx in sentences.indices) {
            val sentence = sentences[idx]
            val locator = activeChapterLink?.let { buildSentenceLocator(it, sentence) }
            _state.update {
                it.copy(
                    status = ReadAloudStatus.PLAYING,
                    currentSentenceIndex = idx,
                    totalSentences = sentences.size,
                    currentSentence = sentence,
                    activeHighlightLocator = locator,
                    errorMessage = null,
                )
            }
            if (locator != null) {
                onNavigateToLocator(locator)
            }

            val result = speakSentenceWithPrefetch(idx, sentence)
            if (result.isFailure) {
                val msg = result.exceptionOrNull()?.message ?: "Speech synthesis failed"
                setError(msg)
                return
            }

            if (sleepTimerManager.state.value.isFinished) {
                cancelPrefetch()
                _state.update { it.copy(status = ReadAloudStatus.PAUSED) }
                return
            }

            idx++
        }

        cancelPrefetch()

        // End of chapter reached
        if (sleepTimerManager.state.value.isEndOfChapter) {
            sleepTimerManager.onChapterChanged()
            _state.update { it.copy(status = ReadAloudStatus.PAUSED) }
            return
        }

        advanceToNextChapter(autoPlay = true)
    }

    private suspend fun speakSentenceWithPrefetch(
        idx: Int,
        sentence: SpokenSentence,
    ): Result<Unit> {
        val currentState = _state.value
        val pack = VoicePackCatalog.findById(currentState.selectedPackId)
        val speed = currentState.speed
        val useNeural =
            pack != null &&
                !pack.isBuiltIn &&
                voicePackManager.isInstalled(pack.id) &&
                neuralEngine != null

        if (useNeural) {
            val engine = neuralEngine!!
            val speakerIndex = resolveSpeakerIndex(pack, currentState.selectedSpeakerId)
            val key =
                PrefetchKey(
                    chapterIndex = activeChapterIndex,
                    sentenceIndex = idx,
                    packId = pack.id,
                    speakerIndex = speakerIndex,
                    speed = speed,
                )

            val audioResult = consumeOrSynthesize(engine, key, sentence.text)
            if (audioResult.isSuccess) {
                val audio = audioResult.getOrThrow()
                // 1-sentence lookahead prefetch: synthesize sentence N + 1 while sentence N plays.
                scheduleLookaheadPrefetch(
                    engine = engine,
                    nextIndex = idx + 1,
                    packId = pack.id,
                    speakerIndex = speakerIndex,
                    speed = speed,
                )
                val playResult = engine.playPcm(audio)
                if (playResult.isSuccess) {
                    return Result.success(Unit)
                }
                val playErr = playResult.exceptionOrNull()
                if (playErr is CancellationException) throw playErr
                cancelPrefetch()
                notifyNeuralFallback(playErr?.message ?: "Neural audio playback failed")
            } else {
                val synthErr = audioResult.exceptionOrNull()
                if (synthErr is CancellationException) throw synthErr
                cancelPrefetch()
                notifyNeuralFallback(synthErr?.message ?: "Neural synthesis failed")
            }
        } else if (pack != null && !pack.isBuiltIn && neuralEngine == null) {
            notifyNeuralFallback("Neural runtime is not configured")
        }

        val languageTag = resolveActiveLanguageTag()
        return ttsEngine.speak(sentence.text, languageTag, speed)
    }

    private suspend fun consumeOrSynthesize(
        engine: PcmTtsEngine,
        key: PrefetchKey,
        text: String,
    ): Result<SynthesizedAudio> {
        val existing = prefetchSlot
        prefetchSlot = null
        if (existing != null) {
            if (existing.key == key) {
                return existing.deferred.await()
            } else {
                existing.deferred.cancel()
            }
        }
        return engine.synthesize(
            text = text,
            packId = key.packId,
            speakerIndex = key.speakerIndex,
            speed = key.speed,
        )
    }

    private fun scheduleLookaheadPrefetch(
        engine: PcmTtsEngine,
        nextIndex: Int,
        packId: String,
        speakerIndex: Int,
        speed: Float,
    ) {
        cancelPrefetch()
        val nextSentence = sentences.getOrNull(nextIndex) ?: return
        val nextKey =
            PrefetchKey(
                chapterIndex = activeChapterIndex,
                sentenceIndex = nextIndex,
                packId = packId,
                speakerIndex = speakerIndex,
                speed = speed,
            )
        val deferred =
            scope.async {
                engine.synthesize(
                    text = nextSentence.text,
                    packId = packId,
                    speakerIndex = speakerIndex,
                    speed = speed,
                )
            }
        prefetchSlot = PrefetchSlot(key = nextKey, deferred = deferred)
    }

    private fun resolveSpeakerIndex(
        pack: VoicePack,
        selectedSpeakerId: String?,
    ): Int =
        pack.speakers.firstOrNull { it.id == selectedSpeakerId }?.speakerIndex
            ?: pack.speakers.firstOrNull()?.speakerIndex
            ?: 0

    private fun notifyNeuralFallback(reason: String) {
        runCatching { Log.w(TAG, "Neural TTS fallback to device voice: $reason") }
        if (!neuralFallbackNotified) {
            neuralFallbackNotified = true
            onNotice("Neural voice unavailable ($reason). Using device voice.")
        }
    }

    private fun advanceToNextChapter(autoPlay: Boolean) {
        val pub = activePublication
        val nextChapterIdx = activeChapterIndex + 1
        if (pub == null || nextChapterIdx !in pub.readingOrder.indices) {
            _state.update {
                it.copy(
                    status = ReadAloudStatus.PAUSED,
                    activeHighlightLocator = null,
                )
            }
            return
        }

        playbackJob?.cancel()
        cancelPrefetch()
        stopAllEngines()
        onAdvanceChapter()
        playbackJob =
            scope.launch {
                val nextLink = pub.readingOrder[nextChapterIdx]
                val loaded = loadLinkSentences(pub, nextLink, nextChapterIdx, startAtEnd = false)
                if (loaded != null && loaded.sentences.isNotEmpty()) {
                    activeChapterLink = loaded.link
                    activeChapterIndex = loaded.readingOrderIndex
                    sentences = loaded.sentences
                    if (autoPlay) {
                        playFromIndex(0)
                    } else {
                        showPausedSentence(0)
                    }
                } else {
                    _state.update { it.copy(status = ReadAloudStatus.PAUSED) }
                }
            }
    }

    private fun resolveActiveLanguageTag(): String? {
        val pack = VoicePackCatalog.findById(_state.value.selectedPackId)
        val speaker = pack?.speakers?.firstOrNull { it.id == _state.value.selectedSpeakerId }
        return speaker?.languageTag
            ?: pack?.language?.takeIf { it != "multi" }
            ?: activePublication?.metadata?.languages?.firstOrNull()
    }

    private fun setError(message: String) {
        runCatching { Log.w(TAG, "ReadAloud error: $message") }
        _state.update {
            it.copy(
                status = ReadAloudStatus.ERROR,
                errorMessage = message,
            )
        }
        onNotice(message)
    }

    private data class LoadedChapter(
        val link: Link,
        val readingOrderIndex: Int,
        val sentences: List<SpokenSentence>,
        val startIndex: Int,
    )

    private suspend fun loadChapterSentences(
        publication: Publication,
        currentLocator: Locator?,
    ): LoadedChapter? =
        withContext(ioDispatcher) {
            val readingOrder = publication.readingOrder
            if (readingOrder.isEmpty()) return@withContext null

            val targetHref = currentLocator?.href?.toString()?.substringBefore('#')
            val orderIndex =
                if (targetHref != null) {
                    readingOrder
                        .indexOfFirst { it.href.toString().substringBefore('#') == targetHref }
                        .takeIf { it >= 0 } ?: 0
                } else {
                    0
                }
            val link = readingOrder[orderIndex]
            val progression = currentLocator?.locations?.progression ?: 0.0
            val loaded = loadLinkSentences(publication, link, orderIndex, startAtEnd = false) ?: return@withContext null
            val startIdx =
                loaded.sentences
                    .indexOfFirst { it.progression >= progression - PROGRESSION_TOLERANCE }
                    .takeIf { it >= 0 } ?: 0
            loaded.copy(startIndex = startIdx)
        }

    private suspend fun loadLinkSentences(
        publication: Publication,
        link: Link,
        readingOrderIndex: Int,
        startAtEnd: Boolean,
    ): LoadedChapter? =
        withContext(ioDispatcher) {
            val html =
                runCatching {
                    publication
                        .get(link)
                        ?.read()
                        ?.getOrNull()
                        ?.decodeToString()
                }.getOrNull() ?: return@withContext null
            val plain = htmlToPlainText(html) ?: return@withContext null
            val list = SentenceSegmenter.segment(plain, chapterHref = link.href.toString())
            if (list.isEmpty()) return@withContext null
            val startIdx = if (startAtEnd) list.lastIndex else 0
            LoadedChapter(
                link = link,
                readingOrderIndex = readingOrderIndex,
                sentences = list,
                startIndex = startIdx,
            )
        }

    private fun buildSentenceLocator(
        link: Link,
        sentence: SpokenSentence,
    ): Locator? {
        val url = Url(link.href.toString()) ?: return null
        return Locator(
            href = url,
            mediaType = link.mediaType ?: MediaType.XHTML,
            title = link.title,
            locations = Locator.Locations(progression = sentence.progression),
            text = Locator.Text(highlight = sentence.text),
        )
    }

    companion object {
        private const val TAG = "ReadAloudManager"
        private const val PROGRESSION_TOLERANCE = 0.02

        /** Separate ephemeral Readium decoration group so TTS highlight never touches user highlights. */
        const val TTS_DECORATION_GROUP = "com.nexo.tts.active"

        /** Soft translucent blue tint distinct from user annotation colors. */
        const val TTS_HIGHLIGHT_TINT: Int = 0x4D3B82F6
    }
}
