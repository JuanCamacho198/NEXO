package com.nexo.presentation.navigation

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nexo.R
import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.data.remote.addons.AddonRegistry
import com.nexo.data.remote.addons.AddonRegistryLike
import com.nexo.data.remote.catalog.CatalogFeaturedSort
import com.nexo.data.remote.catalog.CatalogProvider
import com.nexo.data.remote.supabase.SupabaseProgressSync
import com.nexo.data.session.DefinitionPreferences
import com.nexo.data.session.DiscoverFilterPreferences
import com.nexo.data.session.ReaderPreferences
import com.nexo.data.session.TranslationPreferences
import com.nexo.data.session.UpdatePrefs
import com.nexo.data.storage.CoverStorage
import com.nexo.data.update.UpdateDownloadCoordinator
import com.nexo.data.update.UpdateDownloader
import com.nexo.di.modules.EbookDownloadEntryPoint
import com.nexo.domain.access.AddonAccessResolver
import com.nexo.domain.connectivity.ConnectivityObserver
import com.nexo.domain.cover.BookCoverEnricher
import com.nexo.domain.dictionary.DictionaryImageSearchRepository
import com.nexo.domain.discover.DiscoverLanguageFilter
import com.nexo.domain.notification.Category
import com.nexo.domain.notification.Interruption
import com.nexo.domain.notification.NotificationRouteTarget
import com.nexo.domain.notification.NotificationSource
import com.nexo.domain.notification.NotificationStore
import com.nexo.domain.notification.NotificationTarget
import com.nexo.domain.notification.NotifyDraft
import com.nexo.domain.notification.Severity
import com.nexo.domain.repository.CacheRepository
import com.nexo.domain.repository.CollectionRepository
import com.nexo.domain.repository.DefinitionRepository
import com.nexo.domain.repository.DictionaryRepository
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.repository.StorageRepository
import com.nexo.domain.repository.TranslationRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.update.CheckForUpdatesUseCase
import com.nexo.domain.update.UpdateNetworkGate
import com.nexo.domain.update.UpdateSettingsStore
import com.nexo.domain.usecase.DownloadAndImportBookUseCase
import com.nexo.presentation.debug.DebugViewModel
import com.nexo.presentation.feature.audiobook.WorkManagerAudiobookDownloadManager
import com.nexo.presentation.feature.discover.DiscoverSectionViewModel
import com.nexo.presentation.feature.discover.DiscoverSectionViewModelFactory
import com.nexo.presentation.screen.settings.AddonSettingsViewModelFactory
import com.nexo.presentation.util.AndroidStringResolver
import com.nexo.presentation.viewmodel.AddonSettingsViewModel
import com.nexo.presentation.viewmodel.AuthViewModel
import com.nexo.presentation.viewmodel.BookDetailViewModel
import com.nexo.presentation.viewmodel.CoilRailCoverProbe
import com.nexo.presentation.viewmodel.CollectionsViewModel
import com.nexo.presentation.viewmodel.DictionaryViewModel
import com.nexo.presentation.viewmodel.DiscoverViewModel
import com.nexo.presentation.viewmodel.DiscoverViewModelFactory
import com.nexo.presentation.viewmodel.EditBookMetadataViewModel
import com.nexo.presentation.viewmodel.HighlightsViewModel
import com.nexo.presentation.viewmodel.HomeViewModel
import com.nexo.presentation.viewmodel.LibraryViewModel
import com.nexo.presentation.viewmodel.PerformanceViewModel
import com.nexo.presentation.viewmodel.ReaderViewModel
import com.nexo.presentation.viewmodel.ReaderViewModelFactory
import com.nexo.presentation.viewmodel.SettingsDevicesViewModel
import com.nexo.presentation.viewmodel.StatisticsViewModel
import com.nexo.presentation.viewmodel.StorageViewModel
import com.nexo.presentation.viewmodel.SyncChipViewModel
import com.nexo.presentation.viewmodel.SyncStatusViewModel
import com.nexo.presentation.viewmodel.UpdateViewModel
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers

