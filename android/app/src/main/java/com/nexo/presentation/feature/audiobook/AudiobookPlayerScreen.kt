package com.nexo.presentation.feature.audiobook

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nexo.R
import com.nexo.data.audiobook.TranscriptionModels
import com.nexo.data.session.DefinitionPreferences
import com.nexo.data.session.TranslationPreferences
import com.nexo.domain.model.AudiobookHighlightRange
import com.nexo.domain.model.HighlightColor
import com.nexo.domain.repository.DefinitionRepository
import com.nexo.domain.repository.DictionaryRepository
import com.nexo.domain.repository.TranslationRepository
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.layout.withoutBottom
import com.nexo.ui.theme.nexoColors
import kotlinx.coroutines.launch

internal val COVER_WIDTH = 200.dp
internal val COVER_HEIGHT = 280.dp
internal val COMPACT_COVER_WIDTH = 92.dp
internal val COMPACT_COVER_HEIGHT = 124.dp
internal val SLEEP_TIMER_MINUTES = listOf(15, 30, 45, 60)
internal const val COMPANION_DRAG_THRESHOLD_PX = 60f
internal const val WAVEFORM_PULSE_MIN = 0.82f
internal const val WAVEFORM_PULSE_DURATION_MS = 900

internal enum class CompanionLayout { COLLAPSED, SPLIT, FULLSCREEN }

internal enum class FollowAlongTab { AUDIO, TEXT }

