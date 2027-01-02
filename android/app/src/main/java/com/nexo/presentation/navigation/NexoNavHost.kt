package com.nexo.presentation.navigation

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.data.remote.addons.AddonNetworkPolicyStore
import com.nexo.data.remote.addons.AddonRegistry
import com.nexo.data.remote.catalog.CatalogProvider
import com.nexo.data.remote.catalog.CustomOpdsDataSource
import com.nexo.data.remote.catalog.CustomOpdsStore
import com.nexo.data.remote.drive.GoogleDriveAuthHelper
import com.nexo.data.remote.supabase.SupabaseProgressSync
import com.nexo.data.remote.sync.DriveColdBackupService
import com.nexo.data.remote.sync.SyncService
import com.nexo.data.repository.NotificationRepository
import com.nexo.data.repository.ReadingGoalRepository
import com.nexo.data.repository.TourRepository
import com.nexo.data.session.DefinitionPreferences
import com.nexo.data.session.DriveConnectPromptPrefs
import com.nexo.data.session.NotificationPreferencesStore
import com.nexo.data.session.ReaderPreferences
import com.nexo.data.session.ReadingGoalPreferences
import com.nexo.data.session.TranslationPreferences
import com.nexo.data.session.UpdatePrefs
import com.nexo.data.storage.CoverStorage
import com.nexo.data.update.UpdateDownloadCoordinator
import com.nexo.data.update.UpdateDownloader
import com.nexo.debug.DebugPrefs
import com.nexo.domain.access.AddonAccessResolver
import com.nexo.domain.connectivity.ConnectivityObserver
import com.nexo.domain.cover.BookCoverEnricher
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookFormat
import com.nexo.domain.notification.NotificationStore
import com.nexo.domain.repository.CacheRepository
import com.nexo.domain.repository.CollectionRepository
import com.nexo.domain.repository.DefinitionHistoryRepository
import com.nexo.domain.repository.DefinitionRepository
import com.nexo.domain.repository.DictionaryRepository
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.repository.StorageRepository
import com.nexo.domain.repository.TranslationHistoryRepository
import com.nexo.domain.repository.TranslationRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.update.CheckForUpdatesUseCase
import com.nexo.domain.update.UpdateNetworkGate
import com.nexo.domain.update.UpdateSettingsStore
import com.nexo.domain.usecase.DownloadAndImportBookUseCase
import com.nexo.domain.usecase.GetStatisticsUseCase
import com.nexo.presentation.debug.DebugPanel
import com.nexo.presentation.feature.audiobook.AudiobookPlayerController
import com.nexo.presentation.feature.audiobook.AudiobookPlayerScreen
import com.nexo.presentation.feature.audiobook.MiniAudiobookPlayer
import com.nexo.presentation.feature.highlights.HighlightsScreen
import com.nexo.presentation.feature.library.SaveWebArticleDialogHost
import com.nexo.presentation.feature.streak.StreakSheet
import com.nexo.presentation.navigation.InstallDeepLinkController
import com.nexo.presentation.navigation.feature.authGraph
import com.nexo.presentation.navigation.feature.bookDetailGraph
import com.nexo.presentation.navigation.feature.discoverGraph
import com.nexo.presentation.navigation.feature.homeGraph
import com.nexo.presentation.navigation.feature.libraryGraph
import com.nexo.presentation.navigation.feature.onboardingGraph
import com.nexo.presentation.navigation.feature.readerGraph
import com.nexo.presentation.navigation.feature.settingsGraph
import com.nexo.presentation.notification.NotificationToastBus
import com.nexo.presentation.notification.UpdatePromptRequests
import com.nexo.presentation.notification.UpdatesScreenRequests
import com.nexo.presentation.screen.StatisticsScreen
import com.nexo.presentation.screen.settings.UpdateDialogHost
import com.nexo.presentation.tour.LibraryTourHost
import com.nexo.presentation.tour.LocalReaderTourEnvironment
import com.nexo.presentation.tour.ReaderTourEnvironment
import com.nexo.presentation.tour.SampleBookDownloadOverlay
import com.nexo.presentation.tour.SampleBookLauncher
import com.nexo.presentation.tour.rememberSampleBookOpener
import com.nexo.ui.components.atoms.NexoSnackbar
import com.nexo.ui.components.atoms.NexoSnackbarTone
import com.nexo.ui.components.atoms.NexoSnackbarVisuals
import com.nexo.ui.components.molecules.BottomNavItem
import com.nexo.ui.components.molecules.NexoBottomNavBar
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.tour.LocalTourTargets
import com.nexo.ui.tour.TourTargetIds
import com.nexo.ui.tour.tourTarget
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Max time an import may stay non-Idle before the overlay watchdog force-
 * resets it. Generous enough for legitimate large-book imports (the timer
 * restarts on every stage change), yet bounded so a genuinely stuck overlay
 * never blocks the UI forever.
 */
private const val IMPORT_OVERLAY_WATCHDOG_TIMEOUT_MS = 120_000L