/**
 * Holder grouping the host-scoped ViewModels.
 *
 * ViewModels are created once in the host via [rememberNavHostViewModels] and
 * injected into feature NavGraphBuilders — builders never call viewModel() inside composable.
 *
 * This file is the single designated provider for production ViewModel
 * resolution: every `viewModel()`/`hiltViewModel()` call in `src/main` lives
 * here, every direct `*ViewModel(...)` construction lives here, and callers
 * receive the instance as a parameter. Enforced over the whole production
 * source set by `NoInlineViewModelResolutionTest` (no inline
 * `viewModel()`/`hiltViewModel()`) and `DirectViewModelConstructionTest` (no
 * direct construction inside a composable body).
 */
internal data class ViewModelProviders(
    val library: LibraryViewModel,
    val reader: ReaderViewModel,
    val highlights: HighlightsViewModel,
    val statistics: StatisticsViewModel,
    val auth: AuthViewModel,
    val home: HomeViewModel,
    val debug: DebugViewModel,
    val discover: DiscoverViewModel,
)

/**
 * Creates and remembers all host-scoped ViewModels — the single-sourced path.
 *
 * Plain VMs use `hiltViewModel()`; Reader/Discover keep assisted factories.
 * selectedBookId is still host-owned and passed to Reader via defaultBookId at creation time,
 * then kept in sync via write lambdas (see BookDetail/Reader graphs).
 */
@Composable
internal fun rememberNavHostViewModels(
    selectedBookId: String,
    readerRepository: ReaderRepository,
    readingStatsRepository: ReadingStatsRepository,
    readerPreferences: ReaderPreferences,
    dictionaryRepository: DictionaryRepository,
    libraryRepository: LibraryRepository,
    activeUserProvider: ActiveUserProvider,
    supabaseProgressSync: SupabaseProgressSync,
    translationRepository: TranslationRepository,
    translationPreferences: TranslationPreferences,
    definitionRepository: DefinitionRepository,
    definitionPreferences: DefinitionPreferences,
    catalogProvider: CatalogProvider,
    connectivityObserver: ConnectivityObserver,
    downloadAndImportBookUseCase: DownloadAndImportBookUseCase,
    audiobookDownloader: AudiobookDownloader? = null,
    addonRegistry: AddonRegistry,
    addonAccessResolver: AddonAccessResolver,
): ViewModelProviders {
    val context = LocalContext.current
    val application = context.applicationContext as android.app.Application

    // Resolved with stringResource, not context.getString: reading a resource
    // through LocalContext.current inside a composable trips the Compose lint
    // rule LocalContextGetResourceValueCall. Same pattern as ImportLauncher.
    val bookNotFoundMessage = stringResource(R.string.book_not_found)

    val libraryViewModel: LibraryViewModel = hiltViewModel()

    val readerViewModel: ReaderViewModel =
        viewModel(
            factory =
                ReaderViewModelFactory(
                    application = application,
                    readerRepository = readerRepository,
                    readingStatsRepository = readingStatsRepository,
                    readerPreferences = readerPreferences,
                    defaultBookId = selectedBookId,
                    dictionaryRepository = dictionaryRepository,
                    libraryRepository = libraryRepository,
                    activeUser = activeUserProvider,
                    supabaseProgressSync = supabaseProgressSync,
                    translationRepository = translationRepository,
                    translationPreferences = translationPreferences,
                    definitionRepository = definitionRepository,
                    definitionPreferences = definitionPreferences,
                    bookNotFoundMessage = bookNotFoundMessage,
                ),
        )

    val highlightsViewModel: HighlightsViewModel = hiltViewModel()

    val statisticsViewModel: StatisticsViewModel = hiltViewModel()

    val authViewModel: AuthViewModel = hiltViewModel()

    val homeViewModel: HomeViewModel = hiltViewModel()

    val debugViewModel: DebugViewModel = hiltViewModel()

    val discoverFilterPreferences = remember(application) { DiscoverFilterPreferences(application) }
    val audiobookBackgroundDownloads = remember(application) { WorkManagerAudiobookDownloadManager(application) }
    val ebookBackgroundDownloads =
        remember(application) {
            runCatching {
                EntryPointAccessors
                    .fromApplication(application, EbookDownloadEntryPoint::class.java)
                    .ebookBackgroundDownloader()
            }.getOrNull()
        }
    val discoverViewModel: DiscoverViewModel =
        viewModel(
            factory =
                DiscoverViewModelFactory(
                    catalogProvider = catalogProvider,
                    connectivityObserver = connectivityObserver,
                    downloadAndImportBookUseCase = downloadAndImportBookUseCase,
                    activeUser = activeUserProvider,
                    registerAddonChangeListener = { listener ->
                        addonRegistry.addOnChangedListener(listener)
                    },
                    addonConsent = { addonId -> addonRegistry.hasAddonConsent(addonId) },
                    onAddonConsentChange = { addonId, granted ->
                        if (granted) {
                            addonRegistry.recordAddonConsent(addonId)
                        } else {
                            addonRegistry.revokeAddonConsent(addonId)
                        }
                    },
                    addonResolve = { addonId, book -> addonAccessResolver.resolve(addonId, book) },
                    railCoverProbe = CoilRailCoverProbe(application),
                    initialLanguage = discoverFilterPreferences.loadLanguage(),
                    onLanguagePreferenceChange = discoverFilterPreferences::saveLanguage,
                    audiobookDownloader = audiobookDownloader,
                    libraryRepository = libraryRepository,
                    audiobookBackgroundDownloads = audiobookBackgroundDownloads,
                    ebookBackgroundDownloads = ebookBackgroundDownloads,
                ),
        )

    return ViewModelProviders(
        library = libraryViewModel,
        reader = readerViewModel,
        highlights = highlightsViewModel,
        statistics = statisticsViewModel,
        auth = authViewModel,
        home = homeViewModel,
        debug = debugViewModel,
        discover = discoverViewModel,
    )
}