@Composable
fun AudiobookPlayerScreen(
    contentPadding: PaddingValues,
    bookId: String,
    controller: AudiobookPlayerController,
    onNavigateBack: () -> Unit,
    onSwitchToReading: (String) -> Unit = {},
    onOpenBookDetail: (String) -> Unit = {},
    dictionaryRepository: DictionaryRepository? = null,
    definitionRepository: DefinitionRepository? = null,
    translationRepository: TranslationRepository? = null,
    definitionPreferences: DefinitionPreferences? = null,
    translationPreferences: TranslationPreferences? = null,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val voiceLevels by controller.voiceLevels.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val bookmarkSavedMessage = stringResource(R.string.audiobook_player_bookmark_saved)
    LaunchedEffect(controller) {
        controller.events.collect { event ->
            when (event) {
                is AudiobookPlayerEvent.BookmarkSaved -> snackbarHostState.showSnackbar(bookmarkSavedMessage)
            }
        }
    }
    var requested by rememberSaveable(bookId) { mutableStateOf(false) }
    LaunchedEffect(bookId) {
        if (controller.state.value.bookId != bookId) {
            controller.playBook(bookId)
        }
        requested = true
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(nexoColors.background)
                .padding(contentPadding.withoutBottom()),
    ) {
        when {
            state.bookId != bookId && (!requested || state.isLoading) -> {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = nexoColors.accentOrange,
                )
            }

            state.bookId != bookId -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = stringResource(R.string.audiobook_player_no_book),
                        style = MaterialTheme.typography.bodyMedium,
                        color = nexoColors.textSecondary,
                    )
                }
            }

            else -> {
                AudiobookPlayerContent(
                    state = state,
                    voiceLevels = voiceLevels,
                    controller = controller,
                    onNavigateBack = onNavigateBack,
                    onSwitchToReading = onSwitchToReading,
                    onOpenBookDetail = onOpenBookDetail,
                    snackbarHostState = snackbarHostState,
                    dictionaryRepository = dictionaryRepository,
                    definitionRepository = definitionRepository,
                    translationRepository = translationRepository,
                    definitionPreferences = definitionPreferences,
                    translationPreferences = translationPreferences,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudiobookPlayerContent(
    state: AudiobookPlaybackUiState,
    voiceLevels: FloatArray,
    controller: AudiobookPlayerController,
    onNavigateBack: () -> Unit,
    onSwitchToReading: (String) -> Unit,
    onOpenBookDetail: (String) -> Unit,
    snackbarHostState: SnackbarHostState,
    dictionaryRepository: DictionaryRepository?,
    definitionRepository: DefinitionRepository?,
    translationRepository: TranslationRepository?,
    definitionPreferences: DefinitionPreferences?,
    translationPreferences: TranslationPreferences?,
) {
    val darkTheme = nexoColors.background.luminance() < 0.5f
    var companionLayout by rememberSaveable { mutableStateOf(CompanionLayout.COLLAPSED) }
    var companionTab by rememberSaveable { mutableStateOf(FollowAlongTab.AUDIO) }
    var showSleepSheet by remember { mutableStateOf(false) }
    var showChaptersSheet by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var pendingNote by remember { mutableStateOf<Pair<AudiobookHighlightRange, String>?>(null) }
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val scope = rememberCoroutineScope()
    val activeBookId = state.bookId.orEmpty()
    val transcriptStore =
        remember(controller, activeBookId) {
            ReadAlongTranscriptStore(
                context = context,
                scope = scope,
                bookId = activeBookId,
                transcriptSync = controller.transcriptSync,
            )
        }
    val whispersyncStore =
        remember(controller, activeBookId, state.title) {
            AudiobookWhispersyncStore(
                scope = scope,
                bookId = activeBookId,
                audiobookTitle = state.title,
                libraryRepository = controller.libraryRepository,
                activeUserProvider = controller.activeUserProvider,
                linkDao = controller.linkDao,
            )
        }
    LaunchedEffect(activeBookId) {
        whispersyncStore.start()
    }
    val currentTrack = state.currentTrack
    LaunchedEffect(currentTrack?.id, currentTrack?.localPath, currentTrack?.durationMs) {
        transcriptStore.ensureSidecar(currentTrack)
    }
    val transcriptPicker =
        rememberLauncherForActivityResult(contract = ActivityResultContracts.GetContent()) { uri ->
            transcriptStore.applyPickedTranscript(uri, controller.state.value.currentTrack)
        }
    val currentTranscript = transcriptStore.transcriptFor(currentTrack)
    val transcriptPositionMs = state.positionMs
    val lifecycleOwner = LocalLifecycleOwner.current
    var canGenerateTranscript by remember(controller) {
        mutableStateOf(
            isLocalTranscriptionAvailable(
                defaultTranscriptionEngines(controller.parakeetEngine, controller.tinyAsrEngine),
            ) &&
                controller.transcriptionManager != null,
        )
    }
    DisposableEffect(lifecycleOwner, controller) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    canGenerateTranscript =
                        isLocalTranscriptionAvailable(
                            defaultTranscriptionEngines(controller.parakeetEngine, controller.tinyAsrEngine),
                        ) &&
                        controller.transcriptionManager != null
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    val loadTranscript: () -> Unit = { transcriptPicker.launch("*/*") }
    val generateTranscript: (String) -> Unit = { requestedModelId ->
        val track = controller.state.value.currentTrack
        val manager = controller.transcriptionManager
        if (track == null || manager == null || !canGenerateTranscript) {
            transcriptStore.statusMessage = null
        } else {
            val preferredModel =
                TranscriptionModels.find(requestedModelId)
                    ?: TranscriptionModels.resolveOrDefault(TranscriptionPreferences(context).activeModelId())
            val preferredEngine =
                transcriptionEngineForModel(
                    preferredModel.engine,
                    controller.parakeetEngine,
                    controller.tinyAsrEngine,
                )
            val resolvedModel =
                if (preferredEngine.isAvailable()) {
                    preferredModel
                } else {
                    TranscriptionModels.all.firstOrNull {
                        transcriptionEngineForModel(
                            it.engine,
                            controller.parakeetEngine,
                            controller.tinyAsrEngine,
                        ).isAvailable()
                    } ?: preferredModel
                }
            val engine =
                transcriptionEngineForModel(
                    resolvedModel.engine,
                    controller.parakeetEngine,
                    controller.tinyAsrEngine,
                )
            if (engine.isAvailable()) {
                scope.launch {
                    transcriptStore.generateTranscript(
                        track = track,
                        engine = engine,
                        modelDir = manager.modelDir(resolvedModel.id),
                        language = null,
                    )
                }
            }
        }
    }
    val seekToCue: (com.nexo.data.audiobook.AudiobookCue) -> Unit = { cue ->
        controller.seekTo(controller.state.value.currentTrackIndex, cue.startMs)
    }
    val appContext = context.applicationContext
    val lookupController =
        remember(controller, activeBookId, definitionRepository, translationRepository, dictionaryRepository) {
            AudiobookLookupController(
                appContext = appContext,
                scope = scope,
                definitionRepository = definitionRepository,
                translationRepository = translationRepository,
                dictionaryRepository = dictionaryRepository,
                definitionPreferences = definitionPreferences,
                translationPreferences = translationPreferences,
                activeUserProvider = controller.activeUserProvider,
                onMessage = { message -> scope.launch { snackbarHostState.showSnackbar(message) } },
            )
        }
    val addHighlight: (AudiobookHighlightRange, String, String) -> Unit = { range, text, color ->
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        uiSoundPlayer.play(UiSound.BOOKMARK)
        controller.addHighlight(range, text, color)
    }
    val openNoteEditor: (AudiobookHighlightRange, String) -> Unit = { range, text ->
        controller.pauseForOverlay()
        pendingNote = range to text
    }
    val openLookup: (String) -> Unit = { text ->
        if (text.isNotBlank()) {
            val current = controller.state.value
            controller.pauseForOverlay()
            lookupController.open(
                text = text,
                bookId = current.bookId.orEmpty(),
                bookTitle = current.title,
                bookAuthor = current.author,
                bookLanguage = current.language,
            )
        }
    }
    val playPhrase: (com.nexo.data.audiobook.AudiobookCue) -> Unit = { cue ->
        controller.playFrom(controller.state.value.currentTrackIndex, cue.startMs)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientCoverBackdrop(
            coverPath = state.coverPath,
            darkTheme = darkTheme,
            modifier = Modifier.matchParentSize(),
        )
        when (companionLayout) {
            CompanionLayout.COLLAPSED -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    PlayerTopBar(
                        title = stringResource(R.string.audiobook_player_now_playing),
                        onBack = onNavigateBack,
                        onOpenSleepTimer = { showSleepSheet = true },
                        onOpenSpeed = { showSpeedSheet = true },
                        onOpenOfflineChapters = { showChaptersSheet = true },
                        onOpenTranscription = {
                            companionTab = FollowAlongTab.TEXT
                            companionLayout = CompanionLayout.SPLIT
                        },
                        onOpenBookDetail = {
                            if (activeBookId.isNotBlank()) onOpenBookDetail(activeBookId)
                        },
                    )
                    FullPlayerBody(
                        state = state,
                        voiceLevels = voiceLevels,
                        controller = controller,
                        onOpenChapters = { showChaptersSheet = true },
                        onOpenTimer = { showSleepSheet = true },
                        onOpenSpeed = { showSpeedSheet = true },
                        onDownloadOffline = controller.offlineDownload::download,
                        onCancelOfflineDownload = controller.offlineDownload::cancel,
                        onRemoveOfflineAudio = controller::removeOfflineAudio,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    FollowAlongPeekCard(
                        title = stringResource(R.string.audiobook_player_follow_along),
                        selectedTab = companionTab,
                        onSelectTab = { companionTab = it },
                        onExpand = { companionLayout = CompanionLayout.SPLIT },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            CompanionLayout.SPLIT -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    PlayerTopBar(
                        title = stringResource(R.string.audiobook_player_now_playing),
                        onBack = onNavigateBack,
                        onOpenSleepTimer = { showSleepSheet = true },
                        onOpenSpeed = { showSpeedSheet = true },
                        onOpenOfflineChapters = { showChaptersSheet = true },
                        onOpenTranscription = {
                            companionTab = FollowAlongTab.TEXT
                            companionLayout = CompanionLayout.SPLIT
                        },
                        onOpenBookDetail = {
                            if (activeBookId.isNotBlank()) onOpenBookDetail(activeBookId)
                        },
                    )
                    CompactPlayerBody(
                        state = state,
                        voiceLevels = voiceLevels,
                        controller = controller,
                        modifier = Modifier.weight(0.44f).fillMaxWidth(),
                    )
                    CompanionPanel(
                        state = state,
                        controller = controller,
                        selectedTab = companionTab,
                        layout = companionLayout,
                        onSelectTab = { companionTab = it },
                        onLayoutChange = { companionLayout = it },
                        transcript = currentTranscript,
                        transcriptPositionMs = transcriptPositionMs,
                        transcriptStatus = transcriptStore.statusMessage,
                        transcriptSyncing = transcriptStore.syncing,
                        canGenerateTranscript = canGenerateTranscript,
                        onLoadTranscript = loadTranscript,
                        onGenerateTranscript = generateTranscript,
                        onSeekToCue = seekToCue,
                        highlights = state.highlights,
                        onHighlightSelection = addHighlight,
                        onAddNoteSelection = openNoteEditor,
                        onLookupSelection = openLookup,
                        onPlayPhrase = playPhrase,
                        whispersyncBook = whispersyncStore.linkedBook,
                        whispersyncChapters = whispersyncStore.chapters,
                        whispersyncLoading = whispersyncStore.loadingText,
                        whispersyncStatus = whispersyncStore.statusMessage,
                        whispersyncEpubs = whispersyncStore.libraryEpubs,
                        playbackProgress = state.overallProgress,
                        onSelectEpub = whispersyncStore::link,
                        onUnlinkEpub = whispersyncStore::unlink,
                        onSwitchToReading = onSwitchToReading,
                        modifier = Modifier.weight(0.56f).fillMaxWidth(),
                    )
                }
            }

            CompanionLayout.FULLSCREEN -> {
                CompanionPanel(
                    state = state,
                    controller = controller,
                    selectedTab = companionTab,
                    layout = companionLayout,
                    onSelectTab = { companionTab = it },
                    onLayoutChange = { companionLayout = it },
                    transcript = currentTranscript,
                    transcriptPositionMs = transcriptPositionMs,
                    transcriptStatus = transcriptStore.statusMessage,
                    transcriptSyncing = transcriptStore.syncing,
                    canGenerateTranscript = canGenerateTranscript,
                    onLoadTranscript = loadTranscript,
                    onGenerateTranscript = generateTranscript,
                    onSeekToCue = seekToCue,
                    highlights = state.highlights,
                    onHighlightSelection = addHighlight,
                    onAddNoteSelection = openNoteEditor,
                    onLookupSelection = openLookup,
                    onPlayPhrase = playPhrase,
                    whispersyncBook = whispersyncStore.linkedBook,
                    whispersyncChapters = whispersyncStore.chapters,
                    whispersyncLoading = whispersyncStore.loadingText,
                    whispersyncStatus = whispersyncStore.statusMessage,
                    whispersyncEpubs = whispersyncStore.libraryEpubs,
                    playbackProgress = state.overallProgress,
                    onSelectEpub = whispersyncStore::link,
                    onUnlinkEpub = whispersyncStore::unlink,
                    onSwitchToReading = onSwitchToReading,
                    modifier = Modifier.fillMaxSize(),
                )
                FloatingAudioBar(
                    state = state,
                    controller = controller,
                    onCollapse = { companionLayout = CompanionLayout.SPLIT },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 14.dp),
                )
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = if (companionLayout == CompanionLayout.COLLAPSED) 110.dp else 96.dp),
        )
    }

    if (showSleepSheet) {
        SleepTimerSheet(
            state = state,
            onSelectMinutes = { minutes ->
                controller.setSleepTimer(minutes)
                showSleepSheet = false
            },
            onSelectEndOfChapter = {
                controller.setSleepTimerEndOfChapter()
                showSleepSheet = false
            },
            onTurnOff = {
                controller.clearSleepTimer()
                showSleepSheet = false
            },
            onDismiss = { showSleepSheet = false },
        )
    }

    if (showChaptersSheet) {
        ChapterListSheet(
            state = state,
            onSelectTrack = { index ->
                controller.seekTo(index, 0L)
                showChaptersSheet = false
            },
            onDownloadChapter = controller::downloadChapter,
            onDeleteChapterDownload = controller::deleteChapterDownload,
            onDismiss = { showChaptersSheet = false },
        )
    }

    if (showSpeedSheet) {
        SpeedPickerSheet(
            currentSpeed = state.playbackSpeed,
            skipSilence = state.skipSilence,
            volumeBoost = state.volumeBoost,
            skipBackSeconds = state.skipBackSeconds,
            skipForwardSeconds = state.skipForwardSeconds,
            onSelectSpeed = { speed ->
                controller.setPlaybackSpeed(speed)
                showSpeedSheet = false
            },
            onToggleSkipSilence = controller::setSkipSilence,
            onSelectVolumeBoost = controller::setVolumeBoost,
            onSelectSkipBackSeconds = controller::setSkipBackSeconds,
            onSelectSkipForwardSeconds = controller::setSkipForwardSeconds,
            onDismiss = { showSpeedSheet = false },
        )
    }

    if (lookupController.isOpen) {
        AudiobookLookupSheet(
            controller = lookupController,
            onDismiss = {
                lookupController.close()
                controller.resumeAfterOverlay()
            },
        )
    }

    pendingNote?.let { (range, quote) ->
        AudiobookNoteDialog(
            quote = quote,
            onSave = { note ->
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                uiSoundPlayer.play(UiSound.BOOKMARK)
                controller.addHighlight(range, quote, HighlightColor.YELLOW.hex, note)
                pendingNote = null
                controller.resumeAfterOverlay()
            },
            onDismiss = {
                pendingNote = null
                controller.resumeAfterOverlay()
            },
        )
    }
}

@Composable
private fun AmbientCoverBackdrop(
    coverPath: String?,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Box(modifier = modifier) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !coverPath.isNullOrBlank()) {
            val context = LocalContext.current
            val imageRequest =
                remember(context, coverPath) {
                    ImageRequest
                        .Builder(context)
                        .data(coverPath)
                        .crossfade(true)
                        .build()
                }
            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = if (darkTheme) 0.6f else 0.45f,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .scale(1.25f)
                        .blur(48.dp),
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    colors.background.copy(alpha = if (darkTheme) 0.58f else 0.72f),
                                    colors.background.copy(alpha = if (darkTheme) 0.82f else 0.88f),
                                    colors.background.copy(alpha = 0.96f),
                                ),
                            ),
                        ),
            )
        } else {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    colors.accentOrange.copy(alpha = if (darkTheme) 0.28f else 0.22f),
                                    colors.background,
                                    colors.background,
                                ),
                            ),
                        ),
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.radialGradient(
                                listOf(
                                    colors.accentOrange.copy(alpha = if (darkTheme) 0.22f else 0.16f),
                                    Color.Transparent,
                                ),
                            ),
                        ),
            )
        }
    }
}

