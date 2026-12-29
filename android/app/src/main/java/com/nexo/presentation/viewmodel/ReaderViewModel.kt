package com.nexo.presentation.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nexo.data.remote.supabase.SupabaseProgressSync
import com.nexo.data.session.DefinitionPreferences
import com.nexo.data.session.DictionaryMarkPreferences
import com.nexo.data.session.ReaderPreferences
import com.nexo.data.session.TranslationPreferences
import com.nexo.debug.DebugLog
import com.nexo.domain.definition.WordLanguage
import com.nexo.domain.event.UiEvent
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.Bookmark
import com.nexo.domain.model.DictionaryMarkStyle
import com.nexo.domain.model.Highlight
import com.nexo.domain.model.ReadingPosition
import com.nexo.domain.model.SearchResult
import com.nexo.domain.repository.DefinitionRepository
import com.nexo.domain.repository.DictionaryRepository
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.repository.TranslationRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.translation.NoTranslationReason
import com.nexo.domain.translation.TranslationLanguageSelection
import com.nexo.domain.translation.TranslationPolicy
import com.nexo.domain.translation.TranslationSettings
import com.nexo.domain.usecase.UpdateReadingProgressUseCase
import com.nexo.presentation.screen.pdfjs.PdfJsSpike
import com.nexo.presentation.screen.reader.BookmarkSpots
import com.nexo.presentation.viewmodel.reader.AnnotationUiState
import com.nexo.presentation.viewmodel.reader.ChromeUiState
import com.nexo.presentation.viewmodel.reader.DeviceLocale
import com.nexo.presentation.viewmodel.reader.FullscreenManager
import com.nexo.presentation.viewmodel.reader.ReaderInteractionStateHolder
import com.nexo.presentation.viewmodel.reader.ReaderLifecycleStateHolder
import com.nexo.presentation.viewmodel.reader.ReaderSettingsManager
import com.nexo.presentation.viewmodel.reader.SearchStateHolder
import com.nexo.presentation.viewmodel.reader.SearchUiState
import com.nexo.presentation.viewmodel.reader.SessionUiState
import com.nexo.presentation.viewmodel.reader.SettingsUiState
import com.nexo.presentation.viewmodel.reader.SleepTimerManager
import com.nexo.presentation.viewmodel.reader.SleepTimerUiState
import com.nexo.presentation.viewmodel.reader.cbz.findNextComicVolume
import com.nexo.presentation.viewmodel.reader.tts.AndroidDeviceTtsEngine
import com.nexo.presentation.viewmodel.reader.tts.ReadAloudAudioFocusHandler
import com.nexo.presentation.viewmodel.reader.tts.ReadAloudManager
import com.nexo.presentation.viewmodel.reader.tts.ReadAloudMetadata
import com.nexo.presentation.viewmodel.reader.tts.ReadAloudPlaybackService
import com.nexo.presentation.viewmodel.reader.tts.ReadAloudStatus
import com.nexo.presentation.viewmodel.reader.tts.ReadAloudUiState
import com.nexo.presentation.viewmodel.reader.tts.SharedPrefsReadAloudPreferences
import com.nexo.presentation.viewmodel.reader.tts.SherpaOnnxTtsEngine
import com.nexo.presentation.viewmodel.reader.tts.VoicePackManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readium.adapter.pdfium.document.PdfiumDocumentFactory
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.File

typealias BookChapter = com.nexo.presentation.viewmodel.reader.BookChapter

/**
 * ReaderViewModel — Owns the entire state of the Reader screen: book loading,
 * pagination, text selection, highlights, bookmarks, search, sleep timer,
 * settings, and fullscreen. Delegates focused sub-domains to dedicated
 * state holders (`lifecycleHolder`, `interactionHolder`, `searchStateHolder`,
 * `fullscreenManager`, `settingsManager`, `sleepTimerManager`).
 *
 * Slice flows are the single source of truth — see [searchUiState],
 * [chromeUiState], [settingsUiState], [sleepTimerUiState],
 * [sessionUiState], [annotationUiState]. Screens collect slices directly;
 * writes go through the holder owned by the VM (`viewModel.lifecycleHolder`,
 * `viewModel.interactionHolder`, …).
 *
 * Public actions are grouped by responsibility — see the section comments
 * throughout this file. The largest public surface is the text-selection
 * flow on [interactionHolder] (highlight tap, Readium selection, annotate,
 * tag/definition inputs); session navigation lives in the session owner,
 * reached via [lifecycleHolder].
 *
 * @param application Application context (needed for the Android `ViewModel` superclass).
 * @param readerRepository Source of book data, progress, and locator storage.
 * @param readingStatsRepository Source of reading-time statistics.
 * @param updateReadingProgressUseCase Use case that persists reading progress.
 * @param readerPreferences Persistent user settings (font, theme, etc.). May be `null` in tests.
 * @param defaultBookId Book to restore progress for on construction. May be `null`.
 * @param dictionaryRepository Optional dictionary backing for the "add to dictionary" flow.
+ * @param libraryRepository Optional library backing used to resolve a book's
+ *   `filePath` by id when the navigation selection carries a null/blank path
+ *   (e.g. a stale Continuar snapshot). `null` in tests without a library.
 * @param mainDispatcher Dispatcher for state-collection coroutines. Defaults to [Dispatchers.Main].
 * @param bookNotFoundMessage Already-resolved text for the reader's load-failure
 *   state (the `book_not_found` resource). Resolved at the construction site so
 *   this ViewModel carries no resource reference.
 */

/**
 * Buffer capacity of the reader's one-shot UI event flow.
 *
 * The reader's event flow is written through `tryEmit` (the holder `onEvent` /
 * `onErrorEvent` callbacks are non-suspending). A zero-capacity
 * `MutableSharedFlow` makes `tryEmit` return `false` — silently dropping the
 * event — unless a collector is suspended in `collect` at that exact instant.
 * That dropped every reader snackbar, including the clipboard confirmation, so
 * the user saw no feedback after tapping Copy.
 */