/**
 * Resolves the route-scoped [DiscoverSectionViewModel].
 *
 * Section VMs are scoped to the navigation back-stack entry and depend on the
 * route's `sectionTitle`/`sort`/`sourceId` arguments, so they cannot live in the
 * host-scoped [rememberNavHostViewModels] holder. Resolution still stays
 * single-sourced in this file — [com.nexo.presentation.navigation.feature.discoverGraph]
 * never calls `viewModel()` itself (enforced by NoInlineViewModelResolutionTest).
 */
@Composable
internal fun rememberDiscoverSectionViewModel(
    catalogProvider: CatalogProvider,
    sectionTitle: String,
    sort: CatalogFeaturedSort?,
    sourceId: String?,
    term: String = "",
    topicTerm: String? = null,
    downloadAndImportBookUseCase: DownloadAndImportBookUseCase?,
    activeUser: ActiveUserProvider,
    initialLanguage: DiscoverLanguageFilter = DiscoverLanguageFilter.ALL,
    audiobookDownloader: AudiobookDownloader? = null,
    libraryRepository: LibraryRepository? = null,
): DiscoverSectionViewModel {
    val application = LocalContext.current.applicationContext as Application
    val audiobookBackgroundDownloads = remember(application) { WorkManagerAudiobookDownloadManager(application) }
    val ebookBackgroundDownloads =
        remember(application) {
            runCatching {
                EntryPointAccessors
                    .fromApplication(application, EbookDownloadEntryPoint::class.java)
                    .ebookBackgroundDownloader()
            }.getOrNull()
        }
    return viewModel(
        factory =
            DiscoverSectionViewModelFactory(
                catalogProvider = catalogProvider,
                sectionTitle = sectionTitle,
                sort = sort,
                sourceId = sourceId,
                term = term,
                topicTerm = topicTerm,
                downloadAndImportBookUseCase = downloadAndImportBookUseCase,
                activeUser = activeUser,
                initialLanguage = initialLanguage,
                audiobookDownloader = audiobookDownloader,
                libraryRepository = libraryRepository,
                audiobookBackgroundDownloads = audiobookBackgroundDownloads,
                ebookBackgroundDownloads = ebookBackgroundDownloads,
            ),
    )
}