/**
 * The host's start destination, or `null` while it cannot be decided yet.
 *
 * @param isAuthenticated the auth state has a session.
 * @param hasDailyGoal whether the *active* account has a stored goal; `null`
 *   when the active account is not resolved yet. That distinction is the whole
 *   point: an unresolved account answers no question about goals, and reading
 *   `null` as "no goal" is what sent a returning user to the onboarding step for
 *   a split second on every launch. A `null` result keeps the host's spinner up
 *   until the real answer arrives.
 */
internal fun resolveStartDestination(
    isAuthenticated: Boolean,
    hasDailyGoal: Boolean?,
): String? =
    when {
        !isAuthenticated -> NexoDestination.Auth.route
        hasDailyGoal == null -> null
        !hasDailyGoal -> NexoDestination.OnboardingGoal.route
        else -> NexoDestination.Home.route
    }

/**
 * The goal answer the host acts on: the resolved one, else the local cache only
 * when it confirms a goal. An empty cache is not evidence of "no goal" (a second
 * device, a fresh install), so it stays unresolved and the host keeps its spinner
 * instead of showing the goal step until the remote answers.
 */
internal fun effectiveHasDailyGoal(
    resolved: Boolean?,
    localHasGoal: Boolean?,
): Boolean? = resolved ?: localHasGoal.takeIf { it == true }