internal const val READER_UI_EVENT_BUFFER_CAPACITY = 8

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModel(
    application: Application,
    private val readerRepository: ReaderRepository,
    private val readingStatsRepository: ReadingStatsRepository,
    private val updateReadingProgressUseCase: UpdateReadingProgressUseCase,
    private val readerPreferences: ReaderPreferences? = null,
    defaultBookId: String?,
    private val dictionaryRepository: DictionaryRepository? = null,
    private val libraryRepository: LibraryRepository? = null,
    private val activeUser: ActiveUserProvider,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val supabaseProgressSync: SupabaseProgressSync? = null,
    private val translationRepository: TranslationRepository? = null,
    private val translationPreferences: TranslationPreferences? = null,
    private val definitionRepository: DefinitionRepository? = null,
    private val definitionPreferences: DefinitionPreferences? = null,
    private val bookNotFoundMessage: String,
    private val dictionaryMarkPreferences: DictionaryMarkPreferences? = null,
) : AndroidViewModel(application) {
    /**
     * Sleep timer manager — timer slice owner (SDD reader-facade-split, slice 3).
     *
     * Screens stay VM-scoped: they reach the owner through the VM
     * (`viewModel.sleepTimerManager`), never via a direct import.
     * Only this manager holds the timer MutableStateFlow and mutating funs.
     * The chapter-forwarding glue (`onChapterChanged`) is wired in the
     * lifecycle holder construction above and stays as the single glue line.
     */
    val sleepTimerManager = SleepTimerManager(viewModelScope)

    /**
     * One-shot UI events for the reader (snackbars, toasts).
     *
     * **Buffer**: [READER_UI_EVENT_BUFFER_CAPACITY] slots. Emitters reach this
     * flow through `tryEmit`; see that constant for why zero capacity drops the
     * event instead of queueing it.
     */
    private val _uiEvent = MutableSharedFlow<UiEvent>(extraBufferCapacity = READER_UI_EVENT_BUFFER_CAPACITY)

    /**
     * One-shot UI events for the reader (snackbars, toasts).
     *
     * **Emits when**: lifecycle or interaction holders emit a UI event
     *                (e.g. import errors, save confirmations).
     * **Backpressure**: default SharedFlow buffer; no replay.
     */
    val uiEvent: SharedFlow<UiEvent> = _uiEvent.asSharedFlow()

    private val _navigateToLocator = MutableSharedFlow<Locator>()

    /**
     * One-shot navigation events carrying a Readium [Locator] to jump to
     * (used by search-result taps and highlight-tap navigation).
     *
     * **Emits when**: a search result is selected (EPUB path) or a
     *                highlight is tapped that has a stored locator.
     * **Backpressure**: default SharedFlow buffer; no replay.
     */
    val navigateToLocator: SharedFlow<Locator> = _navigateToLocator.asSharedFlow()

    private val _navigateToPdfPage = MutableSharedFlow<Int>()
    val navigateToPdfPage: SharedFlow<Int> = _navigateToPdfPage.asSharedFlow()

    // ── Cluster C state holders (extracted responsibilities) ──────────

    /**
     * Search slice owner (SDD reader-facade-split, slice 1).
     *
     * Screens stay VM-scoped: they reach the owner through the VM
     * (`viewModel.searchStateHolder`), never via a direct holder import.
     * Only this holder holds the search MutableStateFlow and mutating funs.
     */
    val searchStateHolder =
        SearchStateHolder(
            scope = viewModelScope,
            onNavigateToLocator = { loc -> viewModelScope.launch { _navigateToLocator.emit(loc) } },
            onGoToChapter = { lifecycleHolder.goToChapter(it) },
            onGoToPdfPage = { lifecycleHolder.goToPdfPage(it) },
        )

    /**
     * Chrome slice owner (SDD reader-facade-split, slice 2).
     *
     * Screens stay VM-scoped: they reach the owner through the VM
     * (`viewModel.fullscreenManager`), never via a direct holder import.
     * Only this manager holds the chrome MutableStateFlow and mutating funs.
     */
    val fullscreenManager = FullscreenManager()

    /**
     * Settings slice owner (SDD reader-facade-split, slice 2).
     *
     * Screens stay VM-scoped: they reach the owner through the VM
     * (`viewModel.settingsManager`), never via a direct holder import.
     * Only this manager holds the settings MutableStateFlow and mutating funs.
     */
    val settingsManager = ReaderSettingsManager(readerPreferences)

    /** Saved dictionary words plus the chosen mark style; consumed by the EPUB and PDF readers. */
    val dictionaryMarks: StateFlow<DictionaryMarks> =
        run {
            val words =
                activeUser.userId.flatMapLatest { userId ->
                    val repository = dictionaryRepository
                    if (userId == null || repository == null) flowOf(emptyList()) else repository.observeAll(userId)
                }
            val style = dictionaryMarkPreferences?.observe() ?: flowOf(DictionaryMarkStyle.OFF)
            combine(style, words, ::buildDictionaryMarks)
                .stateIn(viewModelScope, SharingStarted.Eagerly, DictionaryMarks.Empty)
        }

    // ── Cluster A state holder ────────────────────────────────────────

    /**
     * Session slice owner (SDD reader-facade-split, slice 4).
     *
     * Screens stay VM-scoped: they reach the owner through the VM
     * (`viewModel.lifecycleHolder`), never via a direct holder import.
     * Only this holder (and its lifecycle collaborators) holds the session
     * MutableStateFlow and mutating funs.
     */
    val lifecycleHolder =
        ReaderLifecycleStateHolder(
            application = application,
            readerRepository = readerRepository,
            updateReadingProgressUseCase = updateReadingProgressUseCase,
            readingStatsRepository = readingStatsRepository,
            activeUser = activeUser,
            scope = viewModelScope,
            onChapterChanged = { sleepTimerManager.onChapterChanged() },
            onErrorEvent = { _uiEvent.tryEmit(it) },
            onSelectionCleared = { interactionHolder.onSelectionClearedFromLifecycle() },
            onNavigateToPdfPage = { page -> viewModelScope.launch { _navigateToPdfPage.emit(page) } },
            onNavigateToLocator = { loc -> viewModelScope.launch { _navigateToLocator.emit(loc) } },
            onBookLoaded = { bookId -> interactionHolder.observeBook(bookId) },
            mainDispatcher = mainDispatcher,
            supabaseProgressSync = supabaseProgressSync,
            pdfNeedsReadiumPublication = !PdfJsSpike.ACTIVE,
        )

    // ── Cluster B state holder ────────────────────────────────────────

    /**
     * Annotation slice owner (SDD reader-uiState-cleanup, S7).
     *
     * Screens stay VM-scoped: they reach the owner through the VM
     * (`viewModel.interactionHolder`), never via a direct holder import.
     * Public since S7 deleted the 30 `@Deprecated` VM delegates — callers
     * invoke holder methods directly for writes and collect
     * [annotationUiState] for reads.
     */
    val interactionHolder =
        ReaderInteractionStateHolder(
            readerRepository = readerRepository,
            dictionaryRepository = dictionaryRepository,
            activeUser = activeUser,
            scope = viewModelScope,
            onEvent = { _uiEvent.tryEmit(it) },
            appContext = application,
            mainDispatcher = mainDispatcher,
            translationRepository = translationRepository,
            definitionRepository = definitionRepository,
        )

    /**
     * Emitted when the WebView/Readium selection should be cleared.
     *
     * **Emits when**: the lifecycle holder detects a book swap that should
     *                wipe the in-flight selection (delegated to
     *                [ReaderInteractionStateHolder]).
     * **Backpressure**: default SharedFlow buffer; no replay.
     */
    val clearSelectionEvent: SharedFlow<Unit> = interactionHolder.clearSelectionEvent

    /**
     * Search slice re-export (SDD reader-facade-split, slice 1).
     *
     * Read-only view of the search owner state — the single source of truth
     * for active flag, query, results, and in-flight flag.
     */
    val searchUiState: StateFlow<SearchUiState> = searchStateHolder.state

    /**
     * Chrome slice re-export (SDD reader-facade-split, slice 2).
     *
     * Read-only view of the chrome owner state — the single source of truth
     * for fullscreen.
     */
    val chromeUiState: StateFlow<ChromeUiState> = fullscreenManager.state

    /**
     * Settings slice re-export (SDD reader-facade-split, slice 2).
     *
     * Read-only view of the settings owner state — the single source of truth
     * for reader settings and the split-settings sheet flag.
     */
    val settingsUiState: StateFlow<SettingsUiState> = settingsManager.state

    /**
     * Sleep-timer slice re-export (SDD reader-facade-split, slice 3).
     *
     * Read-only view of the timer owner state — the single source of truth
     * for active/remaining/finished/EOC state.
     */
    val sleepTimerUiState: StateFlow<SleepTimerUiState> = sleepTimerManager.state

    /**
     * Voice pack download & storage manager for Read Aloud (`docs/READ-ALOUD-CONTRACT.md`).
     */
    val voicePackManager: VoicePackManager =
        VoicePackManager(
            modelsRootDir =
                runCatching { File(application.filesDir, VoicePackManager.MODELS_DIR_NAME) }
                    .getOrElse { File(System.getProperty("java.io.tmpdir"), VoicePackManager.MODELS_DIR_NAME) },
            scope = viewModelScope,
        )

    /**
     * Read Aloud playback & Readium sync orchestrator (`docs/READ-ALOUD-CONTRACT.md`).
     */
    val readAloudManager: ReadAloudManager =
        ReadAloudManager(
            scope = viewModelScope,
            ttsEngine = AndroidDeviceTtsEngine(application),
            voicePackManager = voicePackManager,
            sleepTimerManager = sleepTimerManager,
            preferences = runCatching { SharedPrefsReadAloudPreferences(application) }.getOrNull(),
            neuralEngine = SherpaOnnxTtsEngine(voicePackManager = voicePackManager),
            onNavigateToLocator = { loc -> viewModelScope.launch { _navigateToLocator.emit(loc) } },
            onGoToPdfPage = { page -> lifecycleHolder.goToPdfPage(page) },
            onAdvanceChapter = {
                val cur = lifecycleHolder.state.value.currentChapterIndex
                val total = lifecycleHolder.state.value.chapters.size
                if (cur + 1 < total) {
                    lifecycleHolder.goToNextChapter()
                    true
                } else {
                    false
                }
            },
            onPreviousChapter = {
                val cur = lifecycleHolder.state.value.currentChapterIndex
                if (cur > 0) {
                    lifecycleHolder.goToPreviousChapter()
                    true
                } else {
                    false
                }
            },
            onNotice = { msg ->
                val ttsState = readAloudManager.state.value
                // Avoid duplicating the inline error banner already shown inside ReadAloudBar.
                if (!ttsState.isBarVisible || ttsState.errorMessage != msg) {
                    _uiEvent.tryEmit(UiEvent.ShowSnackbar(msg))
                }
            },
            onPlaybackNotificationChange = { notificationState ->
                if (notificationState != null) {
                    ReadAloudPlaybackService.startOrUpdate(application, notificationState)
                } else {
                    ReadAloudPlaybackService.stop(application)
                }
            },
            openPdfPublication = { path -> openPdfForReadAloud(application, path) },
            metadataProvider = {
                val session = lifecycleHolder.state.value
                val title =
                    session.readiumPublication?.metadata?.title
                        ?: session.bookFilePath?.let { File(it).nameWithoutExtension }.orEmpty()
                ReadAloudMetadata(
                    bookTitle = title,
                    sectionTitle = session.chapterTitle,
                )
            },
        )

    /**
     * Read Aloud slice re-export.
     */
    val readAloudUiState: StateFlow<ReadAloudUiState> = readAloudManager.state

    /**
     * Session slice re-export (SDD reader-facade-split, slice 4).
     *
     * Read-only view of the session owner state — the single source of truth
     * for book identity, loading state, chapter/position, and progress.
     */
    val sessionUiState: StateFlow<SessionUiState> = lifecycleHolder.state

    /**
     * Next comic volume in the same series present in the active user's library, or `null`
     * when the current book is not a CBZ comic or is the final volume of its series.
     */
    val nextComicVolume: StateFlow<Book?> =
        run {
            val libraryFlow =
                activeUser.userId.flatMapLatest { userId ->
                    val repo = libraryRepository
                    if (userId == null || repo == null) flowOf(emptyList()) else repo.observeLibrary(userId)
                }
            combine(sessionUiState, libraryFlow) { session, books ->
                if (session.bookFormat != BookFormat.CBZ) return@combine null
                val currentId = session.selectedBookId ?: return@combine null
                val currentBook = books.firstOrNull { it.id == currentId } ?: return@combine null
                findNextComicVolume(currentBook, books)
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
        }

    /**
     * Annotation slice re-export (SDD reader-facade-split, slice 5).
     *
     * Read-only view of the annotation owner state — the single source of
     * truth for text selection, highlights, bookmarks, note modal, tag
     * input, highlights panel, and the definition input.
     *
     * Owner: [interactionHolder] ([ReaderInteractionStateHolder]). Reads via
     * [annotationUiState]; writes via `viewModel.interactionHolder.X` (the
     * holder is reachable through the VM, never imported directly from screens).
     */
    val annotationUiState: StateFlow<AnnotationUiState> = interactionHolder.state

    init {
        if (!defaultBookId.isNullOrBlank()) {
            lifecycleHolder.restoreProgressForBook(defaultBookId)
        }

        // S7: no VM-side merge collectors remain. Session state is owned by
        // the lifecycle holder (previewText included since S4); annotation
        // state is owned by the interaction holder, whose Room highlights
        // observation (`observeBook`) feeds annotationUiState directly.
        // Typography -> exact reflow wiring lives in the lifecycle
        // owner (SDD reader-facade-split, T5); the VM only supplies density.
        lifecycleHolder.observeTypographyConfig(
            settingsManager.state,
            getApplication<android.app.Application>().resources.displayMetrics.density,
        )

        readAloudManager.attachAudioFocusHandler(
            ReadAloudAudioFocusHandler(
                context = application,
                onPauseForFocusLoss = { transient ->
                    if (transient) {
                        readAloudManager.pauseForTransientFocusLoss()
                    } else {
                        readAloudManager.pause()
                    }
                },
                onResumeFromFocusGain = {
                    if (readAloudManager.state.value.status == ReadAloudStatus.PAUSED) {
                        readAloudManager.resume()
                    }
                },
                onDuckStateChanged = { ducked -> readAloudManager.setDucked(ducked) },
                onBecomingNoisy = { readAloudManager.pause() },
            ),
        )

        ReadAloudPlaybackService.bindControls(
            object : ReadAloudPlaybackService.Controls {
                override fun onPlay() {
                    val session = lifecycleHolder.state.value
                    readAloudManager.togglePlayPause(
                        publication = session.readiumPublication,
                        currentLocator = session.readiumLocator,
                        bookFilePath = session.bookFilePath,
                        currentPdfPage = session.currentPdfPage,
                    )
                }

                override fun onPause() {
                    readAloudManager.pause()
                }

                override fun onNext() {
                    readAloudManager.nextSentence()
                }

                override fun onPrevious() {
                    readAloudManager.previousSentence()
                }

                override fun onStop() {
                    readAloudManager.close()
                }
            },
        )
    }

    fun rateCurrentBook(rating: Int?) {
        val bookId = sessionUiState.value.selectedBookId ?: return
        viewModelScope.launch { libraryRepository?.setRating(bookId, activeUser.requireUserId(), rating) }
    }

    // ── Book Loading ──────────────────────────────────────────────────

    // Slice 4 (SDD reader-facade-split, T5): the navigateToCfiAfterLoad
    // pass-through delegate was deleted — callers reach the owner through
    // the VM (`viewModel.lifecycleHolder.navigateToCfiAfterLoad(...)`).
    // [loadBook] below stays: it orchestrates holders + fullscreen + the
    // pending-CFI wait, it is not a pass-through.

    // ── Selection translation ─────────────────────────────────────────

    /**
     * Translates the current reader selection into the reader's configured
     * target language and opens the anchored translation panel.
     *
     * **Language decision** — the full cascade lives in
     * [TranslationPolicy.resolveLanguageResolution]; this method's only job is
     * to read its inputs:
     *
     * - **Target** = [TranslationSettings.targetLanguage] when the reader chose
     *   one, else the DEVICE locale (never the app's UI locale; see [DeviceLocale]).
     *   There is no per-book target and there must never be one.
     * - **Source** = this book's choice, else the account choice, else the book's
     *   `language`, else a detection over the SELECTION, else a detection over the
     *   PAGE, else an honest refusal.
     *
     * When the resolution refuses, the panel opens carrying the reason instead of
     * reaching the network. The book lookup is best-effort: a missing repository
     * or book simply skips the book metadata step.
     */
    suspend fun loadQuoteBook(): Book? {
        val bookId = sessionUiState.value.selectedBookId ?: return null
        val repo = libraryRepository ?: return null
        return runCatching { repo.getBookById(bookId, activeUser.requireUserId()) }.getOrNull()
    }

    fun onTranslateSelection() {
        // The DEVICE locale, never `Locale.getDefault()`: the latter is overridden
        // by `AppCompatDelegate.setApplicationLocales` when the reader changes the
        // app's display language, which silently turned "follow the device" into
        // "follow the app's UI language" and made a Spanish book on an English
        // phone refuse. See [DeviceLocale].
        val target = DeviceLocale.languageTag(DeviceLocale.deviceLocales(getApplication()))
        val selectedText =
            interactionHolder.state.value.selectedText
                .orEmpty()
        // The page context: the chapter head (EPUB only, ~600 chars), already
        // extracted and reactive in the session owner. Blank for PDFs.
        val pageText = sessionUiState.value.previewText
        val settings = translationPreferences?.load() ?: TranslationSettings()
        val bookId = sessionUiState.value.selectedBookId
        val repo = libraryRepository

        if (bookId == null || repo == null) {
            dispatchTranslation(
                settings = settings,
                bookLanguage = null,
                systemLanguage = target,
                selectedText = selectedText,
                bookSourceLanguage = null,
                pageText = pageText,
            )
            return
        }
        viewModelScope.launch {
            val bookLanguage =
                runCatching { repo.getBookById(bookId, activeUser.requireUserId()) }
                    .getOrNull()
                    ?.language
            // The per-book SOURCE choice, read for THIS book only. Never a
            // per-book target (invariant 1): only the source level exists.
            val bookSource = translationPreferences?.bookSource(bookId)
            dispatchTranslation(
                settings = settings,
                bookLanguage = bookLanguage,
                systemLanguage = target,
                selectedText = selectedText,
                bookSourceLanguage = bookSource,
                pageText = pageText,
            )
        }
    }

    /**
     * Resolves the pair for the current selection and hands it to the panel.
     *
     * The resolution is pure ([TranslationPolicy.resolveLanguageResolution]), so
     * this is the only place the cascade's inputs are read. [pageText] is passed
     * as its OWN argument and never joined with [selectedText]: the selection and
     * the page are detected separately, selection first (invariant 5).
     */
    private fun dispatchTranslation(
        settings: TranslationSettings,
        bookLanguage: String?,
        systemLanguage: String,
        selectedText: String,
        bookSourceLanguage: String? = null,
        pageText: String? = null,
    ) {
        val resolution =
            TranslationPolicy.resolveLanguageResolution(
                settings = settings,
                bookLanguage = bookLanguage,
                systemLanguage = systemLanguage,
                selectedText = selectedText,
                bookSourceLanguage = bookSourceLanguage,
                pageText = pageText,
            )
        val resolved = resolution.pair
        if (resolved == null) {
            // Carry the reason the resolver produced so the panel names the cause
            // instead of blaming the text. There is no pair to show, so the bar's
            // pair is empty — but the refusal state still renders the bar, which
            // is where the reader can fix a collision or an unknown source.
            interactionHolder.onTranslationUnavailable(
                reason = resolution.reason ?: NoTranslationReason.UNKNOWN_SOURCE,
                languages = TranslationLanguageSelection.EMPTY,
            )
            return
        }
        interactionHolder.onTranslate(
            sourceLanguage = resolved.source,
            targetLanguage = resolved.target,
            languages = TranslationLanguageSelection(pair = resolved, sourceOrigin = resolution.sourceOrigin),
        )
    }

    // ── Language bar actions (Group 2) ────────────────────────────────

    /**
     * The reader picked a SOURCE in the language bar, or cleared it to
     * "Automatic (detect)".
     *
     * A [language] of `null` CLEARS this book's choice — it does not write
     * "automatic" (see [TranslationPreferences.bookSource]). A non-null value is
     * stored for THIS BOOK only: the source has a per-book level, the destination
     * does not (invariant 1).
     *
     * The write is scoped to whatever book is selected at call time, not to a
     * captured id, so a change that lands after the reader opened another book
     * cannot leak into the first one.
     *
     * Either way the translation then RE-RUNS for the same selection: a language
     * change is not a new selection and does not close the panel (invariant 7).
     */
    fun onTranslationSourceChosen(language: String?) {
        val bookId = sessionUiState.value.selectedBookId
        if (bookId.isNullOrBlank()) return
        if (language.isNullOrBlank()) {
            translationPreferences?.clearBookSource(bookId)
        } else {
            translationPreferences?.saveBookSource(bookId, language)
        }
        retranslateCurrentSelection()
    }

    /**
     * The reader picked a DESTINATION in the language bar.
     *
     * The destination is account-wide and never per-book (invariant 1): writing
     * it here stores the reader's preference for every book, not for the one on
     * screen. The panel then re-runs the same selection (invariant 7).
     */
    fun onTranslationTargetChosen(language: String?) {
        val store = translationPreferences ?: return
        store.save(store.load().copy(targetLanguage = language))
        retranslateCurrentSelection()
    }

    /**
     * Re-resolves and re-runs the translation for the selection already live in
     * the interaction store, without closing the panel.
     *
     * Deliberately re-reads every input — the selection, the page, the stored
     * choices — rather than reusing the pair from the previous run: after a
     * language change the whole cascade must be re-evaluated, because a cleared
     * book choice falls through to the account preference and may resolve
     * differently. This is [onTranslateSelection] with no new selection, which is
     * exactly what a language change is.
     */
    private fun retranslateCurrentSelection() = onTranslateSelection()

    // ── Selection definition (T7/T8, android-define-selection) ─────────

    /**
     * Looks up the definition of the current reader selection and opens the
     * anchored definition panel.
     *
     * **The two languages** (invariant 1) are resolved separately and passed
     * separately:
     *
     * - **Word language** = the current book's `language`, through
     *   [WordLanguage.fromOptional]. When the book declares none the cascade
     *   skips step 1 and assumes `en`; the panel STATES the unknown rather than
     *   hiding the guess.
     * - **Reader language** = the reader's definition-language preference through
     *   `DefinitionPreferences.resolve`, laddering stored value → app UI locale
     *   → `en`. This is NEVER the book's language: a Spanish reader defining an
     *   English word wants the definition in Spanish.
     *
     * The book lookup is best-effort, matching [onTranslateSelection]: a missing
     * repository or book resolves the word language as UNKNOWN instead of
     * failing the tap.
     */
    fun onDefineSelection() {
        val selectedText =
            interactionHolder.state.value.selectedText
                .orEmpty()
        if (selectedText.isBlank()) return
        val readerLanguage =
            definitionPreferences?.resolve(DefinitionPreferences.appLocaleLanguage())
                ?: DefinitionPreferences.DEFAULT_LANGUAGE
        val bookId = sessionUiState.value.selectedBookId
        val repo = libraryRepository

        if (bookId == null || repo == null) {
            interactionHolder.onDefineSelection(readerLanguage, WordLanguage.unknown())
            return
        }
        viewModelScope.launch {
            val bookLanguage =
                runCatching { repo.getBookById(bookId, activeUser.requireUserId()) }
                    .getOrNull()
                    ?.language
            interactionHolder.onDefineSelection(
                readerLanguage = readerLanguage,
                wordLanguage = WordLanguage.fromOptional(bookLanguage),
            )
        }
    }

    /**
     * The reader picked a DEFINITION language in the panel's selector.
     *
     * The choice is account-wide (the analogue of the translation target) and is
     * written to [DefinitionPreferences]. The lookup then RE-RUNS for the same
     * selection without closing the panel — a language change is not a new
     * selection.
     */
    fun onDefinitionLanguageChosen(language: String?) {
        definitionPreferences?.save(language)
        val readerLanguage =
            definitionPreferences?.resolve(DefinitionPreferences.appLocaleLanguage())
                ?: DefinitionPreferences.DEFAULT_LANGUAGE
        val bookId = sessionUiState.value.selectedBookId
        val repo = libraryRepository
        if (bookId == null || repo == null) {
            interactionHolder.onDefinitionLanguageChanged(readerLanguage, WordLanguage.unknown())
            return
        }
        viewModelScope.launch {
            val bookLanguage =
                runCatching { repo.getBookById(bookId, activeUser.requireUserId()) }
                    .getOrNull()
                    ?.language
            interactionHolder.onDefinitionLanguageChanged(
                readerLanguage = readerLanguage,
                wordLanguage = WordLanguage.fromOptional(bookLanguage),
            )
        }
    }

    /** Closes the definition panel, keeping the selection so the menu returns. */
    fun onDismissDefinitionPanel() = interactionHolder.onDismissDefinitionPanel()

    /**
     * The reader's current definition language, for the panel's selector. Read
     * live (the store is consulted on every read), so the selector never shows a
     * value different from the one the next lookup would use.
     */
    val definitionLanguage: String
        get() =
            definitionPreferences?.resolve(DefinitionPreferences.appLocaleLanguage())
                ?: DefinitionPreferences.DEFAULT_LANGUAGE

    /**
     * Loads a new book into the reader, replacing any current selection.
     *
     * Side effects:
     * 1. Resets the annotation coordinator (clears in-flight selection).
     * 2. Enters immersive (fullscreen) reading mode so the reader opens
     *    with the chrome auto-hidden.
     * 3. Delegates to `lifecycleHolder.loadBook` — the lifecycle state holder
     *    will emit a new [SessionUiState] with the book metadata, chapters,
     *    publication (EPUB), and `isLoading = true` until the book is ready.
     *    Highlights for the new book reach [annotationUiState] through the
     *    interaction holder's `observeBook` (wired via `onBookLoaded`).
     *
     * @param bookId Database id of the book to load.
     * @param filePath Absolute filesystem path to the book file.
     * @param format A [BookFormat.id]; an unsupported one opens the reader in an error state.
     */
    fun loadBook(
        bookId: String,
        filePath: String,
        format: String = BookFormat.EPUB.id,
    ) {
        interactionHolder.resetCoordinator()
        fullscreenManager.enterFullscreen()
        lifecycleHolder.loadBook(bookId, filePath, format)

        // When loading completes, apply any pending CFI navigation
        // (session-owned; set by NavHost via navigateToCfiAfterLoad).
        viewModelScope.launch(mainDispatcher) {
            lifecycleHolder.state.first { !it.isLoading }
            lifecycleHolder.applyPendingCfi()
        }
    }

    /**
     * Loads a book tolerating a null/blank navigation path.
     *
     * The Continuar selection snapshot can lag the nav write, so the Reader
     * may arrive with a known [bookId] but a null/blank [filePath] while the
     * file itself exists on disk. In that case the canonical `file_path` is
     * re-resolved from the library by id instead of erroring immediately.
     * Only when the id is blank or the DB has no usable path does the reader
     * surface `book_not_found` with its retry path.
     *
     * @param bookId Database id of the book to load.
     * @param filePath Navigation-carried absolute path; may be null/blank.
     * @param format A [BookFormat.id]; an unsupported one opens the reader in an error state.
     */
    fun loadBookWithFallback(
        bookId: String,
        filePath: String?,
        format: String = BookFormat.EPUB.id,
    ) {
        val navPath = filePath?.takeIf { it.isNotBlank() }
        if (navPath != null) {
            loadBook(bookId, navPath, format)
            return
        }
        if (bookId.isBlank()) {
            DebugLog.warn(TAG, "loadBookWithFallback skipped: blank book id")
            reportBookNotFound()
            return
        }
        lifecycleHolder.markLoading(bookId, format)
        viewModelScope.launch(mainDispatcher) {
            val resolved =
                try {
                    libraryRepository?.getBookById(bookId, activeUser.requireUserId())?.filePath?.takeIf { it.isNotBlank() }
                } catch (_: Exception) {
                    null
                }
            if (resolved != null) {
                DebugLog.info(TAG, "loadBookWithFallback resolved path from library bookId=$bookId")
                loadBook(bookId, resolved, format)
            } else {
                DebugLog.warn(TAG, "loadBookWithFallback unresolved bookId=$bookId")
                reportBookNotFound()
            }
        }
    }

    private fun reportBookNotFound() {
        lifecycleHolder.reportLoadError(bookNotFoundMessage)
    }

    // ── Readium Bridge ──────────────────────────────────────────────
    // (SDD reader-uiState-cleanup, S4+S7): the VM-side preview collector,
    // its private extractChapterPreviewText helper, and the S7 aggregate
    // (uiState + combines + merge collectors + 30 annotation delegates) were
    // deleted — the session owner (ReaderLifecycleStateHolder) is the single
    // source of previewText and the interaction holder owns annotation state.

    // ── Readium Bridge ──────────────────────────────────────────────
    // Slice 4 (SDD reader-facade-split, T5): onReadiumLocatorChanged,
    // onReadiumViewportChanged and onPdfDocumentLoaded pass-through delegates
    // were deleted — callers reach the owner through the VM
    // (`viewModel.lifecycleHolder`).

    // ── Search (Gap 3) ──────────────────────────────────────────────
    // Slice 1 (SDD reader-facade-split, T2): search state lives in
    // [searchStateHolder] and is re-exported as [searchUiState]. The
    // toggle/query pass-through delegates were deleted — callers reach the
    // owner through the VM (`viewModel.searchStateHolder`). The funs below
    // are owner-backed actions still routed via the VM, not pass-throughs.

    /** Clears the current search query and results without closing the search panel. */
    fun onClearSearch() = searchStateHolder.onClearSearch()

    /** Dismisses the search panel and clears any in-flight search state. */
    fun onDismissSearch() = searchStateHolder.onDismissSearch()

    /**
     * Receives the pdf.js viewer's search answer and surfaces its rows as
     * [SearchResult]s in [SearchUiState.searchResults].
     *
     * @param json JSON array of hits produced by the viewer, or null on a
     *             count-only answer (the viewer is still matching)
     * @param pending True while the viewer is still matching the query
     */
    fun onPdfSearchResults(
        json: String?,
        pending: Boolean = false,
    ) = searchStateHolder.onPdfSearchResults(json, pending)

    /**
     * Jumps the reader to the location of [result].
     *
     * Side effects:
     * 1. For EPUB: emits a [Locator] on [navigateToLocator] to scroll to the match.
     * 2. For PDF: navigates via the session owner.
     * 3. Updates `currentChapterIndex` in the session slice for the EPUB path.
     *
     * Session fields come from the session owner (slice 4), not the merge.
     */
    fun onSearchResultSelected(result: SearchResult) {
        val session = lifecycleHolder.state.value
        searchStateHolder.onSearchResultSelected(
            result = result,
            publication = session.readiumPublication,
            bookFormat = session.bookFormat,
            currentChapterIndex = session.currentChapterIndex,
        )
    }

    // ── Annotation writes (Gap 4+) — owned by Cluster B ────────────
    // S7: the 30 @Deprecated annotation delegates were deleted — callers
    // reach the owner through the VM (`viewModel.interactionHolder.*`).
    // [onHighlightSelected] below stays: it orchestrates holders + sheet
    // state, it is not a pass-through.

    // Slice 4 (SDD reader-facade-split, T5): the onToggleTocSheet
    // pass-through delegate was deleted — callers reach the owner through
    // the VM (`viewModel.lifecycleHolder.onToggleTocSheet()`).

    /**
     * Navigates to the position of [highlight].
     *
     * Side effects:
     * 1. For PDF highlights (`cfiRange` decodes to a [ReadingPosition.PdfPage]): jumps to the
     *    stored page via the session owner.
     * 2. For EPUB highlights with a stored Readium locator: emits a
     *    [Locator] on [navigateToLocator] for precise position.
     * 3. For legacy EPUB highlights without a locator: extracts the chapter
     *    index from the CFI string and navigates to the chapter start.
     * 4. Closes the highlights sheet.
     */
    fun onHighlightSelected(highlight: Highlight) {
        val cfi = highlight.cfiRange
        when (val position = ReadingPosition.decode(cfi)) {
            is ReadingPosition.PdfPage -> lifecycleHolder.goToPdfPage(position.pageIndex)
            is ReadingPosition.CbzPage -> lifecycleHolder.goToCbzPage(position.pageIndex)
            is ReadingPosition.EpubCfi, is ReadingPosition.ReadiumHref, is ReadingPosition.AudioPosition, null -> {
                // EPUB path: prefer the persisted Readium Locator (precise CFI/position)
                // over the legacy chapter-only CFI fallback.
                val locatorJson = highlight.locatorJson
                val locator = locatorJson?.let { CfiMigrator.jsonToLocator(it) }
                if (locator != null) {
                    viewModelScope.launch(mainDispatcher) {
                        _navigateToLocator.emit(locator)
                    }
                } else {
                    // Legacy CFI without a stored locator: extract spine index and
                    // map to TOC list position (spine offset fix).
                    val chapterMatch = Regex("/6/(\\d+)").find(cfi)
                    val spineIndex =
                        chapterMatch
                            ?.groupValues
                            ?.getOrNull(1)
                            ?.toIntOrNull()
                            ?.minus(1)
                    if (spineIndex != null) {
                        val chapters = lifecycleHolder.state.value.chapters
                        val listPos = chapters.indexOfFirst { it.index == spineIndex }.takeIf { it >= 0 }
                        if (listPos !=
                            null
                        ) {
                            lifecycleHolder.goToChapter(listPos)
                        } else {
                            lifecycleHolder.goToChapter(spineIndex.coerceIn(chapters.indices))
                        }
                    }
                }
            }
        }
        // S7: the aggregate is gone — close the sheet through the annotation
        // owner. Toggle is the owner's only sheet mutator; gate on the live
        // slice value so an already-closed sheet is never opened.
        if (interactionHolder.state.value.showHighlightsSheet) interactionHolder.onToggleHighlightsPanel()
    }

    // ── Bookmarks ─────────────────────────────────────────────────

    /**
     * Creates a bookmark at [cfiLocation] for [bookId] with the given [titleOrSnippet].
     *
     * @param bookId Database id of the book.
     * @param cfiLocation CFI string (EPUB) or `"pdfpage:<n>"` marker.
     * @param titleOrSnippet User-supplied title or snippet to label the bookmark.
     */
    fun createBookmark(
        bookId: String,
        cfiLocation: String,
        titleOrSnippet: String,
    ) = interactionHolder.createBookmark(bookId, cfiLocation, titleOrSnippet)

    /**
     * Creates a bookmark at the reader's current position using the
     * active Readium locator (EPUB) or PDF page as the anchor.
     */
    fun createBookmarkFromCurrentPosition() {
        val session = lifecycleHolder.state.value
        val activePage =
            if (session.bookFormat == BookFormat.CBZ) {
                session.currentCbzPage
            } else {
                session.currentPdfPage
            }
        interactionHolder.createBookmarkFromCurrentPosition(
            selectedBookId = session.selectedBookId,
            bookFormat = session.bookFormat,
            currentPdfPage = activePage,
            chapters = session.chapters,
            currentChapterIndex = session.currentChapterIndex,
            readiumLocator = session.readiumLocator,
        )
    }

    fun deleteBookmark(bookmarkId: String) = interactionHolder.deleteBookmark(bookmarkId)

    /**
     * Jumps to [bookmark]: PDF or CBZ page, else its stored Readium locator, else (legacy
     * bookmarks with only a chapter CFI) the chapter whose spine index matches.
     */
    fun onBookmarkSelected(bookmark: Bookmark) {
        val location = bookmark.cfiLocation
        BookmarkSpots.pdfPageIndexOf(location)?.let {
            lifecycleHolder.goToPdfPage(it)
            return
        }
        if (location.startsWith("pdfpage:")) return
        BookmarkSpots.cbzPageIndexOf(location)?.let {
            lifecycleHolder.goToCbzPage(it)
            return
        }
        if (location.startsWith("cbzpage:")) return
        val locator = bookmark.locatorJson?.let { CfiMigrator.jsonToLocator(it) }
        if (locator != null) {
            viewModelScope.launch(mainDispatcher) { _navigateToLocator.emit(locator) }
            return
        }
        val spineIndex =
            Regex("/6/(\\d+)")
                .find(location)
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()
                ?.minus(1) ?: return
        val chapters = lifecycleHolder.state.value.chapters
        val listPosition = chapters.indexOfFirst { it.index == spineIndex }.takeIf { it >= 0 }
        lifecycleHolder.goToChapter(listPosition ?: spineIndex.coerceIn(chapters.indices))
    }

    companion object {
        private const val TAG = "ReaderViewModel"
    }

    // ── aA Settings ──────────────────────────────────────────────────
    // Slice 2 (SDD reader-facade-split, T3): settings state lives in
    // [settingsManager] and is re-exported as [settingsUiState]. The
    // split-settings/palette pass-through delegates were deleted — callers
    // reach the owner through the VM (`viewModel.settingsManager`).

    // ── Fullscreen ───────────────────────────────────────────────────
    // Slice 2 (SDD reader-facade-split, T3): chrome state lives in
    // [fullscreenManager] and is re-exported as [chromeUiState]. The
    // toggle pass-through delegate was deleted — callers reach the owner
    // through the VM (`viewModel.fullscreenManager`).

    // ── Sleep Timer ────────────────────────────────────────────────
    // Slice 3 (SDD reader-facade-split, T4): timer state lives in
    // [sleepTimerManager] and is re-exported as [sleepTimerUiState]. The
    // start/cancel/dismiss/format pass-through delegates were deleted —
    // callers reach the owner through the VM
    // (`viewModel.sleepTimerManager`). The single documented glue line
    // (session chapter -> `timer.onChapterChanged()`) is kept verbatim in
    // the lifecycle holder wiring above.

    // ── Reader Settings ──────────────────────────────────────────────
    // Slice 2 (SDD reader-facade-split, T3): replaced by [settingsManager].
    // Callers reach the owner through the VM
    // (`viewModel.settingsManager.updateReaderSettings(...)`).

    // ── Cluster A — Delegated to ReaderLifecycleStateHolder ─────────
    // Slice 4 (SDD reader-facade-split, T5): all session pass-through
    // delegates were deleted — callers reach the owner through the VM
    // (`viewModel.lifecycleHolder.goToChapter(...)` and friends).

    override fun onCleared() {
        ReadAloudPlaybackService.bindControls(null)
        ReadAloudPlaybackService.stop(getApplication())
        readAloudManager.onCleared()
        lifecycleHolder.onCleared()
        interactionHolder.onCleared()
        super.onCleared()
    }

    private suspend fun openPdfForReadAloud(
        application: Application,
        filePath: String,
    ): Publication? =
        runCatching {
            val file = File(filePath)
            if (!file.exists()) return null
            val fileUri =
                android.net.Uri
                    .fromFile(file)
                    .toString()
            val httpClient = DefaultHttpClient()
            val assetRetriever = AssetRetriever(application.contentResolver, httpClient)
            val url = AbsoluteUrl(fileUri) ?: return null
            val asset = assetRetriever.retrieve(url).getOrNull() ?: return null
            val parser =
                DefaultPublicationParser(
                    context = application,
                    httpClient = httpClient,
                    assetRetriever = assetRetriever,
                    pdfFactory = PdfiumDocumentFactory(application),
                )
            PublicationOpener(parser).open(asset, allowUserInteraction = false).getOrNull()
        }.getOrNull()
}

class ReaderViewModelFactory(
    private val application: Application,
    private val readerRepository: ReaderRepository,
    private val readingStatsRepository: ReadingStatsRepository,
    private val readerPreferences: ReaderPreferences,
    private val defaultBookId: String?,
    private val dictionaryRepository: DictionaryRepository? = null,
    private val libraryRepository: LibraryRepository? = null,
    private val activeUser: ActiveUserProvider,
    private val supabaseProgressSync: SupabaseProgressSync? = null,
    private val translationRepository: TranslationRepository? = null,
    private val translationPreferences: TranslationPreferences? = null,
    private val definitionRepository: DefinitionRepository? = null,
    private val definitionPreferences: DefinitionPreferences? = null,
    private val bookNotFoundMessage: String,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ReaderViewModel::class.java)) {
            return ReaderViewModel(
                application = application,
                readerRepository = readerRepository,
                readingStatsRepository = readingStatsRepository,
                updateReadingProgressUseCase = UpdateReadingProgressUseCase(readerRepository),
                readerPreferences = readerPreferences,
                defaultBookId = defaultBookId,
                dictionaryRepository = dictionaryRepository,
                libraryRepository = libraryRepository,
                activeUser = activeUser,
                supabaseProgressSync = supabaseProgressSync,
                translationRepository = translationRepository,
                translationPreferences = translationPreferences,
                definitionRepository = definitionRepository,
                definitionPreferences = definitionPreferences,
                bookNotFoundMessage = bookNotFoundMessage,
                dictionaryMarkPreferences = DictionaryMarkPreferences(application),
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