/**
 * Resolves the route-scoped [BookDetailViewModel] for one `bookId`.
 *
 * Book-detail VMs depend on the route's `bookId` plus the app-scoped library
 * repository, so they cannot live in the host-scoped [rememberNavHostViewModels]
 * holder. Resolution still stays single-sourced in this file —
 * [com.nexo.presentation.navigation.feature.bookDetailGraph] resolves here
 * and passes the instance in; it never calls `viewModel()` itself.
 */
@Composable
internal fun rememberBookDetailViewModel(
    bookId: String,
    libraryRepository: LibraryRepository,
    collectionRepository: CollectionRepository,
    activeUser: ActiveUserProvider,
    bookCoverEnricher: BookCoverEnricher? = null,
): BookDetailViewModel =
    viewModel(
        factory = BookDetailViewModel.Factory(bookId, libraryRepository, collectionRepository, activeUser, bookCoverEnricher),
    )

/**
 * Resolves the route-scoped [EditBookMetadataViewModel] for one `bookId`.
 *
 * The factory needs the route's `onSaved` callback and the two already-resolved
 * snackbar strings, so the route cannot create it from the host holder. The
 * settings/book-detail graph resolves here and passes the instance in.
 */
@Composable
internal fun rememberEditBookMetadataViewModel(
    bookId: String,
    libraryRepository: LibraryRepository,
    activeUser: ActiveUserProvider,
    coverStorage: CoverStorage,
    bookCoverEnricher: BookCoverEnricher? = null,
    onSaved: () -> Unit,
): EditBookMetadataViewModel {
    // Resolved with stringResource, not context.getString: reading a resource
    // through LocalContext.current inside a composable trips the Compose lint
    // rule LocalContextGetResourceValueCall.
    val savedMessage = stringResource(R.string.library_snackbar_metadata_saved)
    val saveFailedMessage = stringResource(R.string.edit_metadata_save_failed)
    val refreshNoneMessage = stringResource(R.string.edit_metadata_refresh_none)
    val refreshFailedMessage = stringResource(R.string.edit_metadata_refresh_failed)
    val coverUpdatedMessage = stringResource(R.string.edit_metadata_cover_updated)
    val coverNotFoundMessage = stringResource(R.string.edit_metadata_cover_not_found)
    val coverLookupFailedMessage = stringResource(R.string.edit_metadata_cover_lookup_failed)
    return viewModel(
        factory =
            EditBookMetadataViewModel.Factory(
                bookId = bookId,
                libraryRepository = libraryRepository,
                activeUser = activeUser,
                coverStorage = coverStorage,
                savedMessage = savedMessage,
                saveFailedMessage = saveFailedMessage,
                refreshNoneMessage = refreshNoneMessage,
                refreshFailedMessage = refreshFailedMessage,
                coverUpdatedMessage = coverUpdatedMessage,
                coverNotFoundMessage = coverNotFoundMessage,
                coverLookupFailedMessage = coverLookupFailedMessage,
                bookCoverEnricher = bookCoverEnricher,
                onSaved = onSaved,
            ),
    )
}

/**
 * Resolves the debug-only [PerformanceViewModel] for the settings sub-page.
 *
 * Created inside the nested settings NavHost destination, so it stays scoped to
 * the performance back-stack entry. Resolution stays single-sourced here; the
 * settings screen passes the instance in.
 */
@Composable
internal fun rememberPerformanceViewModel(): PerformanceViewModel {
    val context = LocalContext.current
    return viewModel(
        factory =
            PerformanceViewModel.Factory(
                context.applicationContext as android.app.Application,
            ),
    )
}

/**
 * Resolves the [AddonSettingsViewModel] for the addon-management route.
 *
 * The registry-backed factory also needs the route's error channel, so the
 * caller passes `onError` in; the route keeps owning the snackbar/error state.
 * Resolution stays single-sourced here — the route never calls `viewModel()`.
 */
