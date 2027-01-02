package com.nexo.presentation.screen

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.BuildConfig
import com.nexo.R
import com.nexo.data.session.FinishPromptPreferences
import com.nexo.debug.DebugLog
import com.nexo.debug.DebugPanel
import com.nexo.debug.DebugPrefs
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.shouldShowFinishPrompt
import com.nexo.domain.model.webArticleSourceUrl
import com.nexo.presentation.screen.reader.BookmarkSpots
import com.nexo.presentation.screen.reader.FinishRatingPrompt
import com.nexo.presentation.screen.reader.ReaderScreenContentHost
import com.nexo.presentation.screen.reader.ReaderScreenEffects
import com.nexo.presentation.screen.reader.ReaderScreenOverlaysHost
import com.nexo.presentation.screen.reader.ReadingSpot
import com.nexo.presentation.screen.reader.chapterLabel
import com.nexo.presentation.screen.reader.quote.QuoteCardEditor
import com.nexo.presentation.screen.reader.quote.isQuoteTooLong
import com.nexo.presentation.screen.reader.quote.normalizeQuote
import com.nexo.presentation.screen.reader.readerSnackbarMessage
import com.nexo.presentation.screen.reader.rememberReaderSelectionCallbacks
import com.nexo.presentation.tour.LocalReaderTourEnvironment
import com.nexo.presentation.tour.ReaderTourHost
import com.nexo.presentation.viewmodel.ReaderViewModel
import com.nexo.presentation.viewmodel.reader.ReaderEngine
import com.nexo.presentation.viewmodel.reader.ReaderSelectionState
import com.nexo.presentation.viewmodel.reader.cleanChapterTitle
import com.nexo.presentation.viewmodel.reader.readerEngine
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.molecules.ReadingProgressBar
import com.nexo.ui.components.molecules.reader.ReaderNoticeHost
import com.nexo.ui.components.molecules.reader.ReaderNoticeVisuals
import com.nexo.ui.components.reader.tts.ReadAloudBar
import com.nexo.ui.components.reader.tts.VoicePickerSheet
import com.nexo.ui.components.reader.tts.formatMegabytes
import com.nexo.ui.tour.LocalTourTargets
import com.nexo.ui.tour.TourTargetIds
import com.nexo.ui.tour.tourTarget
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    contentPadding: PaddingValues,
    selectedBookId: String,
    bookFilePath: String?,
    bookFormat: String = BookFormat.EPUB.id,
    bookIdentitySource: String = "snapshot",
    viewModel: ReaderViewModel,
    onNavigateBack: () -> Unit = {},
    onOpenBook: (Book) -> Unit = {},
    isOffline: Boolean = false,
) {
    // SDD reader-uiState-cleanup S6: every read below uses slices; the
    // DebugPanel takes the annotation slice directly, so no uiState collect.
    val searchUiState by viewModel.searchUiState.collectAsStateWithLifecycle()
    val chromeUiState by viewModel.chromeUiState.collectAsStateWithLifecycle()
    val settingsUiState by viewModel.settingsUiState.collectAsStateWithLifecycle()
    val sleepTimerUiState by viewModel.sleepTimerUiState.collectAsStateWithLifecycle()
    val sessionUiState by viewModel.sessionUiState.collectAsStateWithLifecycle()
    val nextComicVolume by viewModel.nextComicVolume.collectAsStateWithLifecycle()
    val annotationUiState by viewModel.annotationUiState.collectAsStateWithLifecycle()
    val readAloudUiState by viewModel.readAloudUiState.collectAsStateWithLifecycle()
    val voicePackStatuses by viewModel.voicePackManager.statuses.collectAsStateWithLifecycle()
    val totalTtsStorageBytes by viewModel.voicePackManager.totalStorageBytes.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val view = LocalView.current
    val haptics = LocalHapticFeedback.current
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val uiScope = rememberCoroutineScope()

    var showGoToPageDialog by remember { mutableStateOf(false) }
    var goToPageInput by remember { mutableStateOf("") }
    var goToPageError by remember { mutableStateOf<String?>(null) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var debugPanelVisible by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var originalSourceUrl by remember(selectedBookId) { mutableStateOf<String?>(null) }
    val openSourceErrorMessage = stringResource(R.string.reader_open_original_source_error)

    LaunchedEffect(sessionUiState.selectedBookId, selectedBookId) {
        originalSourceUrl = viewModel.loadQuoteBook()?.webArticleSourceUrl()
    }

    var controlsVisible by remember { mutableStateOf(true) }
    var lastInteractionAt by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var autoHideArmed by remember { mutableStateOf(true) }
    var loadRequested by remember(selectedBookId, bookFilePath, bookFormat) { mutableStateOf(false) }

    LaunchedEffect(chromeUiState.isFullscreen) {
        controlsVisible = true
        autoHideArmed = true
    }

    val isSelectionActive =
        annotationUiState.selectionState != ReaderSelectionState.None ||
            annotationUiState.showTagInput ||
            annotationUiState.showDefinitionInput ||
            annotationUiState.showTranslationPanel ||
            annotationUiState.showColorPickerPopover

    val isComicMode = (sessionUiState.bookFormat ?: BookFormat.fromId(bookFormat))?.readerEngine == ReaderEngine.CBZ

    // While the appearance panel is open the page above it is the live preview:
    // a tap on the page closes the panel instead of bringing the chrome back.
    val appearancePanelOpen = settingsUiState.showSplitSettings || sessionUiState.showCbzSettingsSheet

    val currentAppearancePanelOpen by rememberUpdatedState(appearancePanelOpen)
    val currentIsLoading by rememberUpdatedState(sessionUiState.isLoading)
    val currentIsSelectionActive by rememberUpdatedState(isSelectionActive)

    val onShowChrome: () -> Unit =
        remember(viewModel) {
            {
                if (currentAppearancePanelOpen) {
                    viewModel.settingsManager.onDismissSplitSettings()
                    viewModel.lifecycleHolder.onDismissCbzSettingsSheet()
                } else if (!currentIsLoading && !currentIsSelectionActive) {
                    controlsVisible = true
                    autoHideArmed = false
                    lastInteractionAt = SystemClock.elapsedRealtime()
                }
            }
        }

    val onToggleChrome: () -> Unit =
        remember(viewModel) {
            {
                if (currentAppearancePanelOpen) {
                    viewModel.settingsManager.onDismissSplitSettings()
                    viewModel.lifecycleHolder.onDismissCbzSettingsSheet()
                } else if (!currentIsLoading && !currentIsSelectionActive) {
                    controlsVisible = !controlsVisible
                    autoHideArmed = false
                    lastInteractionAt = SystemClock.elapsedRealtime()
                }
            }
        }

    val onRetryLoadBook: () -> Unit =
        remember(viewModel, selectedBookId, bookFilePath, bookFormat) {
            { viewModel.loadBookWithFallback(selectedBookId, bookFilePath, bookFormat) }
        }

    // The page being read, reduced to what a bookmark is compared against.
    val readingSpot =
        when ((sessionUiState.bookFormat ?: BookFormat.fromId(bookFormat))?.readerEngine) {
            ReaderEngine.PDF_JS -> ReadingSpot(pdfPage = sessionUiState.currentPdfPage)
            ReaderEngine.CBZ -> ReadingSpot(cbzPage = sessionUiState.currentCbzPage)
            ReaderEngine.READIUM, null ->
                sessionUiState.readiumLocator?.let { locator ->
                    ReadingSpot(
                        href = locator.href.toString(),
                        position = locator.locations.position,
                        totalProgression = locator.locations.totalProgression,
                    )
                }
        }
    val pageBookmark =
        remember(annotationUiState.bookmarks, readingSpot) {
            BookmarkSpots.bookmarkAt(annotationUiState.bookmarks, readingSpot)
        }

    LaunchedEffect(appearancePanelOpen) {
        if (appearancePanelOpen) controlsVisible = false
    }

    val chapterFormat = stringResource(R.string.reader_chapter_short_label)

    val baseSelectionCallbacks = rememberReaderSelectionCallbacks(viewModel, context, annotationUiState)
    var highlightSaved by remember(selectedBookId) { mutableStateOf(false) }
    var quoteText by remember { mutableStateOf<String?>(null) }
    val selectionCallbacks =
        remember(baseSelectionCallbacks, haptics, uiSoundPlayer) {
            baseSelectionCallbacks.copy(
                onColorSelected = {
                    highlightSaved = true
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    uiSoundPlayer.play(UiSound.BOOKMARK)
                    baseSelectionCallbacks.onColorSelected(it)
                },
                onShareQuote = {
                    val raw =
                        when (val sel = viewModel.annotationUiState.value.selectionState) {
                            is ReaderSelectionState.Existing -> sel.highlight.textContent
                            is ReaderSelectionState.New -> sel.text
                            ReaderSelectionState.None -> null
                        }
                    if (!raw.isNullOrBlank()) {
                        if (isQuoteTooLong(raw)) {
                            Toast.makeText(context, R.string.quote_card_too_long, Toast.LENGTH_LONG).show()
                        } else {
                            quoteText = normalizeQuote(raw)
                            viewModel.interactionHolder.onDismissContextMenu()
                        }
                    }
                },
            )
        }
    quoteText?.let { text ->
        QuoteCardEditor(text = text, loadBook = { viewModel.loadQuoteBook() }, onDismiss = { quoteText = null })
    }
    var tourActive by remember { mutableStateOf(false) }
    LaunchedEffect(tourActive) {
        if (tourActive) controlsVisible = true
    }

    val inspectHighlightsHtmlTrigger = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val logWebViewTreeTrigger = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val snackbarHostState = remember { SnackbarHostState() }
    val finishPromptPreferences = remember { FinishPromptPreferences(context) }
    var finishPromptBookId by remember { mutableStateOf<String?>(null) }
    var finishPromptRating by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(sessionUiState.progressPercent, sessionUiState.selectedBookId) {
        val bookId = sessionUiState.selectedBookId ?: return@LaunchedEffect
        if (shouldShowFinishPrompt(sessionUiState.progressPercent, finishPromptPreferences.wasPrompted(bookId))) {
            finishPromptPreferences.markPrompted(bookId)
            finishPromptRating = null
            finishPromptBookId = bookId
        }
    }

    LaunchedEffect(Unit) {
        viewModel.uiEvent.collect { event ->
            when (event) {
                is com.nexo.domain.event.UiEvent.ShowToast -> {
                    android.widget.Toast
                        .makeText(context, event.message, android.widget.Toast.LENGTH_SHORT)
                        .show()
                }
                is com.nexo.domain.event.UiEvent.ShowSnackbar -> {
                    // Immersive fullscreen: a system Toast is drawn behind the
                    // WebView surface. Route through the in-app host instead.
                    // A newer notice replaces the one on screen rather than
                    // queueing behind it: it confirms the action just taken.
                    readerSnackbarMessage(event)?.let { message ->
                        snackbarHostState.currentSnackbarData?.dismiss()
                        launch { snackbarHostState.showSnackbar(ReaderNoticeVisuals(message, event.tone)) }
                    }
                }
                is com.nexo.domain.event.UiEvent.ShareText -> {
                    val shareIntent =
                        android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, event.text)
                        }
                    context.startActivity(android.content.Intent.createChooser(shareIntent, null))
                }
                else -> {}
            }
        }
    }

    ReaderScreenEffects(
        isFullscreen = chromeUiState.isFullscreen,
        selectedBookId = selectedBookId,
        bookFilePath = bookFilePath,
        bookFormat = bookFormat,
        bookIdentitySource = bookIdentitySource,
        lastInteractionAt = lastInteractionAt,
        autoHideArmed = autoHideArmed && !tourActive,
        onLoadRequested = { loadRequested = true },
        currentChapterIndex = sessionUiState.currentChapterIndex,
        currentPdfPage = sessionUiState.currentPdfPage,
        currentCbzPage = sessionUiState.currentCbzPage,
        viewModel = viewModel,
        view = view,
        controlsVisible = controlsVisible,
        onControlsVisibleChange = { controlsVisible = it },
        onLastInteractionChange = { lastInteractionAt = it },
        onShowChrome = onShowChrome,
    )

    Box(modifier = Modifier.fillMaxSize()) {
        ReaderChrome(
            contentPadding = contentPadding,
            controlsVisible = controlsVisible,
            header = {
                ReaderHeader(
                    chapters = sessionUiState.chapters,
                    onNavigateBack = onNavigateBack,
                    onToggleSearch = { viewModel.searchStateHolder.onToggleSearch() },
                    onToggleHighlights = { viewModel.interactionHolder.onToggleHighlightsPanel() },
                    onOpenBookmarks = { showBookmarksSheet = true },
                    isPageBookmarked = pageBookmark != null,
                    onToggleSplitSettings = {
                        if (isComicMode) {
                            viewModel.lifecycleHolder.onToggleCbzSettingsSheet()
                        } else {
                            viewModel.settingsManager.onToggleSplitSettings()
                        }
                    },
                    onToggleToc = { viewModel.lifecycleHolder.onToggleTocSheet() },
                    onToggleReadAloud = {
                        viewModel.readAloudManager.toggleReadAloud(
                            bookId = sessionUiState.selectedBookId,
                            publication = sessionUiState.readiumPublication,
                            currentLocator = sessionUiState.readiumLocator,
                            bookFilePath = sessionUiState.bookFilePath,
                            currentPdfPage = sessionUiState.currentPdfPage,
                        )
                    },
                    isReadAloudActive = readAloudUiState.isBarVisible,
                    onToggleDebugPanel = { debugPanelVisible = !debugPanelVisible },
                    isOffline = isOffline,
                    originalSourceUrl = originalSourceUrl,
                    onOpenOriginalSource = {
                        if (!openOriginalSourceInBrowser(context, originalSourceUrl)) {
                            Toast.makeText(context, openSourceErrorMessage, Toast.LENGTH_SHORT).show()
                        }
                    },
                    isComicMode = isComicMode,
                )
            },
            footer = {
                ReadingProgressBar(
                    progressPercent = sessionUiState.progressPercent,
                    chapterTitle = chapterLabel(sessionUiState.chapterTitle, chapterFormat),
                    chapterPagesLeft = sessionUiState.chapterPagesLeft,
                    fallbackLabel = sessionUiState.progressLabel,
                    chapterStarts = sessionUiState.chapterStartFractions,
                    chapterTitles =
                        remember(sessionUiState.chapters, chapterFormat) {
                            sessionUiState.chapters.map { chapterLabel(cleanChapterTitle(it.title).orEmpty(), chapterFormat) }
                        },
                    canGoBack = sessionUiState.scrubReturnLocator != null,
                    onScrubCommit = { viewModel.lifecycleHolder.onScrubCommitted(it) },
                    onGoBack = { viewModel.lifecycleHolder.onScrubReturn() },
                    onGoBackExpired = { viewModel.lifecycleHolder.onScrubReturnExpired() },
                    onRotateScreen = {
                        val activity = context as Activity
                        val portrait = activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
                        activity.requestedOrientation =
                            if (portrait) {
                                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            } else {
                                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            }
                    },
                )
            },
            content = {
                ReaderScreenContentHost(
                    annotationUiState = annotationUiState,
                    settingsUiState = settingsUiState,
                    sessionUiState = sessionUiState,
                    loadRequested = loadRequested,
                    viewModel = viewModel,
                    selectionCallbacks = selectionCallbacks,
                    onShowChrome = onShowChrome,
                    onToggleChrome = onToggleChrome,
                    inspectHighlightsHtmlTrigger = inspectHighlightsHtmlTrigger,
                    logWebViewTreeTrigger = logWebViewTreeTrigger,
                    onRetry = onRetryLoadBook,
                    nextComicVolume = nextComicVolume,
                    onOpenNextVolume = { nextBook -> onOpenBook(nextBook) },
                )
            },
            overlays = {
                ReaderScreenOverlaysHost(
                    annotationUiState = annotationUiState,
                    searchUiState = searchUiState,
                    settingsUiState = settingsUiState,
                    sleepTimerUiState = sleepTimerUiState,
                    sessionUiState = sessionUiState,
                    viewModel = viewModel,
                    showSleepTimerSheet = showSleepTimerSheet,
                    onDismissSleepTimerSheet = { showSleepTimerSheet = false },
                    showGoToPageDialog = showGoToPageDialog,
                    goToPageInput = goToPageInput,
                    goToPageError = goToPageError,
                    onGoToPageInputChange = {
                        goToPageInput = it
                        goToPageError = null
                    },
                    onGoToPageConfirm = {
                        val pageNumber = goToPageInput.toIntOrNull()
                        if (pageNumber == null || pageNumber !in 1..sessionUiState.totalPdfPages) {
                            goToPageError = "Enter a value between 1 and ${sessionUiState.totalPdfPages}"
                        } else {
                            viewModel.lifecycleHolder.goToPdfPage(pageNumber - 1)
                            showGoToPageDialog = false
                            goToPageInput = ""
                            goToPageError = null
                        }
                    },
                    onDismissGoToPage = {
                        showGoToPageDialog = false
                        goToPageInput = ""
                        goToPageError = null
                    },
                    pageBookmark = pageBookmark,
                    showBookmarksSheet = showBookmarksSheet,
                    onDismissBookmarksSheet = { showBookmarksSheet = false },
                    onAddBookmark = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        uiSoundPlayer.play(UiSound.BOOKMARK)
                        viewModel.createBookmarkFromCurrentPosition()
                        // Clear the header so the ribbon is seen dropping onto the page.
                        controlsVisible = false
                    },
                )
            },
        )

        ReaderTourAnchors()
        val tourEnvironment = LocalReaderTourEnvironment.current
        val tourTargets = LocalTourTargets.current
        if (tourEnvironment != null && tourTargets != null) {
            ReaderTourHost(
                enabled =
                    tourEnvironment.enabled &&
                        !isSelectionActive &&
                        !appearancePanelOpen &&
                        !showBookmarksSheet &&
                        !showGoToPageDialog &&
                        !showSleepTimerSheet &&
                        finishPromptBookId == null &&
                        !annotationUiState.showHighlightsSheet,
                contentReady =
                    loadRequested &&
                        !sessionUiState.isLoading &&
                        sessionUiState.error == null &&
                        (sessionUiState.readiumPublication != null || !sessionUiState.bookFilePath.isNullOrBlank()),
                highlightSaved = highlightSaved,
                environment = tourEnvironment,
                targets = tourTargets,
                onActiveChange = { tourActive = it },
            )
        }

        if (BuildConfig.DEBUG && DebugPrefs.isEnabled(context)) {
            Surface(
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(bottom = 16.dp, end = 12.dp)
                        .clickable { debugPanelVisible = !debugPanelVisible },
                color = Color(0xFFEF4444),
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.debug_chip_label),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        if (BuildConfig.DEBUG && DebugPrefs.isEnabled(context)) {
            DebugPanel(
                visible = debugPanelVisible,
                annotation = annotationUiState,
                onClose = { debugPanelVisible = false },
                onForceColorPicker = { viewModel.interactionHolder.onDebugForceColorPicker() },
                onForceContextMenu = { viewModel.interactionHolder.onDebugForceMenu() },
                onSimulateHighlightTap = {
                    val first = annotationUiState.highlights.firstOrNull { it.locatorJson != null }
                    if (first == null) {
                        DebugLog.warn("Debug", "Simulate-tap: no highlights to simulate")
                    } else {
                        val fakeRect =
                            android.graphics.RectF(
                                annotationUiState.selectionRect?.left?.toFloat() ?: 200f,
                                annotationUiState.selectionRect?.top?.toFloat() ?: 200f,
                                (annotationUiState.selectionRect?.right ?: 600).toFloat(),
                                (annotationUiState.selectionRect?.bottom ?: 250).toFloat(),
                            )
                        DebugLog.info("Debug", "Simulate-tap: forcing onHighlightTapped for id=${first.id}")
                        viewModel.interactionHolder.onHighlightTapped(first, fakeRect)
                    }
                },
                onClearLog = { DebugLog.clear() },
                onCopyLog = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("debug_log", DebugLog.toText()))
                    DebugLog.success("Debug", "Log copied to clipboard")
                },
                onInspectHighlightsHtml = { inspectHighlightsHtmlTrigger.tryEmit(Unit) },
                onLogWebViewTree = { logWebViewTreeTrigger.tryEmit(Unit) },
            )
        }

        if (finishPromptBookId != null) {
            FinishRatingPrompt(
                rating = finishPromptRating,
                onRatingChanged = {
                    finishPromptRating = it
                    viewModel.rateCurrentBook(it)
                },
                onDismiss = { finishPromptBookId = null },
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 72.dp),
            )
        }

        if (readAloudUiState.isBarVisible) {
            ReadAloudBar(
                state = readAloudUiState,
                sleepTimerState = sleepTimerUiState,
                sleepTimerRemainingFormatted =
                    viewModel.sleepTimerManager.formatRemaining(sleepTimerUiState.remainingSecs),
                onPreviousSentence = { viewModel.readAloudManager.previousSentence() },
                onTogglePlayPause = {
                    viewModel.readAloudManager.togglePlayPause(
                        publication = sessionUiState.readiumPublication,
                        currentLocator = sessionUiState.readiumLocator,
                        bookFilePath = sessionUiState.bookFilePath,
                        currentPdfPage = sessionUiState.currentPdfPage,
                    )
                },
                onNextSentence = { viewModel.readAloudManager.nextSentence() },
                onSelectSpeed = { viewModel.readAloudManager.setSpeed(it) },
                onOpenVoicePicker = { viewModel.readAloudManager.openVoicePicker() },
                onOpenSleepTimer = { showSleepTimerSheet = true },
                onClose = { viewModel.readAloudManager.close() },
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding(),
            )
        }

        if (readAloudUiState.showVoicePicker) {
            VoicePickerSheet(
                statuses = voicePackStatuses,
                selectedPackId = readAloudUiState.selectedPackId,
                selectedSpeakerId = readAloudUiState.selectedSpeakerId,
                totalStorageBytes = totalTtsStorageBytes,
                onSelectVoice = { packId, speakerId ->
                    viewModel.readAloudManager.selectVoice(packId, speakerId)
                },
                onPreviewVoice = { packId, speakerId, samplePhrase ->
                    viewModel.readAloudManager.previewVoice(packId, speakerId, samplePhrase)
                },
                onDownloadPack = { packId ->
                    viewModel.voicePackManager.downloadPack(packId)
                },
                onCancelDownload = { packId ->
                    viewModel.voicePackManager.cancelDownload(packId)
                },
                onDeletePack = { packId ->
                    uiScope.launch {
                        val freed = viewModel.voicePackManager.deletePack(packId)
                        if (readAloudUiState.selectedPackId == packId) {
                            viewModel.readAloudManager.selectVoice(
                                com.nexo.presentation.viewmodel.reader.tts.VoicePackCatalog.DEVICE_ID,
                            )
                        }
                        if (freed > 0L) {
                            val msg =
                                resources.getString(
                                    com.nexo.feature.reader.R.string.read_aloud_delete_freed,
                                    formatMegabytes(freed),
                                )
                            snackbarHostState.currentSnackbarData?.dismiss()
                            snackbarHostState.showSnackbar(
                                ReaderNoticeVisuals(
                                    msg,
                                    com.nexo.domain.event.UiEvent
                                        .ShowSnackbar(msg)
                                        .tone,
                                ),
                            )
                        }
                    }
                },
                onDismiss = { viewModel.readAloudManager.dismissVoicePicker() },
            )
        }

        // Clear of the footer's progress line, so a notice never covers it.
        ReaderNoticeHost(
            hostState = snackbarHostState,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(
                        bottom =
                            when {
                                readAloudUiState.isBarVisible && readAloudUiState.errorMessage != null -> 160.dp
                                readAloudUiState.isBarVisible -> 124.dp
                                else -> 48.dp
                            },
                    ),
        )
    }
}

/** Invisible, touch-transparent boxes over the page that the reader tour points its bubbles at. */
@Composable
private fun BoxScope.ReaderTourAnchors() {
    Box(
        modifier =
            Modifier
                .align(Alignment.Center)
                .size(TOUR_CENTER_SIZE)
                .tourTarget(TourTargetIds.READER_PAGE_CENTER),
    )
    Box(
        modifier =
            Modifier
                .align(Alignment.Center)
                .offset(y = TOUR_TEXT_OFFSET)
                .fillMaxWidth(TOUR_TEXT_WIDTH_FRACTION)
                .height(TOUR_TEXT_HEIGHT)
                .tourTarget(TourTargetIds.READER_PAGE_TEXT),
    )
}

private val TOUR_CENTER_SIZE = 120.dp
private val TOUR_TEXT_OFFSET = (-120).dp
private val TOUR_TEXT_HEIGHT = 120.dp
private const val TOUR_TEXT_WIDTH_FRACTION = 0.86f