@Composable
private fun PlayerTopBar(
    title: String,
    onBack: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onOpenSpeed: () -> Unit,
    onOpenOfflineChapters: () -> Unit,
    onOpenTranscription: () -> Unit,
    onOpenBookDetail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    var menuExpanded by remember { mutableStateOf(false) }
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = stringResource(R.string.audiobook_player_close),
                tint = colors.textPrimary,
                modifier = Modifier.size(30.dp),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.Center),
        )
        Box(modifier = Modifier.align(Alignment.CenterEnd)) {
            IconButton(onClick = { menuExpanded = true }) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.audiobook_player_more_options),
                    tint = colors.textPrimary,
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                modifier = Modifier.background(colors.surface),
            ) {
                PlayerActionMenuItem(
                    label = stringResource(R.string.audiobook_player_menu_sleep_timer),
                    icon = Icons.Rounded.Bedtime,
                    onClick = {
                        menuExpanded = false
                        onOpenSleepTimer()
                    },
                )
                PlayerActionMenuItem(
                    label = stringResource(R.string.audiobook_player_menu_speed),
                    icon = Icons.Rounded.Speed,
                    onClick = {
                        menuExpanded = false
                        onOpenSpeed()
                    },
                )
                PlayerActionMenuItem(
                    label = stringResource(R.string.audiobook_player_menu_manage_offline),
                    icon = Icons.Rounded.CloudDownload,
                    onClick = {
                        menuExpanded = false
                        onOpenOfflineChapters()
                    },
                )
                PlayerActionMenuItem(
                    label = stringResource(R.string.audiobook_player_menu_transcription),
                    icon = Icons.Rounded.Subtitles,
                    onClick = {
                        menuExpanded = false
                        onOpenTranscription()
                    },
                )
                PlayerActionMenuItem(
                    label = stringResource(R.string.audiobook_player_menu_book_detail),
                    icon = Icons.Rounded.Info,
                    onClick = {
                        menuExpanded = false
                        onOpenBookDetail()
                    },
                )
            }
        }
    }
}

@Composable
private fun PlayerActionMenuItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    val colors = nexoColors
    DropdownMenuItem(
        text = { Text(text = label, color = colors.textPrimary) },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        },
        onClick = onClick,
    )
}