@Composable
internal fun rememberAddonSettingsViewModel(
    registry: AddonRegistryLike,
    onError: (String) -> Unit,
    hasConsent: (String) -> Boolean,
    onConsentChange: (String, Boolean) -> Unit,
    hasLibraryMetaConsent: (String) -> Boolean,
    onLibraryMetaConsentChange: (String, Boolean) -> Unit,
    allowLocalNetwork: () -> Boolean = { false },
    onAllowLocalNetworkChange: (Boolean) -> Unit = {},
    openUrl: (String) -> Unit = {},
): AddonSettingsViewModel =
    viewModel(
        factory =
            AddonSettingsViewModelFactory(
                registry = registry,
                onError = onError,
                hasConsent = hasConsent,
                onConsentChange = onConsentChange,
                hasLibraryMetaConsent = hasLibraryMetaConsent,
                onLibraryMetaConsentChange = onLibraryMetaConsentChange,
                allowLocalNetwork = allowLocalNetwork,
                onAllowLocalNetworkChange = onAllowLocalNetworkChange,
                openUrl = openUrl,
            ),
    )

/**
 * Resolves the Settings-screen [DictionaryViewModel].
 *
 * Repository-backed and screen-scoped, so it is `remember`ed on the repository
 * key inside the settings screen — exactly as the inline `remember {}` did
 * before S14. The nullable repository keeps the nullable-ViewModel contract:
 * a null repository resolves to a null ViewModel and the dictionary route stays
 * unrendered.
 */
@Composable
internal fun rememberDictionaryViewModel(
    dictionaryRepository: DictionaryRepository?,
    activeUser: ActiveUserProvider,
    definitionRepository: DefinitionRepository? = null,
    translationRepository: TranslationRepository? = null,
    definitionPreferences: DefinitionPreferences? = null,
    translationPreferences: TranslationPreferences? = null,
    dictionaryImageSearchRepository: DictionaryImageSearchRepository? = null,
    notificationStore: NotificationStore? = null,
    libraryRepository: LibraryRepository? = null,
): DictionaryViewModel? {
    val appContext = LocalContext.current.applicationContext
    val stringResolver = remember(appContext) { AndroidStringResolver(appContext) }
    return remember(
        dictionaryRepository,
        stringResolver,
        definitionRepository,
        translationRepository,
        definitionPreferences,
        translationPreferences,
        dictionaryImageSearchRepository,
        notificationStore,
        libraryRepository,
    ) {
        dictionaryRepository?.let {
            DictionaryViewModel(
                dictionaryRepository = it,
                activeUser = activeUser,
                stringResolver = stringResolver,
                nowMillis = System::currentTimeMillis,
                zone = { java.time.ZoneId.systemDefault() },
                definitionRepository = definitionRepository,
                translationRepository = translationRepository,
                imageSearchRepository = dictionaryImageSearchRepository,
                onDailyReviewNudge =
                    notificationStore?.let { store ->
                        { dueCount, todayIso ->
                            store.emit(
                                NotifyDraft(
                                    source = NotificationSource.GOAL,
                                    severity = Severity.INFO,
                                    i18nKey = "notifications.reminder.vocabulary",
                                    i18nParams = mapOf("p1" to dueCount.toString()),
                                    target = NotificationTarget.Route(NotificationRouteTarget.SETTINGS),
                                    dedupKey = "vocabulary-review-nudge:$todayIso",
                                    category = Category.NUDGE,
                                    interruption = Interruption.IN_APP,
                                ),
                            )
                        }
                    },
                resolveBookSourceLanguage =
                    translationPreferences?.let { prefs ->
                        { bookId -> prefs.bookSource(bookId) }
                    },
                resolveBookMetadataLanguage =
                    libraryRepository?.let { lib ->
                        { bookId ->
                            val uid = activeUser.currentUserId()
                            if (uid.isNullOrBlank()) null else lib.getBookById(bookId, uid)?.language
                        }
                    },
                defaultDefinitionLanguage = {
                    definitionPreferences?.resolve(DefinitionPreferences.appLocaleLanguage())
                        ?: DefinitionPreferences.appLocaleLanguage().ifBlank { DefinitionPreferences.DEFAULT_LANGUAGE }
                },
                defaultTranslationSourceLanguage = {
                    translationPreferences?.load()?.sourceLanguage
                },
                defaultTranslationTargetLanguage = {
                    translationPreferences?.load()?.targetLanguage
                        ?: java.util.Locale
                            .getDefault()
                            .language
                            .ifBlank { "es" }
                },
            )
        }
    }
}