@Composable
fun NexoNavHost(
    installDeepLinkController: InstallDeepLinkController,
    collectionInstallController: CollectionInstallController,
    googleDriveAuthHelper: GoogleDriveAuthHelper,
    activeUserProvider: ActiveUserProvider,
    libraryRepository: LibraryRepository,
    collectionRepository: CollectionRepository,
    readerRepository: ReaderRepository,
    readingStatsRepository: ReadingStatsRepository,
    readerPreferences: ReaderPreferences,
    dictionaryRepository: DictionaryRepository,
    dictionaryImageSearchRepository: com.nexo.domain.dictionary.DictionaryImageSearchRepository? = null,
    supabaseProgressSync: SupabaseProgressSync,
    translationRepository: TranslationRepository,
    translationPreferences: TranslationPreferences,
    definitionRepository: DefinitionRepository,
    definitionPreferences: DefinitionPreferences,
    catalogProvider: CatalogProvider,
    connectivityObserver: ConnectivityObserver,
    downloadAndImportBookUseCase: DownloadAndImportBookUseCase,
    audiobookDownloader: AudiobookDownloader? = null,
    audiobookPlayerController: AudiobookPlayerController,
    addonRegistry: AddonRegistry,
    addonNetworkPolicyStore: AddonNetworkPolicyStore,
    addonAccessResolver: AddonAccessResolver,
    syncService: SyncService,
    notificationStore: NotificationStore,
    notificationToastBus: NotificationToastBus,
    notificationRepository: NotificationRepository,
    getStatisticsUseCase: GetStatisticsUseCase,
    readingGoalRepository: ReadingGoalRepository,
    readingGoalPreferences: ReadingGoalPreferences,
    storageRepository: StorageRepository,
    driveColdBackupService: DriveColdBackupService,
    cacheRepository: CacheRepository,
    translationHistoryRepository: TranslationHistoryRepository,
    definitionHistoryRepository: DefinitionHistoryRepository,
    notificationPreferencesStore: NotificationPreferencesStore,
    coverStorage: CoverStorage,
    bookCoverEnricher: BookCoverEnricher? = null,
    checkForUpdatesUseCase: CheckForUpdatesUseCase,
    updatePrefs: UpdatePrefs,
    updateNetworkGate: UpdateNetworkGate,
    updateDownloader: UpdateDownloader,
    updateDownloadCoordinator: UpdateDownloadCoordinator,
    updateSettings: UpdateSettingsStore,
    customOpdsStore: CustomOpdsStore? = null,
    customOpdsDataSource: CustomOpdsDataSource? = null,
    appThemeMode: com.nexo.domain.model.ThemeMode = com.nexo.domain.model.ThemeMode.SYSTEM,
    onAppThemeModeChanged: (com.nexo.domain.model.ThemeMode) -> Unit = {},
    tourRepository: TourRepository? = null,
    toursEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val driveConnectPromptPrefs = remember { DriveConnectPromptPrefs(context) }
    val driveAuthHelper = googleDriveAuthHelper

    var selectedBookId by rememberSaveable { mutableStateOf("") }
    var selectedBookFilePath by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedBookFormat by rememberSaveable { mutableStateOf(BookFormat.EPUB.id) }
    val openBookInReader: (Book) -> Unit = { book ->
        selectedBookId = book.id
        selectedBookFilePath = book.filePath
        selectedBookFormat = book.format
        navController.navigate(ReaderRoute(book.id, book.filePath, book.format)) { launchSingleTop = true }
    }

    val sampleBookLauncher = remember { SampleBookLauncher(downloadAndImportBookUseCase) }
    val sampleBookOpener = rememberSampleBookOpener(sampleBookLauncher, activeUserProvider.userId.collectAsStateWithLifecycle().value, openBookInReader)

    // One-shot deep-link target for the nested Settings NavHost (e.g. account).
    // Consumed on first composition so a later bottom-nav Settings tap doesn't
    // re-open the stale route.
    var settingsInitialRoute by rememberSaveable { mutableStateOf<String?>(null) }

    val navHostViewModels =
        rememberNavHostViewModels(
            selectedBookId = selectedBookId,
            readerRepository = readerRepository,
            readingStatsRepository = readingStatsRepository,
            readerPreferences = readerPreferences,
            dictionaryRepository = dictionaryRepository,
            libraryRepository = libraryRepository,
            activeUserProvider = activeUserProvider,
            supabaseProgressSync = supabaseProgressSync,
            translationRepository = translationRepository,
            translationPreferences = translationPreferences,
            definitionRepository = definitionRepository,
            definitionPreferences = definitionPreferences,
            catalogProvider = catalogProvider,
            connectivityObserver = connectivityObserver,
            downloadAndImportBookUseCase = downloadAndImportBookUseCase,
            audiobookDownloader = audiobookDownloader,
            addonRegistry = addonRegistry,
            addonAccessResolver = addonAccessResolver,
        )
    val libraryViewModel = navHostViewModels.library
    val readerViewModel = navHostViewModels.reader
    val highlightsViewModel = navHostViewModels.highlights
    val statisticsViewModel = navHostViewModels.statistics
    val authViewModel = navHostViewModels.auth
    val homeViewModel = navHostViewModels.home
    val debugViewModel = navHostViewModels.debug
    val discoverViewModel = navHostViewModels.discover

    val authState by authViewModel.uiState.collectAsStateWithLifecycle()
    val isAuthenticated = authState.currentSession != null
    val isCheckingSession = authState.isCheckingSession

    SessionSyncEffect(
        session = authState.currentSession,
        homeViewModel = homeViewModel,
        getStatisticsUseCase = getStatisticsUseCase,
        readerViewModel = readerViewModel,
        activeUserProvider = activeUserProvider,
    )

    // Resolved here (not inside the screens) so the tabs never read the session
    // through a service locator, and all of them show the same avatar and streak.
    val homeUiState by homeViewModel.uiState.collectAsStateWithLifecycle()
    var showStreakSheet by rememberSaveable { mutableStateOf(false) }
    val topBarIdentity =
        rememberTopBarIdentity(
            session = authState.currentSession,
            streak = homeUiState.streak,
            onOpenAccount = {
                settingsInitialRoute = NexoDestination.SettingsAccount.route
                navController.navigateToSettingsTab(homeRoute = NexoDestination.Home.route)
            },
            onOpenStreak = { showStreakSheet = true },
            fallbackAvatarUrl = homeUiState.avatarUrl,
        )

    var showDebugSheet by remember { mutableStateOf(false) }

    if (showStreakSheet) {
        val currentBook = homeUiState.currentBooks.firstOrNull()
        val streakUserId by activeUserProvider.userId.collectAsStateWithLifecycle()
        StreakSheet(
            streak = homeUiState.streak,
            userId = streakUserId.orEmpty(),
            currentBookTitle = currentBook?.title,
            onOpenStatistics = {
                showStreakSheet = false
                navController.navigate(NexoDestination.Statistics.route) { launchSingleTop = true }
            },
            onOpenGoal = {
                showStreakSheet = false
                settingsInitialRoute = NexoDestination.SettingsDailyGoal.route
                navController.navigateToSettingsTab(homeRoute = NexoDestination.Home.route)
            },
            onPrimaryAction = {
                showStreakSheet = false
                if (currentBook != null) {
                    openBookInReader(currentBook)
                } else {
                    navController.navigateToBottomTab(
                        route = NexoDestination.Library.route,
                        homeRoute = NexoDestination.Home.route,
                    )
                }
            },
            onDismiss = { showStreakSheet = false },
        )
    }

    GlobalEventCollector(
        libraryUiEvent = libraryViewModel.uiEvent,
        readerUiEvent = readerViewModel.uiEvent,
        highlightsUiEvent = highlightsViewModel.uiEvent,
        statisticsUiEvent = statisticsViewModel.uiEvent,
        homeUiEvent = homeViewModel.uiEvent,
        authUiEvent = authViewModel.uiEvent,
        navController = navController,
        snackbarHostState = snackbarHostState,
        context = context,
        onOpenBookAtLocation = { event ->
            val audioRange =
                com.nexo.domain.model.AudiobookHighlightRange
                    .decode(event.cfiRange)
            if (audioRange != null) {
                audiobookPlayerController.seekToHighlight(event.bookId, audioRange)
                navController.navigate(audiobookPlayerRoute(event.bookId)) { launchSingleTop = true }
            } else {
                val book = libraryRepository.getBookById(event.bookId, activeUserProvider.requireUserId())
                if (book != null) {
                    selectedBookId = book.id
                    selectedBookFilePath = book.filePath
                    selectedBookFormat = book.format
                    readerViewModel.lifecycleHolder.navigateToCfiAfterLoad(event.cfiRange)
                    navController.navigate(ReaderRoute(book.id, book.filePath, book.format)) {
                        launchSingleTop = true
                    }
                } else {
                    snackbarHostState.showSnackbar(context.getString(com.nexo.R.string.book_not_found))
                }
            }
        },
    )

    DrivePromptHost(
        driveAuthHelper = driveAuthHelper,
        prefs = driveConnectPromptPrefs,
        authSession = authState.currentSession,
        importEvents = libraryViewModel.importEvents,
        snackbarHostState = snackbarHostState,
        syncService = syncService,
        notificationStore = notificationStore,
    )

    // NOTIF: load persisted history once, then present store-delivered toasts
    // through the shared snackbar host so the tray and toast share one surface.
    LaunchedEffect(notificationStore) {
        notificationStore.ensureLoaded()
    }
    LaunchedEffect(notificationToastBus) {
        notificationToastBus.events.collect { event ->
            if (event is com.nexo.domain.event.UiEvent.ShowToast) {
                snackbarHostState.showSnackbar(
                    NexoSnackbarVisuals(
                        message = event.message,
                        tone = event.tone.toSnackbarTone(),
                    ),
                )
            }
        }
    }

    // ── Addon install deep-link dialog (nextpage://install) ─────────────
    AddonInstallDialogHost(controller = installDeepLinkController)

    // ── Addon collection deep-link dialog (nexo://collection) ───────────
    AddonCollectionInstallDialogHost(controller = collectionInstallController)

    // ── Save web article ("Read Later") dialog & reader launch ──────────
    SaveWebArticleDialogHost(libraryViewModel = libraryViewModel)
    LaunchedEffect(libraryViewModel) {
        libraryViewModel.openWebArticleEvents.collect { book ->
            openBookInReader(book)
        }
    }

    // ── App-update self-check (SDD app-auto-update) ────────────────────
    // Single shared instance: the startup check fires once here, the About
    // manual row (settings graph) drives the same state. The dialog host
    // lives at root so the startup prompt surfaces on any screen.
    val updateViewModel = rememberUpdateViewModel(checkForUpdatesUseCase, updatePrefs, updateNetworkGate, updateDownloader, updateDownloadCoordinator, updateSettings)
    LaunchedEffect(Unit) {
        updateViewModel.checkAtStartup()
    }
    // The launch check never interrupts: a found version is announced in a
    // snackbar whose action opens the update sheet.
    // Resolved here, not inside the coroutine, so a language change re-resolves them.
    val updateAnnouncement = stringResource(com.nexo.feature.settings.R.string.update_announcement)
    val updateViewLabel = stringResource(com.nexo.feature.settings.R.string.update_view)
    LaunchedEffect(updateViewModel) {
        updateViewModel.announcements.collect { candidate ->
            val result =
                snackbarHostState.showSnackbar(
                    NexoSnackbarVisuals(
                        message = String.format(Locale.getDefault(), updateAnnouncement, candidate.version),
                        tone = NexoSnackbarTone.INFO,
                        actionLabel = updateViewLabel,
                        duration = SnackbarDuration.Long,
                    ),
                )
            if (result == SnackbarResult.ActionPerformed) updateViewModel.showPrompt()
        }
    }
    // A tap on the update notification opens the sheet directly.
    val updatePromptRequested by UpdatePromptRequests.pending.collectAsStateWithLifecycle()
    LaunchedEffect(updatePromptRequested) {
        if (updatePromptRequested) {
            UpdatePromptRequests.consume()
            updateViewModel.requestPrompt()
        }
    }
    val updatesScreenRequested by UpdatesScreenRequests.pending.collectAsStateWithLifecycle()
    LaunchedEffect(updatesScreenRequested) {
        if (updatesScreenRequested) {
            UpdatesScreenRequests.consume()
            navController.navigate(NexoDestination.SettingsUpdates.route) { launchSingleTop = true }
        }
    }
    UpdateDialogHost(
        viewModel = updateViewModel,
        onShowDetails = { navController.navigate(NexoDestination.SettingsUpdates.route) { launchSingleTop = true } },
    )

    // ── Supabase OAuth deep-link handling ────────────────────────────
    // NOTE: Google sign-in now uses native Credential Manager (no browser OAuth).
    // This deep-link handler is kept for backward compatibility with any
    // future OAuth flows that may use browser-based auth, but is currently a no-op
    // for Google sign-in.

    // NOTE: Book loading is handled directly by ReaderScreen via LaunchedEffect(selectedBookId, bookFilePath, bookFormat).
    // No need to pre-load here; restoreProgressForBook is called inside loadBook flow.

    val bottomNavDestinations =
        listOf(
            NexoDestination.Home,
            NexoDestination.Library,
            NexoDestination.Discover,
            NexoDestination.Highlights,
            NexoDestination.Settings,
        )

    // Whitelist de rutas donde el BottomNav debe mostrarse
    val bottomNavRoutes = bottomNavDestinations.map { it.route }.toSet()

    // Onboarding goal gating (REQ-daily-reading-goal-2, SCEN-daily-reading-goal-1/2):
    // authenticated users with no stored goal land on onboarding/goal first.
    // Reactive on TWO keys: dailyGoalVersion (bumped after save, so the gate
    // recomputes without a process restart) and the active account id (so
    // switching accounts re-evaluates the gate instead of reusing the previous
    // account's answer). See [OnboardingGate] for why no extra flag exists.
    var dailyGoalVersion by remember { mutableStateOf(0) }
    val activeUserId by activeUserProvider.userId.collectAsStateWithLifecycle()
    // The goal belongs to an account, and the account is only known once
    // SessionSyncEffect has published it. A null id therefore means "not yet
    // resolved" — NOT "this account has no goal": the latter answer would send a
    // returning user to the goal step for the split second before the id lands,
    // which is the flash the gate must not produce. Hold the spinner instead.
    //
    // T3: the answer must also cross devices. The local cache is empty on a
    // second device, so the synchronous read would report "no goal" and flash
    // onboarding before the remote row arrives. [ReadingGoalGate.resolve] runs
    // the cross-device sync and only answers `false` when the remote confirmed
    // the absence; while unresolved (id not landed, or offline with no cache)
    // the state stays `null` and the spinner below stays up.
    var hasDailyGoal by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(activeUserId, dailyGoalVersion) {
        hasDailyGoal =
            when (activeUserId) {
                null -> null
                else -> ReadingGoalGate.resolve(readingGoalRepository, activeUserId)
            }
    }
    // Keep a synchronous fallback for the local, already-resolved case so a
    // returning user on a warm cache never waits on the effect to run.
    val localHasDailyGoal =
        remember(dailyGoalVersion, activeUserId) {
            activeUserId?.let { OnboardingGate.hasDailyGoal(readingGoalPreferences) }
        }
    val startDestination =
        resolveStartDestination(
            isAuthenticated = isAuthenticated,
            hasDailyGoal = effectiveHasDailyGoal(hasDailyGoal, localHasDailyGoal),
        )

    // A tap on the audiobook media notification opens the active player once
    // the navigation host is ready; with no active audiobook it stays put.
    val audiobookLaunchRequested by OpenAudiobookPlayerRequests.pending.collectAsStateWithLifecycle()
    val audiobookLaunchState by audiobookPlayerController.state.collectAsStateWithLifecycle()
    val audiobookLaunchRoute = OpenAudiobookPlayerRequests.routeForActiveBook(audiobookLaunchState.bookId)
    LaunchedEffect(audiobookLaunchRequested, audiobookLaunchRoute, startDestination) {
        if (!audiobookLaunchRequested || startDestination == null) return@LaunchedEffect
        OpenAudiobookPlayerRequests.consume()
        if (audiobookLaunchRoute != null) {
            navController.navigate(audiobookLaunchRoute) { launchSingleTop = true }
        }
    }

    // ── Password-reset deep link (nextpage://auth/reset-password) ──────
    // Cold-start resolution: if the app was opened from a reset-password
    DeepLinkHandler(
        navController = navController,
        isCheckingSession = isCheckingSession,
        isAuthenticated = isAuthenticated,
    )

    // A widget tap on a book opens it in the reader once the home graph is up;
    // a book that no longer exists just leaves the app open.
    // The request is collected, not used as an effect key: consume() clears it,
    // and a key change cancelled this effect while getBookById was suspended, so
    // most taps landed on Home.
    val homeGraphReady =
        startDestination == NexoDestination.Home.route &&
            navController.currentBackStackEntryAsState().value != null
    LaunchedEffect(homeGraphReady, activeUserId) {
        val userId = activeUserId
        if (!homeGraphReady || userId == null) return@LaunchedEffect
        OpenBookRequests.pending.filterNotNull().collect {
            val bookId = OpenBookRequests.consume() ?: return@collect
            libraryRepository.getBookById(bookId, userId)?.let(openBookInReader)
        }
    }

    // Android Share Sheet ("Share -> NEXO"): open the Save Web Article dialog
    // pre-filled with the shared URL once the authenticated session is ready.
    LaunchedEffect(isAuthenticated, isCheckingSession, activeUserId) {
        if (!isAuthenticated || isCheckingSession || activeUserId == null) return@LaunchedEffect
        SharedArticleRequests.pending.filterNotNull().collect {
            val sharedUrl = SharedArticleRequests.consume() ?: return@collect
            libraryViewModel.openSaveWebArticleDialog(initialUrl = sharedUrl)
        }
    }

    val readerTourEnvironment =
        remember(tourRepository, activeUserId, toursEnabled, isAuthenticated) {
            tourRepository?.let { ReaderTourEnvironment(it, activeUserId, toursEnabled && isAuthenticated) }
        }
    val density = LocalDensity.current
    val barScroll =
        remember(density) {
            BottomBarScrollState(
                hideThresholdPx = with(density) { BottomBarHideThreshold.toPx() },
                showThresholdPx = with(density) { BottomBarShowThreshold.toPx() },
            )
        }
    var tourOnScreen by remember { mutableStateOf(false) }
    var settingsSubPageOpen by remember { mutableStateOf(false) }
    val touchExploration = rememberTouchExplorationEnabled()
    LaunchedEffect(barScroll, tourOnScreen, settingsSubPageOpen, touchExploration) {
        barScroll.setForcedVisible(tourOnScreen || settingsSubPageOpen || touchExploration)
    }
    LaunchedEffect(navController, barScroll) {
        navController.currentBackStackEntryFlow.collect { barScroll.onRouteChanged(it.destination.route) }
    }
    CompositionLocalProvider(LocalReaderTourEnvironment provides readerTourEnvironment) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (isCheckingSession || startDestination == null) {
                // Fallback while the session is being restored, and while the
                // active account is still unknown (see `startDestination` above).
                // The native splash screen (MainActivity) normally covers the first
                // window via setKeepOnScreenCondition; this centered spinner guards
                // against any gap after the splash dismisses before navigation
                // settles and before the account id lands.
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Scaffold(
                    bottomBar = {
                        val currentBackStack = navController.currentBackStackEntryAsState().value
                        val currentRoute = currentBackStack?.destination?.route
                        val audiobookState by audiobookPlayerController.state.collectAsStateWithLifecycle()
                        val showBottomNav = isAuthenticated && currentRoute != null && currentRoute in bottomNavRoutes
                        val showMiniPlayer = audiobookState.bookId != null && currentRoute != NexoDestination.AudiobookPlayer.route
                        Column {
                            if (showMiniPlayer) {
                                MiniAudiobookPlayer(
                                    state = audiobookState,
                                    onOpen = {
                                        audiobookState.bookId?.let { id ->
                                            navController.navigate(audiobookPlayerRoute(id)) { launchSingleTop = true }
                                        }
                                    },
                                    onTogglePlayPause = audiobookPlayerController::togglePlayPause,
                                    onSkipBack = audiobookPlayerController::skipBack15s,
                                    onClose = audiobookPlayerController::dismiss,
                                    modifier =
                                        if (showBottomNav) {
                                            Modifier.padding(bottom = 10.dp)
                                        } else {
                                            Modifier.navigationBarsPadding().padding(bottom = 8.dp)
                                        },
                                )
                            }
                            if (showBottomNav) {
                                val bottomNavItems =
                                    bottomNavDestinations.map { dest ->
                                        BottomNavItem(dest.route, dest.labelRes, checkNotNull(dest.icon), dest.selectedIcon ?: checkNotNull(dest.icon))
                                    }
                                val hideProgress = rememberBottomBarHideProgress(barScroll)
                                val hideExtraPx = with(density) { BottomBarHideExtra.toPx() }
                                NexoBottomNavBar(
                                    modifier =
                                        Modifier.graphicsLayer {
                                            translationY = hideProgress() * (size.height + hideExtraPx)
                                        },
                                    destinations = bottomNavItems,
                                    currentRoute = currentRoute,
                                    onTabSelected = { route ->
                                        navController.navigateToBottomTab(
                                            route = route,
                                            homeRoute = NexoDestination.Home.route,
                                        )
                                    },
                                    tabModifier = { route ->
                                        if (route == NexoDestination.Discover.route) Modifier.tourTarget(TourTargetIds.DISCOVER_TAB) else Modifier
                                    },
                                )
                            }
                        }
                    },
                ) { innerPadding ->
                    Box(modifier = Modifier.fillMaxSize().nestedScroll(barScroll.connection)) {
                        NavHost(
                            navController = navController,
                            startDestination = startDestination,
                        ) {
                            authGraph(
                                navController = navController,
                                authViewModel = authViewModel,
                                readingGoalRepository = readingGoalRepository,
                            )

                            onboardingGraph(
                                navController = navController,
                                readingGoalPreferences = readingGoalPreferences,
                                readingGoalRepository = readingGoalRepository,
                                activeUserProvider = activeUserProvider,
                                onOnboardingCompleted = { dailyGoalVersion++ },
                            )

                            homeGraph(
                                navController = navController,
                                homeViewModel = homeViewModel,
                                libraryViewModel = libraryViewModel,
                                activeUser = activeUserProvider,
                                notificationHistory = notificationRepository,
                                contentPadding = innerPadding,
                                onOpenSampleBook = sampleBookOpener.open,
                                onSelectBook = { id, path, format ->
                                    selectedBookId = id
                                    selectedBookFilePath = path
                                    selectedBookFormat = format
                                },
                                onOpenNotification = { notification ->
                                    resolveNotificationTarget(notification)?.let { destination ->
                                        when (destination) {
                                            is ResolvedNotificationTarget.Book -> {
                                                scope.launch {
                                                    val book = libraryRepository.getBookById(destination.bookId, activeUserProvider.requireUserId())
                                                    if (book != null) {
                                                        selectedBookId = book.id
                                                        selectedBookFilePath = book.filePath
                                                        selectedBookFormat = book.format
                                                        navController.navigate("book_detail/${book.id}") {
                                                            launchSingleTop = true
                                                        }
                                                    }
                                                }
                                            }
                                            is ResolvedNotificationTarget.Route -> {
                                                destination.settingsInitialRoute?.let { settingsInitialRoute = it }
                                                navController.navigate(destination.rootRoute.route) {
                                                    launchSingleTop = true
                                                }
                                            }
                                        }
                                    }
                                },
                                onSettingsInitialRoute = { route -> settingsInitialRoute = route },
                                onOpenStreak = { showStreakSheet = true },
                            )

                            bookDetailGraph(
                                navController = navController,
                                libraryRepository = libraryRepository,
                                collectionRepository = collectionRepository,
                                activeUserProvider = activeUserProvider,
                                coverStorage = coverStorage,
                                bookCoverEnricher = bookCoverEnricher,
                                readerViewModel = readerViewModel,
                                contentPadding = innerPadding,
                                onSelectBook = { id, path, format ->
                                    selectedBookId = id
                                    selectedBookFilePath = path
                                    selectedBookFormat = format
                                },
                            )

                            discoverGraph(
                                navController = navController,
                                contentPadding = innerPadding,
                                discoverViewModel = discoverViewModel,
                                catalogProvider = catalogProvider,
                                activeUser = activeUserProvider,
                                topBarIdentity = topBarIdentity,
                                downloadAndImportBookUseCase = downloadAndImportBookUseCase,
                                audiobookDownloader = audiobookDownloader,
                                libraryRepository = libraryRepository,
                            )

                            composable(
                                route = NexoDestination.AudiobookPlayer.route,
                                arguments = listOf(navArgument("bookId") { type = NavType.StringType }),
                                enterTransition = { fadeIn() },
                                exitTransition = { fadeOut() },
                                popEnterTransition = { fadeIn() },
                                popExitTransition = { fadeOut() },
                            ) { backStackEntry ->
                                val audiobookId = backStackEntry.arguments?.getString("bookId") ?: return@composable
                                AudiobookPlayerScreen(
                                    contentPadding = innerPadding,
                                    bookId = audiobookId,
                                    controller = audiobookPlayerController,
                                    onNavigateBack = { navController.popBackStack() },
                                    onSwitchToReading = { epubBookId ->
                                        scope.launch {
                                            val userId = activeUserProvider.currentUserId()
                                            if (userId != null) {
                                                libraryRepository.getBookById(epubBookId, userId)?.let(openBookInReader)
                                            }
                                        }
                                    },
                                    onOpenBookDetail = { targetBookId ->
                                        navController.navigate("book_detail/$targetBookId") {
                                            launchSingleTop = true
                                        }
                                    },
                                    dictionaryRepository = dictionaryRepository,
                                    definitionRepository = definitionRepository,
                                    translationRepository = translationRepository,
                                    definitionPreferences = definitionPreferences,
                                    translationPreferences = translationPreferences,
                                )
                            }

                            libraryGraph(
                                navController = navController,
                                libraryViewModel = libraryViewModel,
                                activeUser = activeUserProvider,
                                driveAuthHelper = driveAuthHelper,
                                topBarIdentity = topBarIdentity,
                                contentPadding = innerPadding,
                                onSelectBook = { id, path, format ->
                                    selectedBookId = id
                                    selectedBookFilePath = path
                                    selectedBookFormat = format
                                },
                                onSettingsInitialRoute = { route -> settingsInitialRoute = route },
                            )

                            readerGraph(
                                navController = navController,
                                readerViewModel = readerViewModel,
                                selectedBookId = selectedBookId,
                                selectedBookFilePath = selectedBookFilePath,
                                selectedBookFormat = selectedBookFormat,
                                contentPadding = innerPadding,
                                connectivityObserver = connectivityObserver,
                                onOpenBook = openBookInReader,
                            )

                            composable(
                                route = NexoDestination.Highlights.route,
                                enterTransition = { fadeIn() },
                                exitTransition = { fadeOut() },
                                popEnterTransition = { fadeIn() },
                                popExitTransition = { fadeOut() },
                            ) {
                                HighlightsScreen(
                                    contentPadding = innerPadding,
                                    viewModel = highlightsViewModel,
                                    identity = topBarIdentity,
                                )
                            }

                            composable(
                                route = NexoDestination.Statistics.route,
                                enterTransition = { fadeIn() },
                                exitTransition = { fadeOut() },
                                popEnterTransition = { fadeIn() },
                                popExitTransition = { fadeOut() },
                            ) {
                                StatisticsScreen(
                                    contentPadding = innerPadding,
                                    viewModel = statisticsViewModel,
                                    authSession = authState.currentSession,
                                    onOpenAccount = {
                                        settingsInitialRoute = NexoDestination.SettingsAccount.route
                                        navController.navigateToSettingsTab(homeRoute = NexoDestination.Home.route)
                                    },
                                )
                            }

                            settingsGraph(
                                navController = navController,
                                readerPreferences = readerPreferences,
                                readingGoalPreferences = readingGoalPreferences,
                                readingGoalRepository = readingGoalRepository,
                                notificationPreferencesStore = notificationPreferencesStore,
                                storageRepository = storageRepository,
                                driveColdBackupService = driveColdBackupService,
                                cacheRepository = cacheRepository,
                                libraryRepository = libraryRepository,
                                readerRepository = readerRepository,
                                activeUserProvider = activeUserProvider,
                                translationPreferences = translationPreferences,
                                translationRepository = translationRepository,
                                translationHistoryRepository = translationHistoryRepository,
                                definitionRepository = definitionRepository,
                                definitionHistoryRepository = definitionHistoryRepository,
                                definitionPreferences = definitionPreferences,
                                addonRegistry = addonRegistry,
                                addonNetworkPolicyStore = addonNetworkPolicyStore,
                                authViewModel = authViewModel,
                                statisticsViewModel = statisticsViewModel,
                                dictionaryRepository = dictionaryRepository,
                                dictionaryImageSearchRepository = dictionaryImageSearchRepository,
                                notificationStore = notificationStore,
                                driveAuthHelper = driveAuthHelper,
                                currentSession = authState.currentSession,
                                settingsInitialRoute = { settingsInitialRoute },
                                onSettingsInitialRouteConsumed = { settingsInitialRoute = null },
                                appThemeMode = appThemeMode,
                                onAppThemeModeChanged = onAppThemeModeChanged,
                                contentPadding = innerPadding,
                                updateViewModel = updateViewModel,
                                customOpdsStore = customOpdsStore,
                                customOpdsDataSource = customOpdsDataSource,
                                onSubPageOpenChange = { settingsSubPageOpen = it },
                            )
                        }

                        ImportOverlayHost(libraryViewModel = libraryViewModel)
                    }

                    // Losing the session (sign-out, or an account removed while the app
                    // runs) sends the user to the login from HERE, once the session is
                    // actually null. Callers must not navigate themselves: signOut()
                    // first stops sync (up to 5s) and only then clears the session, so
                    // a caller that navigated straight away landed on the login while
                    // the old session was still set. The login's "already signed in"
                    // effect then bounced back to Home, and the session cleared under
                    // it, stranding the user on an empty Home with no bottom bar.
                    // Changing NavHost's startDestination does not move an existing
                    // back stack, so the transition needs this explicit navigation.
                    var wasAuthenticated by remember { mutableStateOf(isAuthenticated) }
                    LaunchedEffect(isAuthenticated) {
                        if (wasAuthenticated && !isAuthenticated) {
                            navController.navigate(NexoDestination.Auth.route) {
                                popUpTo(0) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                        wasAuthenticated = isAuthenticated
                    }

                    // DrivePromptHost handles its own dialog; no host-level dialog needed

                    // ── Debug FAB ──────────────────────────────────────────────────
                    // FR-AD1: the persisted DebugPrefs toggle is the SOLE authority.
                    // The previous local-user-only conjunct was removed.
                    val showDebugFab = DebugPrefs.isEnabled(context)

                    if (showDebugFab) {
                        FloatingActionButton(
                            onClick = { showDebugSheet = true },
                            modifier =
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(16.dp),
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        ) {
                            Icon(
                                imageVector = NexoIcons.BugReport,
                                contentDescription = "Debug",
                            )
                        }
                    }

                    // ── Debug Panel Sheet ──────────────────────────────────────────
                    if (showDebugSheet) {
                        // SDD reader-uiState-cleanup S6: panel takes the session slice, not the VM.
                        val readerSessionUiState by readerViewModel.sessionUiState.collectAsStateWithLifecycle()
                        DebugPanel(
                            viewModel = debugViewModel,
                            authViewModel = authViewModel,
                            session = readerSessionUiState,
                            syncService = syncService,
                            onDismiss = { showDebugSheet = false },
                        )
                    }
                }
                SampleBookDownloadOverlay(sampleBookOpener)
                val tourTargets = LocalTourTargets.current
                if (tourRepository != null && tourTargets != null) {
                    val tourRoute =
                        navController
                            .currentBackStackEntryAsState()
                            .value
                            ?.destination
                            ?.route
                    LibraryTourHost(
                        enabled = toursEnabled && isAuthenticated && tourRoute == NexoDestination.Library.route,
                        userId = activeUserId,
                        repository = tourRepository,
                        targets = tourTargets,
                        sampleBooks = sampleBookLauncher,
                        onOpenBook = openBookInReader,
                        onActiveChange = { tourOnScreen = it },
                    )
                }
            }
            SnackbarHost(
                hostState = snackbarHostState,
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 8.dp, start = 16.dp, end = 16.dp)
                        .zIndex(SNACKBAR_OVERLAY_Z_INDEX),
            ) { data ->
                NexoSnackbar(
                    snackbarData = data,
                    dismissContentDescription = stringResource(com.nexo.R.string.action_dismiss_snackbar),
                )
            }
        }
    }
}

private const val SNACKBAR_OVERLAY_Z_INDEX = 10f
private val BottomBarHideThreshold = 24.dp
private val BottomBarShowThreshold = 12.dp
private val BottomBarHideExtra = 16.dp