/**
 * Resolves the Settings-screen [StorageViewModel].
 *
 * Screen-scoped and repository-backed: `remember`ed on the three repository
 * keys, and only built once all three are present — the same nullability
 * contract the inline `remember {}` had before S14.
 */
@Composable
internal fun rememberStorageViewModel(
    storageRepository: StorageRepository?,
    cacheRepository: CacheRepository?,
    libraryRepository: LibraryRepository?,
    activeUser: ActiveUserProvider,
): StorageViewModel? =
    remember(storageRepository, cacheRepository, libraryRepository) {
        if (storageRepository != null && cacheRepository != null && libraryRepository != null) {
            StorageViewModel(storageRepository, cacheRepository, libraryRepository, activeUser, Dispatchers.Main)
        } else {
            null
        }
    }

/**
 * Resolves the app-update self-check [UpdateViewModel] (SDD app-auto-update).
 *
 * App-scoped and container-backed: `remember`ed on the container key, exactly
 * like the inline pattern before S14, so startup check (root host) and the
 * About manual row share one instance. A disabled feed URL still resolves —
 * the ViewModel reports version-display-only and never checks.
 */
@Composable
internal fun rememberUpdateViewModel(
    checkForUpdatesUseCase: CheckForUpdatesUseCase,
    updatePrefs: UpdatePrefs,
    updateNetworkGate: UpdateNetworkGate,
    updateDownloader: UpdateDownloader,
    updateDownloadCoordinator: UpdateDownloadCoordinator,
    updateSettings: UpdateSettingsStore,
): UpdateViewModel =
    remember(checkForUpdatesUseCase, updatePrefs, updateNetworkGate, updateDownloader, updateDownloadCoordinator, updateSettings) {
        UpdateViewModel(
            checkForUpdatesUseCase,
            updatePrefs,
            updateNetworkGate,
            updateDownloader,
            updateDownloadCoordinator,
            updateSettings,
            com.nexo.BuildConfig.VERSION_CODE,
            Dispatchers.Main,
            { System.currentTimeMillis() },
        )
    }

/**
 * Resolves the devices sub-page [SettingsDevicesViewModel] for one `userId`.
 *
 * `remember`ed on the user id inside the `SettingsDevices` destination, so it
 * is re-created only when the signed-in user changes — the same lifetime the
 * inline `remember {}` had before S14.
 */
@Composable
internal fun rememberSettingsDevicesViewModel(userId: String?): SettingsDevicesViewModel? {
    val context = LocalContext.current
    return remember(userId) {
        userId?.let { id ->
            SettingsDevicesViewModel(
                application = context.applicationContext as Application,
                userId = id,
            )
        }
    }
}

/**
 * Resolves the Settings → Sync [SyncStatusViewModel], scoped to that
 * destination's back-stack entry so each visit reads the stores afresh.
 */
@Composable
internal fun rememberSyncStatusViewModel(): SyncStatusViewModel = hiltViewModel()

/** Resolves the Library header's connection/sync chip [SyncChipViewModel]. */
@Composable
internal fun rememberSyncChipViewModel(): SyncChipViewModel = hiltViewModel()

/** Resolves the Library's collections [CollectionsViewModel]. */
@Composable
internal fun rememberCollectionsViewModel(): CollectionsViewModel = hiltViewModel()
