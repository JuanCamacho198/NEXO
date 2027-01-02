package com.nexo.presentation.viewmodel

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nexo.data.audiobook.AudiobookDownloadProgress
import com.nexo.data.audiobook.AudiobookDownloadState
import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.data.download.EbookBackgroundDownloader
import com.nexo.data.remote.catalog.BUILTIN_DOAB_OAPEN
import com.nexo.data.remote.catalog.BUILTIN_GUTENBERG_OPDS
import com.nexo.data.remote.catalog.BUILTIN_GUTENDEX
import com.nexo.data.remote.catalog.BUILTIN_INTERNET_ARCHIVE
import com.nexo.data.remote.catalog.BUILTIN_INTERNET_ARCHIVE_EBOOKS
import com.nexo.data.remote.catalog.BUILTIN_LIBRIVOX
import com.nexo.data.remote.catalog.BUILTIN_STANDARD_EBOOKS
import com.nexo.data.remote.catalog.BUILTIN_WIKISOURCE
import com.nexo.data.remote.catalog.CatalogFeaturedSort
import com.nexo.data.remote.catalog.CatalogProvider
import com.nexo.data.remote.catalog.CatalogRailLog
import com.nexo.data.remote.catalog.CatalogSourceInfo
import com.nexo.data.remote.catalog.CatalogSourceKind
import com.nexo.data.remote.catalog.CatalogSources
import com.nexo.data.remote.catalog.PROVIDER_LABEL_INTERNET_ARCHIVE
import com.nexo.data.remote.catalog.PagedResult
import com.nexo.data.remote.catalog.addonSource
import com.nexo.debug.DebugLog
import com.nexo.debug.SentryMetrics
import com.nexo.domain.access.LegalAccess
import com.nexo.domain.access.resolveAccess
import com.nexo.domain.connectivity.AlwaysOnlineConnectivityObserver
import com.nexo.domain.connectivity.ConnectivityObserver
import com.nexo.domain.discover.DiscoverDetailStatus
import com.nexo.domain.discover.DiscoverFilters
import com.nexo.domain.discover.DiscoverFormatFilter
import com.nexo.domain.discover.DiscoverLanguageFilter
import com.nexo.domain.discover.DiscoverMediaTypeFilter
import com.nexo.domain.discover.DiscoverRailGroup
import com.nexo.domain.discover.DiscoverRailState
import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.discover.DiscoverSourceFilter
import com.nexo.domain.discover.DiscoverStatus
import com.nexo.domain.discover.TOPIC_ROTATION
import com.nexo.domain.discover.TopicEntry
import com.nexo.domain.discover.applyClientFilters
import com.nexo.domain.discover.audiobookGenreFor
import com.nexo.domain.discover.composeVisibleRails
import com.nexo.domain.discover.deduplicateCatalogBooksByTitle
import com.nexo.domain.discover.entriesFor
import com.nexo.domain.discover.rankRailBooksForUser
import com.nexo.domain.model.Book
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogDownloadOption
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.isAudiobook
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.usecase.DownloadAndImportBookUseCase
import com.nexo.domain.usecase.DownloadImportState
import com.nexo.feature.discover.R
import com.nexo.presentation.feature.audiobook.AudiobookBackgroundDownloadManager
import com.nexo.presentation.feature.discover.AccessResolverState
import com.nexo.presentation.feature.discover.AddonReadState
import com.nexo.presentation.feature.discover.mapAccessState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.util.Locale

/** One quick-access genre chip shown above the IDLE Discover rails. */
data class DiscoverGenreChip(
    val term: String,
    @StringRes val titleRes: Int,
)

/** Immutable UI state exposed by [DiscoverViewModel]. */
data class DiscoverUiState(
    val query: String = "",
    val status: DiscoverStatus = DiscoverStatus.IDLE,
    val books: List<CatalogBook> = emptyList(),
    val totalCount: Int = 0,
    val nextPage: Int? = null,
    val activePage: Int = 0,
    val errorCode: CatalogErrorCode? = null,
    val detail: CatalogBook? = null,
    val detailStatus: DiscoverDetailStatus = DiscoverDetailStatus.CLOSED,
    /**
     * U5 "Dónde leerlo" access state for the open detail book, mapped via
     * [mapAccessState]: loading/skeleton while the detail fetch is in
     * flight, then loaded/empty/error/offline/consent-gated.
     */
    val accessState: AccessResolverState = AccessResolverState.Loading,
    /**
     * U5 addon-resolved items sheet for the open detail book. [Hidden] by
     * default; [openAddonRead] drives Resolving → Loaded/Empty/Error or the
     * [AddonReadState.ConsentRequired] gate.
     */
    val addonRead: AddonReadState = AddonReadState.Hidden,
    /** Display name of the addon owning [addonRead] (manifest name). */
    val addonReadName: String = "",
    /**
     * IDLE rails, in design order: the day's two author shelves, the Gutendex
     * popular shelf and the Standard Ebooks shelf, followed by any per-addon
     * rails. Empty while a search flow owns the screen; each rail independently
     * resolves to Hidden so a failed rail never renders a placeholder section.
     */
    val rails: List<DiscoverRailState> = emptyList(),
    /**
     * Sources whose rails ALL failed. Non-empty only once the rail set settled
     * as errors — never while a rail is still [DiscoverRailState.Loading] — so
     * the grouped notice can never appear over a shelf that may still land.
     */
    val failedRailGroups: List<DiscoverRailGroup> = emptyList(),
    /**
     * Groups whose notice the reader dismissed, for this session only. A
     * permanently rate-limited source therefore never becomes permanent noise,
     * while a fresh failure of another group still speaks up.
     */
    val dismissedRailGroups: Set<DiscoverRailGroup> = emptySet(),
    /** Mirrors [ConnectivityObserver.isOnline]; drives the pre-emptive OFFLINE state. */
    val isOnline: Boolean = true,
    /** True while a page fetch is in flight; drives the spinner in the search field. */
    val isSearching: Boolean = false,
    /** Download → import lifecycle for the detail book currently on screen. */
    val download: DownloadImportState = DownloadImportState.Idle,
    /** Multi-track offline download lifecycle for an audiobook detail. */
    val audiobookDownload: AudiobookDownloadState = AudiobookDownloadState.Idle,
    /** Library book already owning the open audiobook, when known. */
    val ownedAudiobook: Book? = null,
    /** Sources available for the filter chips, in provider order. */
    val sources: List<CatalogSourceInfo> = emptyList(),
    /** Active source filter; [DiscoverSourceFilter.AllSources] is the default. */
    val sourceFilter: DiscoverSourceFilter = DiscoverSourceFilter.AllSources,
    /** Active language, downloadable-only, format, and sort filters. */
    val filters: DiscoverFilters = DiscoverFilters(),
    /** addonId → display name, resolved from [sources] via the injected lookup. */
    val attributionNames: Map<String, String> = emptyMap(),
    /** Manual rotation offset applied on top of the daily topic window via [DiscoverViewModel.rotateTopics]. */
    val topicRotationOffset: Int = 0,
    /** Curated quick-access genre chips shown above the IDLE rails. */
    val quickGenres: List<DiscoverGenreChip> = DiscoverViewModel.QUICK_TOPIC_GENRES,
) {
    /** Topic terms currently loaded in the IDLE rails, used to highlight active genre chips. */
    val activeTopicTerms: Set<String>
        get() =
            rails
                .filterIsInstance<DiscoverRailState.Loaded>()
                .mapNotNull { it.topicTerm }
                .toSet()

    /** Total number of active filters including [sourceFilter]. */
    val activeFilterCount: Int
        get() = filters.activeCount + if (sourceFilter is DiscoverSourceFilter.Source) 1 else 0

    /**
     * Active filters owned by the collapsible filter bar (excludes the primary
     * top media-type pills so switching between All / Books / Audiobooks does
     * not badge or auto-expand the Filters panel).
     */
    val panelFilterCount: Int
        get() {
            var count = 0
            if (filters.language != DiscoverLanguageFilter.ALL) count++
            if (sourceFilter is DiscoverSourceFilter.Source) count++
            if (filters.downloadableOnly) count++
            if (filters.mediaType != DiscoverMediaTypeFilter.AUDIOBOOKS &&
                filters.format != DiscoverFormatFilter.ALL
            ) {
                count++
            }
            if (status != DiscoverStatus.IDLE && filters.sort != DiscoverSortOrder.RELEVANCE) {
                count++
            }
            return count
        }

    /** True when any filter (language, source, downloadableOnly, format, or sort) is active. */
    val hasActiveFilters: Boolean
        get() = activeFilterCount > 0

    /** [books] narrowed in memory by [sourceFilter] and client-side [filters] (downloadableOnly, format). */
    val visibleBooks: List<CatalogBook>
        get() {
            val bySource =
                when (val filter = sourceFilter) {
                    DiscoverSourceFilter.AllSources -> books
                    is DiscoverSourceFilter.Source ->
                        books.filter { matchesDiscoverSourceFilter(it.provider, filter.sourceId) }
                }
            return bySource.applyClientFilters(filters)
        }

    /**
     * IDLE rails narrowed in memory by [sourceFilter] and client-side [filters],
     * then capped to at most 5 balanced book rails and interleaved with up to 4
     * audiobook rails according to [DiscoverFilters.mediaType].
     */
    val visibleRails: List<DiscoverRailState>
        get() {
            val sourceId = (sourceFilter as? DiscoverSourceFilter.Source)?.sourceId
            val narrowed = narrowedRails(sourceId)
            return composeVisibleRails(
                rails = narrowed,
                mediaType = filters.mediaType,
                gutendexSourceId = BUILTIN_GUTENDEX,
                applyBookCap = sourceId == null,
            )
        }

    private fun narrowedRails(sourceId: String?): List<DiscoverRailState> {
        val hasClientFilters =
            filters.downloadableOnly ||
                filters.format != DiscoverFormatFilter.ALL ||
                filters.mediaType != DiscoverMediaTypeFilter.ALL
        if (sourceId == null && !hasClientFilters) return rails
        return rails.map { rail -> rail.narrowTo(sourceId, filters) }
    }

    /**
     * True only while NO rail has loaded yet and at least one rail is still
     * [DiscoverRailState.Loading]. Drives the single generic initial loader so
     * slow or failing shelves never flash a skeleton and disappear.
     */
    val isInitialRailsLoading: Boolean
        get() = rails.none { it is DiscoverRailState.Loaded } && rails.any { it is DiscoverRailState.Loading }

    /**
     * True only when at least one rail is configured and EVERY rail settled in
     * [DiscoverRailState.Error] (0 Loaded, 0 Loading). Partial failures stay
     * silent; only total failure surfaces the single discrete retry state.
     */
    val allRailsFailed: Boolean
        get() = rails.isNotEmpty() && rails.all { it is DiscoverRailState.Error }

    /**
     * Rail groups whose single notice the IDLE body renders below the shelves.
     * Undismissed groups only, and only for failures the current source filter
     * still lets through: a filter that hides every rail of a group must not
     * leave a notice about shelves the reader cannot see.
     */
    val visibleRailGroupNotices: List<DiscoverRailGroup>
        get() {
            // Only a group whose notice was dismissed is filtered below. An empty
            // `failedRailGroups` is already an empty result; an empty dismissal
            // set must NOT short-circuit, or no notice could ever appear.
            if (failedRailGroups.isEmpty()) return emptyList()
            val filter = sourceFilter
            val narrowed = narrowedRails((filter as? DiscoverSourceFilter.Source)?.sourceId)
            return failedRailGroups.filter { group ->
                if (group in dismissedRailGroups) return@filter false
                if (filter !is DiscoverSourceFilter.Source) return@filter true
                groupMatches(narrowed, filter.sourceId)
            }
        }
}

/**
 * Unifies the separate Internet Archive audio and ebook sources into one
 * user-facing `"Internet Archive"` entry in the Discover source filter.
 */
internal fun unifyDiscoverSources(sources: List<CatalogSourceInfo>): List<CatalogSourceInfo> {
    var addedInternetArchive = false
    val result = ArrayList<CatalogSourceInfo>(sources.size)
    for (source in sources) {
        if (source.sourceId == BUILTIN_INTERNET_ARCHIVE || source.sourceId == BUILTIN_INTERNET_ARCHIVE_EBOOKS) {
            if (!addedInternetArchive) {
                addedInternetArchive = true
                result.add(
                    CatalogSourceInfo(
                        sourceId = BUILTIN_INTERNET_ARCHIVE,
                        name = PROVIDER_LABEL_INTERNET_ARCHIVE,
                        kind = CatalogSourceKind.BUILTIN,
                    ),
                )
            }
        } else {
            result.add(source)
        }
    }
    return result
}

/**
 * Matches a book/rail [providerId] against a Discover [filterSourceId], treating
 * the unified `"Internet Archive"` filter as matching both IA audio and IA eBooks.
 */
internal fun matchesDiscoverSourceFilter(
    providerId: String,
    filterSourceId: String,
): Boolean =
    if (filterSourceId == BUILTIN_INTERNET_ARCHIVE || filterSourceId == BUILTIN_INTERNET_ARCHIVE_EBOOKS) {
        providerId == BUILTIN_INTERNET_ARCHIVE || providerId == BUILTIN_INTERNET_ARCHIVE_EBOOKS
    } else {
        providerId == filterSourceId
    }

/**
 * Strict language match used by language-scoped audiobook rails (such as
 * "Audiolibros en tu idioma"): unlike lenient addon matching, books with no
 * declared language or a different language are rejected.
 */
internal fun CatalogBook.matchesStrictLanguage(languageCode: String?): Boolean {
    val filter = DiscoverLanguageFilter.fromCode(languageCode)
    if (filter == DiscoverLanguageFilter.ALL) return true
    if (languages.isEmpty()) return false
    return languages.any { raw ->
        val normalized =
            raw
                .trim()
                .lowercase()
                .substringBefore('-')
                .substringBefore('_')
        normalized == filter.iso639_1 || normalized == filter.iso639_2
    }
}

/** Rails carry no source/client filter of their own, so narrowing is a presentation concern. */
private fun DiscoverRailState.narrowTo(
    sourceId: String?,
    filters: DiscoverFilters,
): DiscoverRailState =
    if (this !is DiscoverRailState.Loaded) {
        this
    } else {
        val bySource = if (sourceId != null) books.filter { matchesDiscoverSourceFilter(it.provider, sourceId) } else books
        val matching = bySource.applyClientFilters(filters)
        if (matching.isEmpty()) DiscoverRailState.Hidden else copy(books = matching)
    }

/**
 * True when [filtered] (a source-narrowed rail list) still carries a rail from
 * [sourceId]. A failed rail narrows to itself, so the notice survives a filter
 * that has nothing to show for it; a Loaded rail must actually keep a book.
 */
private fun groupMatches(
    filtered: List<DiscoverRailState>,
    sourceId: String,
): Boolean =
    filtered.any { rail ->
        when (rail) {
            is DiscoverRailState.Loaded ->
                rail.books.isNotEmpty() &&
                    rail.sourceId?.let { matchesDiscoverSourceFilter(it, sourceId) } == true
            is DiscoverRailState.Error -> matchesDiscoverSourceFilter(rail.sourceId, sourceId)
            DiscoverRailState.Hidden, DiscoverRailState.Loading -> false
        }
    }

class DiscoverViewModel(
    private val catalogProvider: CatalogProvider,
    private val connectivityObserver: ConnectivityObserver = AlwaysOnlineConnectivityObserver,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MS,
    private val downloadAndImportBookUseCase: DownloadAndImportBookUseCase? = null,
    /**
     * Active account id source. Defaults to a standalone provider so tests and
     * non-wired callers compile; production passes the app-scoped instance.
     */
    private val activeUser: ActiveUserProvider = ActiveUserProvider(),
    /**
     * addonId → display name used to resolve source attribution. Injectable so
     * tests can pin attribution without a live registry; production leaves it
     * at the fail-closed default and relies on the addon source's own name.
     */
    private val addonNames: (String) -> String? = { null },
    /**
     * Registers a registry-mutation observer; called once from init so an
     * install/enable/disable/uninstall refreshes the source set (and therefore
     * the filter chips and addon rails). Null means "registry not observed".
     */
    private val registerAddonChangeListener: (((Int) -> Unit) -> Unit)? = null,
    /**
     * U5: per-addon disclosure-consent lookup for the access section's
     * consent gate. Production wires the registry's durable store; the
     * default (all-consented) keeps unit tests focused on the mapping.
     */
    private val addonConsent: (String) -> Boolean = { true },
    /**
     * U5: persists a disclosure-consent decision. Production wires the
     * registry's durable store (record/revoke); defaults no-op for tests.
     */
    private val onAddonConsentChange: (addonId: String, granted: Boolean) -> Unit = { _, _ -> },
    /**
     * U5: resolves an addon book to its provider items. Production builds
     * an ephemeral provider over the installed manifest; null (tests, or
     * uninstalled addon) resolves to [AddonReadState.Empty].
     */
    private val addonResolve: (suspend (addonId: String, book: CatalogBook) -> LegalAccess)? = null,
    /**
     * Checks that a featured shelf's covers really load, so a shelf only shows
     * books with a cover. Production passes [CoilRailCoverProbe]; null keeps
     * every book, which is what the tests that are not about covers rely on.
     */
    private val railCoverProbe: RailCoverProbe? = null,
    /** Initial persisted language preference; defaults to [DiscoverLanguageFilter.ALL]. */
    private val initialLanguage: DiscoverLanguageFilter = DiscoverLanguageFilter.ALL,
    /** Persists a language filter selection across sessions. */
    private val onLanguagePreferenceChange: (DiscoverLanguageFilter) -> Unit = {},
    /** Multi-track offline audiobook downloader; null disables the audiobook CTA. */
    private val audiobookDownloader: AudiobookDownloader? = null,
    /** Library lookup used to detect an already-downloaded audiobook. */
    private val libraryRepository: LibraryRepository? = null,
    /** WorkManager-backed background audiobook downloads; null keeps in-process downloads for tests. */
    private val audiobookBackgroundDownloads: AudiobookBackgroundDownloadManager? = null,
    /** App-scoped background ebook downloads; null keeps in-process downloads for tests. */
    private val ebookBackgroundDownloads: EbookBackgroundDownloader? = null,
) : ViewModel() {
    private val initialOnline = connectivityObserver.current()

    private val _uiState =
        MutableStateFlow(
            DiscoverUiState(
                status = if (initialOnline) DiscoverStatus.IDLE else DiscoverStatus.OFFLINE,
                isOnline = initialOnline,
                filters = DiscoverFilters(language = initialLanguage),
            ),
        )
    val uiState: StateFlow<DiscoverUiState> = _uiState.asStateFlow()

    private var lastAttemptedPage = 0
    private var searchJob: Job? = null
    private var debounceJob: Job? = null
    private var railsJob: Job? = null
    private var downloadJob: Job? = null
    private var downloadingBookId: String? = null
    private var audiobookDownloadJob: Job? = null
    private var audiobookDownloadingBookId: String? = null
    private var pendingAddonDownloadAccess: LegalAccess? = null
    private val ownedSourceIds = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Monotonic token identifying the newest search. A cancelled job compares
     * its captured token against this value before touching `isSearching`, so
     * a superseded job can never clear the flag of the job that replaced it.
     */
    private var activeSearchId = 0

    init {
        viewModelScope.launch(mainDispatcher) {
            connectivityObserver.isOnline.collect { online ->
                val wasOnline = _uiState.value.isOnline
                _uiState.update { it.copy(isOnline = online) }
                when {
                    !online -> onConnectivityLost()
                    !wasOnline -> onConnectivityRestored()
                }
            }
        }
        refreshSources()
        observeOwnedLibraryIds()
        registerAddonChangeListener?.invoke {
            refreshSources()
            refreshRails()
        }
        refreshRails()
    }

    /**
     * Rotates the active pair of daily topic rails immediately and reloads the
     * IDLE shelves so the reader can browse a fresh set of genres on demand.
     */
    fun rotateTopics() {
        _uiState.update { it.copy(topicRotationOffset = it.topicRotationOffset + 1) }
        if (_uiState.value.status == DiscoverStatus.IDLE) {
            refreshRails()
        }
    }

    /**
     * Builds a topic rail scope for one quick genre chip so the screen can open
     * the existing section flow (`onOpenSection`) without duplicating navigation
     * or paging logic. Returns `null` for terms outside [TOPIC_ROTATION].
     */
    fun openTopicGenre(
        term: String,
        @StringRes titleRes: Int,
    ): DiscoverRailState.Loaded? {
        val normalized = term.trim().lowercase()
        if (normalized !in TOPIC_ROTATION_TERMS) return null
        return DiscoverRailState.Loaded(
            sectionTitleRes = titleRes,
            sort = null,
            sourceId = BUILTIN_GUTENDEX,
            books = emptyList(),
            totalCount = 0,
            topicTerm = normalized,
        )
    }

    private fun observeOwnedLibraryIds() {
        val repository = libraryRepository ?: return
        viewModelScope.launch(mainDispatcher) {
            activeUser.userId.collectLatest { userId ->
                if (userId.isNullOrBlank()) {
                    updateOwnedSourceIds(emptySet())
                    return@collectLatest
                }
                try {
                    repository.observeLibrary(userId).collect { books ->
                        val ids =
                            books
                                .mapNotNull { it.sourceItemId?.takeIf(String::isNotBlank) }
                                .toSet()
                        updateOwnedSourceIds(ids)
                    }
                } catch (err: CancellationException) {
                    throw err
                } catch (_: Throwable) {
                    updateOwnedSourceIds(emptySet())
                }
            }
        }
    }

    private fun updateOwnedSourceIds(ids: Set<String>) {
        if (ownedSourceIds.value == ids) return
        ownedSourceIds.value = ids
        val preferredLang = effectivePreferredLanguage()
        _uiState.update { state ->
            if (state.rails.none { it is DiscoverRailState.Loaded }) return@update state
            state.copy(
                rails =
                    state.rails.map { rail ->
                        if (rail is DiscoverRailState.Loaded) {
                            rail.copy(books = rankRailBooksForUser(rail.books, preferredLang, ids))
                        } else {
                            rail
                        }
                    },
            )
        }
    }

    private fun effectivePreferredLanguage(): String? =
        _uiState.value.filters.language.iso639_1
            ?: Locale.getDefault().language.takeIf { it.isNotBlank() }

    fun onQueryChange(query: String) {
        _uiState.update { it.copy(query = query) }
        debounceJob?.cancel()
        if (query.isBlank()) {
            cancelInFlightSearch()
            resetToIdle()
            return
        }
        // A new query supersedes any in-flight search: cancel it so stale
        // results can never render, then schedule the debounced latest search.
        cancelInFlightSearch()
        debounceJob =
            viewModelScope.launch(mainDispatcher) {
                delay(debounceMillis)
                beginSearch(page = 1, append = false)
            }
    }

    /** Immediate search (IME action, trending/suggestion chip, or retry). */
    fun searchFirstPage() {
        debounceJob?.cancel()
        if (_uiState.value.query.isBlank()) {
            cancelInFlightSearch()
            resetToIdle()
            return
        }
        beginSearch(page = 1, append = false)
    }

    fun loadNextPage() {
        val state = _uiState.value
        val page = state.nextPage ?: return
        if (state.status == DiscoverStatus.LOADING || state.status == DiscoverStatus.LOADING_MORE) {
            return
        }
        beginSearch(page = page, append = true)
    }

    /**
     * Changes the active source filter. While a keyword search is active, re-runs
     * the search scoped to the chosen source via [CatalogProvider.searchSource]
     * (or back to the composite search when returning to [DiscoverSourceFilter.AllSources]).
     */
    fun setSourceFilter(filter: DiscoverSourceFilter) {
        if (_uiState.value.sourceFilter == filter) return
        _uiState.update { it.copy(sourceFilter = filter) }
        if (_uiState.value.query.isNotBlank()) {
            beginSearch(page = 1, append = false)
        }
    }

    /**
     * Changes the active language filter, persists it, and reloads either the
     * active search results or the IDLE home rails so every surface reflects
     * the chosen language.
     */
    fun setLanguageFilter(language: DiscoverLanguageFilter) {
        if (_uiState.value.filters.language == language) return
        onLanguagePreferenceChange(language)
        _uiState.update { it.copy(filters = it.filters.copy(language = language)) }
        if (_uiState.value.query.isNotBlank()) {
            beginSearch(page = 1, append = false)
        } else {
            refreshRails()
        }
    }

    /** Toggles the 1-tap "downloadable only" client-side filter. */
    fun toggleDownloadableOnly() {
        _uiState.update {
            it.copy(filters = it.filters.copy(downloadableOnly = !it.filters.downloadableOnly))
        }
    }

    /** Sets the "downloadable only" client-side filter explicitly. */
    fun setDownloadableOnly(enabled: Boolean) {
        _uiState.update { it.copy(filters = it.filters.copy(downloadableOnly = enabled)) }
    }

    /** Changes the client-side file format filter. */
    fun setFormatFilter(format: DiscoverFormatFilter) {
        _uiState.update { it.copy(filters = it.filters.copy(format = format)) }
    }

    /**
     * Changes the media-type filter (All / Books / Audiobooks). On an idle
     * (blank-query) Discover, switching to audiobooks reloads the rail plan so
     * featured LibriVox / Internet Archive titles populate instead of leaving
     * every book rail narrowed to zero results.
     */
    fun setMediaTypeFilter(mediaType: DiscoverMediaTypeFilter) {
        if (_uiState.value.filters.mediaType == mediaType) return
        _uiState.update {
            val nextFormat =
                if (mediaType == DiscoverMediaTypeFilter.AUDIOBOOKS) {
                    DiscoverFormatFilter.ALL
                } else {
                    it.filters.format
                }
            it.copy(filters = it.filters.copy(mediaType = mediaType, format = nextFormat))
        }
        if (_uiState.value.query.isBlank()) {
            refreshRails()
        }
    }

    /** Changes the search sort order and reloads active search results. */
    fun setSortOrder(sort: DiscoverSortOrder) {
        if (_uiState.value.filters.sort == sort) return
        _uiState.update { it.copy(filters = it.filters.copy(sort = sort)) }
        if (_uiState.value.query.isNotBlank()) {
            beginSearch(page = 1, append = false)
        }
    }

    /** Resets language, source, downloadable-only, format, and sort filters to defaults. */
    fun clearFilters() {
        val current = _uiState.value
        val languageChanged = current.filters.language != DiscoverLanguageFilter.ALL
        val sortChanged = current.filters.sort != DiscoverSortOrder.RELEVANCE
        val mediaTypeChanged = current.filters.mediaType != DiscoverMediaTypeFilter.ALL
        val sourceChanged = current.sourceFilter != DiscoverSourceFilter.AllSources
        if (languageChanged) {
            onLanguagePreferenceChange(DiscoverLanguageFilter.ALL)
        }
        _uiState.update {
            it.copy(
                sourceFilter = DiscoverSourceFilter.AllSources,
                filters = DiscoverFilters(),
            )
        }
        if (current.query.isNotBlank()) {
            if (languageChanged || sortChanged || sourceChanged) {
                beginSearch(page = 1, append = false)
            }
        } else if (languageChanged || mediaTypeChanged) {
            refreshRails()
        }
    }

    /**
     * Opens the detail sheet of one book. The details call only enriches: when it
     * fails for a book already on screen, the sheet shows the card's own data.
     */
    fun openDetail(id: String) {
        val card = knownBook(id)
        // Opening a different book supersedes any download in flight for the
        // previous one; reopening the same book keeps its progress/outcome.
        if (downloadingBookId != id) {
            val hadAddonDownload = _uiState.value.addonRead == AddonReadState.Downloading
            downloadJob?.cancel()
            downloadJob = null
            downloadingBookId = null
            pendingAddonDownloadAccess = null
            audiobookDownloadJob?.cancel()
            audiobookDownloadJob = null
            audiobookDownloadingBookId = null
            _uiState.update {
                it.copy(
                    download = DownloadImportState.Idle,
                    audiobookDownload = AudiobookDownloadState.Idle,
                    ownedAudiobook = null,
                    addonRead = if (hadAddonDownload) AddonReadState.Hidden else it.addonRead,
                    addonReadName = if (hadAddonDownload) "" else it.addonReadName,
                )
            }
        } else if (audiobookDownloadingBookId != id && _uiState.value.detail?.id != id) {
            _uiState.update { it.copy(audiobookDownload = AudiobookDownloadState.Idle, ownedAudiobook = null) }
        }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    detailStatus = DiscoverDetailStatus.LOADING,
                    detail = null,
                    accessState = AccessResolverState.Loading,
                )
            }
            try {
                val detail = catalogProvider.getDetails(id)
                showDetail(detail)
                refreshOwnedAudiobook(detail)
                resumeAudiobookDownloadObservation(detail)
                resumeCatalogDownloadObservation(detail)
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                val code = codeOf(err)
                if (card != null) {
                    DebugLog.info(TAG, "details unavailable ($code) for ${card.provider}: showing card data")
                    showDetail(card)
                    refreshOwnedAudiobook(card)
                    resumeAudiobookDownloadObservation(card)
                    resumeCatalogDownloadObservation(card)
                    return@launch
                }
                _uiState.update {
                    it.copy(
                        detailStatus =
                            if (code == CatalogErrorCode.NOT_FOUND) {
                                DiscoverDetailStatus.NOT_FOUND
                            } else {
                                DiscoverDetailStatus.ERROR
                            },
                        detail = null,
                        accessState =
                            mapAccessState(
                                isOnline = it.isOnline,
                                consentRequiredAddonId = null,
                                hasConsent = true,
                                access = null,
                                failed = true,
                            ),
                    )
                }
            }
        }
    }

    /** The book behind [id] as the screen already holds it: open sheet, results or a shelf. */
    private fun knownBook(id: String): CatalogBook? {
        val state = _uiState.value
        return state.detail?.takeIf { it.id == id }
            ?: state.books.firstOrNull { it.id == id }
            ?: state.rails
                .filterIsInstance<DiscoverRailState.Loaded>()
                .firstNotNullOfOrNull { rail -> rail.books.firstOrNull { it.id == id } }
    }

    private fun showDetail(detail: CatalogBook) {
        val addonId = CatalogSources.addonIdOf(detail.provider)
        _uiState.update {
            it.copy(
                detailStatus = DiscoverDetailStatus.LOADED,
                detail = detail,
                accessState =
                    mapAccessState(
                        isOnline = it.isOnline,
                        consentRequiredAddonId = addonId,
                        hasConsent = addonId?.let(addonConsent) ?: true,
                        access = resolveAccess(detail),
                        failed = false,
                    ),
            )
        }
    }

    private suspend fun refreshOwnedAudiobook(detail: CatalogBook?) {
        if (detail?.isAudiobook() != true) {
            _uiState.update { it.copy(ownedAudiobook = null) }
            return
        }
        val repository = libraryRepository ?: return
        val owned =
            try {
                repository.findOwned(detail.id)
            } catch (err: CancellationException) {
                throw err
            } catch (_: Throwable) {
                null
            }
        if (_uiState.value.detail?.id == detail.id) {
            _uiState.update { it.copy(ownedAudiobook = owned) }
        }
    }

    fun dismissDetail() {
        _uiState.update {
            it.copy(
                detail = null,
                detailStatus = DiscoverDetailStatus.CLOSED,
                accessState = AccessResolverState.Loading,
                addonRead = AddonReadState.Hidden,
                addonReadName = "",
            )
        }
    }

    /**
     * U5: opens the addon items sheet for an addon-sourced detail book.
     *
     * Fail-closed: without disclosure consent no resolve runs (zero I/O)
     * and the sheet prompts for consent; with consent the ephemeral
     * provider resolve runs and maps to Loaded/Empty/Error. A null
     * [addonResolve] (tests) resolves consented books to Empty.
     */
    fun openAddonRead(
        addonId: String,
        addonName: String,
    ) {
        val book = _uiState.value.detail ?: return
        if (book.provider != addonSource(addonId)) return
        pendingAddonReadId = addonId
        _uiState.update { it.copy(addonReadName = addonName) }
        if (!addonConsent(addonId)) {
            _uiState.update { it.copy(addonRead = AddonReadState.ConsentRequired) }
            return
        }
        resolveAddonRead(addonId, book)
    }

    /**
     * U5: hides the addon items sheet (resolve job keeps its outcome).
     *
     * An in-flight addon download keeps running in the background: the job is
     * owned by [viewModelScope] and its terminal state is only written while
     * [addonRead] is still [AddonReadState.Downloading], so dismissing never
     * re-opens the sheet; the imported book still lands in the library.
     */
    fun dismissAddonRead() {
        pendingAddonReadId = null
        _uiState.update { it.copy(addonRead = AddonReadState.Hidden, addonReadName = "") }
    }

    /** U5: retries the pending addon resolve (no-op without a pending id). */
    fun retryAddonRead() {
        val addonId = pendingAddonReadId ?: return
        val book = _uiState.value.detail ?: return
        resolveAddonRead(addonId, book)
    }

    /**
     * U5: records disclosure consent for [addonId] durably, then refreshes
     * both the access section gate and the pending addon resolve.
     */
    fun grantAccessConsent(addonId: String) {
        onAddonConsentChange(addonId, true)
        val book = _uiState.value.detail
        if (book != null) {
            _uiState.update {
                it.copy(
                    accessState =
                        mapAccessState(
                            isOnline = it.isOnline,
                            consentRequiredAddonId = CatalogSources.addonIdOf(book.provider),
                            hasConsent = true,
                            access = resolveAccess(book),
                            failed = false,
                        ),
                )
            }
            if (_uiState.value.addonRead == AddonReadState.ConsentRequired &&
                pendingAddonReadId == addonId
            ) {
                resolveAddonRead(addonId, book)
            }
        }
    }

    /**
     * U5: records consent for the pending addon sheet ([openAddonRead]
     * target) and resolves it. No-op without a pending id.
     */
    fun grantAddonReadConsent() {
        pendingAddonReadId?.let { grantAccessConsent(it) }
    }

    /**
     * U5: "not now" — no consent is recorded; the access section falls back
     * to Empty and a pending addon sheet hides. Nothing is resolved.
     */
    fun denyAccessConsent() {
        pendingAddonReadId = null
        _uiState.update {
            it.copy(
                accessState =
                    if (it.accessState is AccessResolverState.ConsentRequired) {
                        AccessResolverState.Empty
                    } else {
                        it.accessState
                    },
                addonRead = AddonReadState.Hidden,
                addonReadName = "",
            )
        }
    }

    private var pendingAddonReadId: String? = null

    private fun resolveAddonRead(
        addonId: String,
        book: CatalogBook,
    ) {
        val resolve = addonResolve
        if (resolve == null) {
            _uiState.update { it.copy(addonRead = AddonReadState.Empty) }
            return
        }
        viewModelScope.launch(mainDispatcher) {
            _uiState.update { it.copy(addonRead = AddonReadState.Resolving) }
            try {
                val access = resolve(addonId, book)
                _uiState.update {
                    it.copy(
                        addonRead =
                            if (access.options.isEmpty() && !access.canDownloadInApp && !access.hasUnavailableTorrentOptions) {
                                AddonReadState.Empty
                            } else {
                                AddonReadState.Loaded(access)
                            },
                    )
                }
            } catch (err: CancellationException) {
                throw err
            } catch (_: Throwable) {
                _uiState.update { it.copy(addonRead = AddonReadState.Error) }
            }
        }
    }

    /**
     * Starts (or retries) the in-app download → import of the open detail book.
     *
     * The job lives in [viewModelScope]; dismissing the sheet does NOT cancel
     * it — only [cancelDownload] or opening a different book does.
     */
    fun startDownload(selectedOption: CatalogDownloadOption? = null) {
        val background = ebookBackgroundDownloads
        val useCase = downloadAndImportBookUseCase
        if (background == null && useCase == null) {
            DebugLog.warn(TAG, "startDownload ignored: download unavailable")
            return
        }
        val book = _uiState.value.detail
        if (book == null) {
            DebugLog.warn(TAG, "startDownload ignored: no detail open")
            return
        }
        val effectiveUrl = selectedOption?.url?.takeIf { it.isNotBlank() } ?: book.downloadUrl
        if (effectiveUrl.isNullOrBlank()) {
            DebugLog.warn(TAG, "startDownload failed: blank downloadUrl for ${book.id}")
            _uiState.update {
                it.copy(download = DownloadImportState.Failure(CatalogErrorCode.UNAVAILABLE_DOWNLOAD))
            }
            return
        }
        if (background == null && downloadJob?.isActive == true) {
            DebugLog.warn(TAG, "startDownload ignored: download already in flight for ${book.id}")
            return
        }

        downloadingBookId = book.id
        SentryMetrics.count(
            "discover_download_start",
            mapOf("provider" to book.provider),
        )
        // Synchronous Idle → Downloading so the progress UI appears on tap,
        // before the use-case flow emits its first value.
        _uiState.update { it.copy(download = DownloadImportState.Downloading(0L, null)) }
        if (background != null) {
            background.enqueueCatalogDownload(activeUser.requireUserId(), book, selectedOption)
            observeBackgroundCatalogDownload(book)
            return
        }
        downloadJob =
            viewModelScope.launch(mainDispatcher) {
                useCase!!(activeUser.requireUserId(), book, selectedOption).collect { state ->
                    // The synchronous preset above already rendered progress; the
                    // flow's leading Idle would flicker back, so skip it.
                    if (state is DownloadImportState.Idle) return@collect
                    emitDownloadTerminal(state, book.provider)
                    _uiState.update { it.copy(download = state) }
                }
            }
    }

    private fun resumeCatalogDownloadObservation(detail: CatalogBook) {
        if (ebookBackgroundDownloads == null || detail.isAudiobook()) return
        observeBackgroundCatalogDownload(detail)
    }

    private fun observeBackgroundCatalogDownload(book: CatalogBook) {
        val background = ebookBackgroundDownloads ?: return
        downloadJob?.cancel()
        downloadJob =
            viewModelScope.launch(mainDispatcher) {
                background.observeCatalogDownload(book.id).collect { state ->
                    if (state is DownloadImportState.Downloading || state is DownloadImportState.Importing) {
                        downloadingBookId = book.id
                    } else if (downloadingBookId == book.id) {
                        downloadingBookId = null
                    }
                    emitDownloadTerminal(state, book.provider)
                    _uiState.update { current ->
                        if (current.detail?.id != book.id) current else current.copy(download = state)
                    }
                }
            }
    }

    /**
     * U3-2 download funnel: terminal counters only (start fires on launch above).
     * Attributes stay {provider[, code]} from CatalogErrorCode; NEVER book id,
     * title, query, or user id. Duplicate/Idle/Downloading/Importing emit nothing.
     */
    private fun emitDownloadTerminal(
        state: DownloadImportState,
        provider: String,
    ) {
        when (state) {
            is DownloadImportState.Success ->
                SentryMetrics.count("discover_download_complete", mapOf("provider" to provider))
            is DownloadImportState.Failure -> {
                val code = state.error?.name
                DebugLog.warn(TAG, "download failed: code=$code unsupportedFormat=${state.unsupportedFormat} provider=$provider hasAccount=${!activeUser.isAnonymous()}")
                val tags =
                    if (code != null) {
                        mapOf("provider" to provider, "code" to code)
                    } else {
                        mapOf("provider" to provider)
                    }
                SentryMetrics.count("discover_download_fail", tags)
            }
            else -> Unit
        }
    }

    /**
     * Starts (or retries) the in-app download of one downloadable addon stream
     * from the currently [AddonReadState.Loaded] addon sheet.
     *
     * Fail-closed: without an open detail book, a loaded addon access, an
     * injected [downloadAndImportBookUseCase], or a URL listed as a
     * non-owned downloadable option in that access, nothing happens. Shares
     * [downloadJob]/[downloadingBookId] with [startDownload] so only one
     * import runs at a time. On success/duplicate the loaded options are
     * updated as owned; on failure the sheet maps to [AddonReadState.Error]
     * (no connection) or [AddonReadState.DownloadFailed] (anything else).
     */
    fun downloadAddonStream(url: String) {
        val useCase = downloadAndImportBookUseCase
        if (useCase == null) {
            DebugLog.warn(TAG, "downloadAddonStream ignored: download unavailable")
            return
        }
        val state = _uiState.value
        val book = state.detail
        if (book == null) {
            DebugLog.warn(TAG, "downloadAddonStream ignored: no detail open")
            return
        }
        val access = (state.addonRead as? AddonReadState.Loaded)?.access
        if (access == null) {
            DebugLog.warn(TAG, "downloadAddonStream ignored: addon options not loaded")
            return
        }
        val option = access.options.firstOrNull { it.url == url && it.downloadable && !it.owned }
        if (option == null) {
            DebugLog.warn(TAG, "downloadAddonStream ignored: url is not a downloadable option")
            return
        }
        if (downloadJob?.isActive == true) {
            DebugLog.warn(TAG, "downloadAddonStream ignored: download already in flight for ${book.id}")
            return
        }

        downloadingBookId = book.id
        pendingAddonDownloadAccess = access
        SentryMetrics.count(
            "discover_download_start",
            mapOf("provider" to book.provider),
        )
        _uiState.update { it.copy(addonRead = AddonReadState.Downloading) }
        val request = book.copy(downloadUrl = option.url)
        downloadJob =
            viewModelScope.launch(mainDispatcher) {
                try {
                    useCase(activeUser.requireUserId(), request).collect { downloadState ->
                        if (downloadState is DownloadImportState.Idle) return@collect
                        emitDownloadTerminal(downloadState, book.provider)
                        val terminal =
                            downloadState is DownloadImportState.Success ||
                                downloadState is DownloadImportState.Duplicate ||
                                downloadState is DownloadImportState.Failure
                        _uiState.update { current ->
                            val nextAddonRead =
                                when {
                                    current.addonRead != AddonReadState.Downloading -> current.addonRead
                                    downloadState is DownloadImportState.Success ||
                                        downloadState is DownloadImportState.Duplicate ->
                                        AddonReadState.Loaded(
                                            access.copy(
                                                canDownloadInApp = false,
                                                downloadUrl = null,
                                                options = access.options.map { it.copy(owned = true) },
                                            ),
                                        )
                                    downloadState is DownloadImportState.Failure -> addonDownloadFailure(downloadState)
                                    else -> current.addonRead
                                }
                            current.copy(addonRead = nextAddonRead)
                        }
                        if (terminal) pendingAddonDownloadAccess = null
                    }
                } catch (err: CancellationException) {
                    throw err
                } catch (_: Throwable) {
                    pendingAddonDownloadAccess = null
                    _uiState.update { current ->
                        if (current.addonRead == AddonReadState.Downloading) {
                            current.copy(addonRead = AddonReadState.DownloadFailed(DownloadImportState.Failure(null)))
                        } else {
                            current
                        }
                    }
                }
            }
    }

    private fun addonDownloadFailure(failure: DownloadImportState.Failure): AddonReadState = if (failure.error == CatalogErrorCode.NETWORK_ERROR) AddonReadState.Error else AddonReadState.DownloadFailed(failure)

    /** User-initiated cancel: stops the job and returns the CTA to Idle. */
    fun cancelDownload() {
        val addonDownload = _uiState.value.addonRead == AddonReadState.Downloading
        val previousAccess = pendingAddonDownloadAccess
        val bookId = downloadingBookId ?: _uiState.value.detail?.id
        downloadJob?.cancel()
        downloadJob = null
        downloadingBookId = null
        pendingAddonDownloadAccess = null
        if (!addonDownload && bookId != null) {
            ebookBackgroundDownloads?.cancelCatalogDownload(bookId)
        }
        _uiState.update {
            it.copy(
                download = DownloadImportState.Idle,
                addonRead =
                    if (addonDownload) {
                        previousAccess?.let { access -> AddonReadState.Loaded(access) } ?: AddonReadState.Hidden
                    } else {
                        it.addonRead
                    },
            )
        }
    }

    /**
     * Saves the open audiobook (book + remote track manifest) for instant
     * streaming and invokes [onReady] with the local book id.
     */
    fun listenNow(onReady: (String) -> Unit) {
        val downloader = audiobookDownloader
        if (downloader == null) {
            DebugLog.warn(TAG, "listenNow ignored: downloader unavailable")
            return
        }
        val book = _uiState.value.detail
        if (book == null || !book.isAudiobook() || book.tracks.isEmpty()) {
            DebugLog.warn(TAG, "listenNow ignored: no streamable audiobook detail open")
            return
        }
        val userId =
            try {
                activeUser.requireUserId()
            } catch (_: Throwable) {
                return
            }
        viewModelScope.launch(mainDispatcher) {
            val saved = runCatching { downloader.saveForStreaming(userId, book) }.getOrNull() ?: return@launch
            _uiState.update { it.copy(ownedAudiobook = saved) }
            onReady(saved.id)
        }
    }

    /** Starts the offline multi-track download for the open audiobook detail. */
    fun startAudiobookDownload() {
        val background = audiobookBackgroundDownloads
        val downloader = audiobookDownloader
        if (background == null && downloader == null) {
            DebugLog.warn(TAG, "startAudiobookDownload ignored: downloader unavailable")
            return
        }
        val book = _uiState.value.detail
        if (book == null || !book.isAudiobook()) {
            DebugLog.warn(TAG, "startAudiobookDownload ignored: no audiobook detail open")
            return
        }
        if (background == null && audiobookDownloadJob?.isActive == true) {
            DebugLog.warn(TAG, "startAudiobookDownload ignored: download already in flight for ${book.id}")
            return
        }
        val userId =
            try {
                activeUser.requireUserId()
            } catch (_: Throwable) {
                _uiState.update { it.copy(audiobookDownload = AudiobookDownloadState.Failure(CatalogErrorCode.UNAVAILABLE_DOWNLOAD)) }
                return
            }
        val totalChapters = book.tracks.size
        val totalBytes = book.tracks.sumOf { it.byteSize.coerceAtLeast(0L) }
        audiobookDownloadingBookId = book.id
        _uiState.update {
            it.copy(
                audiobookDownload =
                    AudiobookDownloadState.Downloading(
                        AudiobookDownloadProgress(
                            chaptersCompleted = 0,
                            totalChapters = totalChapters,
                            bytesDownloaded = 0L,
                            totalBytes = totalBytes,
                            fraction = 0f,
                        ),
                    ),
            )
        }
        if (background != null) {
            background.enqueue(userId, book)
            observeBackgroundAudiobookDownload(book.id)
            return
        }
        audiobookDownloadJob =
            viewModelScope.launch(mainDispatcher) {
                try {
                    downloader!!.download(userId, book).collect { state ->
                        if (state is AudiobookDownloadState.Idle) return@collect
                        _uiState.update { current ->
                            current.copy(
                                audiobookDownload = state,
                                ownedAudiobook =
                                    when (state) {
                                        is AudiobookDownloadState.Success -> state.book
                                        else -> current.ownedAudiobook
                                    },
                            )
                        }
                    }
                } catch (err: CancellationException) {
                    throw err
                } catch (_: Throwable) {
                    _uiState.update { it.copy(audiobookDownload = AudiobookDownloadState.Failure(CatalogErrorCode.NETWORK_ERROR)) }
                }
            }
    }

    /** User-initiated cancel of the open audiobook download; background work is cancelled too. */
    fun cancelAudiobookDownload() {
        val background = audiobookBackgroundDownloads
        val bookId = audiobookDownloadingBookId ?: _uiState.value.detail?.id
        audiobookDownloadJob?.cancel()
        audiobookDownloadJob = null
        audiobookDownloadingBookId = null
        if (background != null && bookId != null) {
            background.cancel(bookId)
        }
        _uiState.update { it.copy(audiobookDownload = AudiobookDownloadState.Idle) }
    }

    private fun resumeAudiobookDownloadObservation(detail: CatalogBook) {
        if (audiobookBackgroundDownloads == null || !detail.isAudiobook()) return
        observeBackgroundAudiobookDownload(detail.id)
    }

    private fun observeBackgroundAudiobookDownload(bookId: String) {
        val background = audiobookBackgroundDownloads ?: return
        audiobookDownloadJob?.cancel()
        audiobookDownloadJob =
            viewModelScope.launch(mainDispatcher) {
                try {
                    background.observe(bookId).collect { state ->
                        applyBackgroundAudiobookState(bookId, state)
                    }
                } catch (err: CancellationException) {
                    throw err
                } catch (_: Throwable) {
                    audiobookDownloadingBookId = null
                    _uiState.update { current ->
                        if (current.detail?.id == bookId) {
                            current.copy(audiobookDownload = AudiobookDownloadState.Failure(CatalogErrorCode.NETWORK_ERROR))
                        } else {
                            current
                        }
                    }
                }
            }
    }

    private fun applyBackgroundAudiobookState(
        bookId: String,
        state: AudiobookDownloadState,
    ) {
        when (state) {
            is AudiobookDownloadState.Downloading -> {
                audiobookDownloadingBookId = bookId
                _uiState.update { current ->
                    if (current.detail?.id == bookId) current.copy(audiobookDownload = state) else current
                }
            }

            is AudiobookDownloadState.Success -> {
                audiobookDownloadingBookId = null
                _uiState.update { current ->
                    if (current.detail?.id == bookId) {
                        current.copy(audiobookDownload = state, ownedAudiobook = state.book)
                    } else {
                        current
                    }
                }
            }

            is AudiobookDownloadState.Failure -> {
                audiobookDownloadingBookId = null
                _uiState.update { current ->
                    if (current.detail?.id == bookId) current.copy(audiobookDownload = state) else current
                }
            }

            AudiobookDownloadState.Idle -> {
                audiobookDownloadingBookId = null
                _uiState.update { current ->
                    if (current.detail?.id == bookId) current.copy(audiobookDownload = AudiobookDownloadState.Idle) else current
                }
            }
        }
    }

    fun retry() {
        if (lastAttemptedPage <= 1) {
            searchFirstPage()
        } else {
            _uiState.update { it.copy(nextPage = lastAttemptedPage) }
            loadNextPage()
        }
    }

    private fun beginSearch(
        page: Int,
        append: Boolean,
    ) {
        searchJob?.cancel()
        val searchId = ++activeSearchId
        lastAttemptedPage = page

        // Pre-emptive offline: never start a network attempt.
        if (!_uiState.value.isOnline) {
            _uiState.update {
                it.copy(status = DiscoverStatus.OFFLINE, errorCode = null, isSearching = false)
            }
            return
        }

        searchJob =
            viewModelScope.launch(mainDispatcher) {
                _uiState.update {
                    it.copy(
                        status = if (append) DiscoverStatus.LOADING_MORE else DiscoverStatus.LOADING,
                        errorCode = null,
                        isSearching = true,
                    )
                }
                try {
                    val stateNow = _uiState.value
                    val language = stateNow.filters.language.iso639_1
                    val sort = stateNow.filters.sort
                    val result =
                        when (val filter = stateNow.sourceFilter) {
                            DiscoverSourceFilter.AllSources ->
                                catalogProvider.search(
                                    query = stateNow.query,
                                    page = page,
                                    language = language,
                                    sort = sort,
                                )
                            is DiscoverSourceFilter.Source ->
                                searchForSourceFilter(
                                    sourceId = filter.sourceId,
                                    query = stateNow.query,
                                    page = page,
                                    language = language,
                                    sort = sort,
                                )
                        }
                    _uiState.update { state ->
                        if (append) {
                            val merged = deduplicateCatalogBooksByTitle(state.books + result.results)
                            state.copy(
                                status = DiscoverStatus.LOADED,
                                books = merged,
                                totalCount = result.totalCount,
                                nextPage = result.nexoPage,
                                activePage = page,
                            )
                        } else {
                            val deduped = deduplicateCatalogBooksByTitle(result.results)
                            state.copy(
                                status =
                                    if (deduped.isEmpty()) {
                                        DiscoverStatus.EMPTY
                                    } else {
                                        DiscoverStatus.LOADED
                                    },
                                books = deduped,
                                totalCount = result.totalCount,
                                nextPage = result.nexoPage,
                                activePage = page,
                            )
                        }
                    }
                } catch (err: CancellationException) {
                    throw err
                } catch (err: Throwable) {
                    val code = codeOf(err)
                    _uiState.update { it.copy(status = effectiveStatusFor(code), errorCode = code) }
                } finally {
                    if (searchId == activeSearchId) {
                        _uiState.update { it.copy(isSearching = false) }
                    }
                }
            }
    }

    private suspend fun searchForSourceFilter(
        sourceId: String,
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        if (sourceId != BUILTIN_INTERNET_ARCHIVE) {
            return catalogProvider.searchSource(
                sourceId = sourceId,
                query = query,
                page = page,
                language = language,
                sort = sort,
            )
        }
        return coroutineScope {
            val ebooksDeferred =
                async {
                    catalogProvider.searchSource(
                        sourceId = BUILTIN_INTERNET_ARCHIVE_EBOOKS,
                        query = query,
                        page = page,
                        language = language,
                        sort = sort,
                    )
                }
            val audioDeferred =
                async {
                    catalogProvider.searchSource(
                        sourceId = BUILTIN_INTERNET_ARCHIVE,
                        query = query,
                        page = page,
                        language = language,
                        sort = sort,
                    )
                }
            val ebooks = ebooksDeferred.await()
            val audio = audioDeferred.await()
            PagedResult(
                results = ebooks.results + audio.results,
                nexoPage = ebooks.nexoPage ?: audio.nexoPage,
                totalCount = ebooks.totalCount + audio.totalCount,
            )
        }
    }

    private fun cancelInFlightSearch() {
        searchJob?.cancel()
        searchJob = null
        activeSearchId++
        _uiState.update { it.copy(isSearching = false) }
    }

    private fun onConnectivityLost() {
        debounceJob?.cancel()
        cancelInFlightSearch()
        railsJob?.cancel()
        railsJob = null
        _uiState.update { it.copy(status = DiscoverStatus.OFFLINE, rails = emptyList()) }
    }

    private fun onConnectivityRestored() {
        if (lastAttemptedPage >= 1) {
            retry()
        } else {
            resetToIdle()
        }
    }

    private fun resetToIdle() {
        val current = _uiState.value
        _uiState.value =
            DiscoverUiState(
                query = current.query,
                status = if (current.isOnline) DiscoverStatus.IDLE else DiscoverStatus.OFFLINE,
                isOnline = current.isOnline,
                // Keep the source catalog, active filters, and derived chips across a cleared query.
                sources = current.sources,
                sourceFilter = current.sourceFilter,
                filters = current.filters,
                attributionNames = current.attributionNames,
                topicRotationOffset = current.topicRotationOffset,
            )
        refreshRails()
    }

    /** Re-reads the source catalog and re-derives chips + attribution names. */
    private fun refreshSources() {
        applySources(catalogProvider.listSources())
    }

    /**
     * Applies a fresh source list. A filter pinned to a source that is no longer
     * present (addon disabled/uninstalled mid-session) falls back to
     * [DiscoverSourceFilter.AllSources] so filtering degrades instead of crashing.
     */
    private fun applySources(sources: List<CatalogSourceInfo>) {
        val unified = unifyDiscoverSources(sources)
        _uiState.update { state ->
            val knownIds = unified.map { it.sourceId }.toSet()
            val filter = state.sourceFilter
            val nextFilter =
                when {
                    filter is DiscoverSourceFilter.Source &&
                        filter.sourceId == BUILTIN_INTERNET_ARCHIVE_EBOOKS &&
                        BUILTIN_INTERNET_ARCHIVE in knownIds ->
                        DiscoverSourceFilter.Source(BUILTIN_INTERNET_ARCHIVE)
                    filter is DiscoverSourceFilter.Source && filter.sourceId !in knownIds ->
                        DiscoverSourceFilter.AllSources
                    else -> filter
                }
            state.copy(
                sources = unified,
                sourceFilter = nextFilter,
                attributionNames = resolveAttributionNames(unified),
            )
        }
    }

    /**
     * addonId → display name for [sources] of kind ADDON. The injected
     * [addonNames] lookup wins when it has an answer; otherwise the source's own
     * advertised name is used. Non-addon sources contribute nothing.
     */
    private fun resolveAttributionNames(sources: List<CatalogSourceInfo>): Map<String, String> =
        sources
            .mapNotNull { info ->
                CatalogSources.addonIdOf(info.sourceId)?.let { addonId ->
                    addonId to (addonNames(addonId) ?: info.name)
                }
            }.toMap()

    /**
     * Starts the IDLE rails without ever blocking the shell: every rail is
     * published as Loading right after IDLE renders, then resolved asynchronously
     * in parallel. Offline IDLE never starts rails at all - the OFFLINE state
     * governs the screen.
     *
     * The plan is index-stable and fixed-length: the day's two rotating Gutendex
     * topic shelves first, then the Gutendex popular shelf, then the Standard
     * Ebooks newest-releases shelf. A failing source keeps its own inline error;
     * a source whose every rail failed adds ONE grouped notice below the
     * shelves. Either way it never renumbers the row. Per-addon rails are
     * appended afterwards, once `listSources()` can report the installed set.
     */
    private fun refreshRails() {
        railsJob?.cancel()
        railsJob = null
        val state = _uiState.value
        if (!state.isOnline || state.status != DiscoverStatus.IDLE) {
            _uiState.update { it.copy(rails = emptyList(), failedRailGroups = emptyList()) }
            return
        }
        val specs = railSpecs()
        _uiState.update { it.copy(rails = specs.map { DiscoverRailState.Loading }) }
        railsJob =
            viewModelScope.launch(mainDispatcher) {
                val settled = Array<DiscoverRailState>(specs.size) { DiscoverRailState.Loading }
                coroutineScope {
                    specs.forEachIndexed { index, spec ->
                        launch {
                            val rail = loadRail(spec)
                            settled[index] = rail
                            _uiState.update { current ->
                                val updated = current.rails.toMutableList()
                                if (index < updated.size) {
                                    updated[index] = rail
                                }
                                current.copy(rails = updated)
                            }
                        }
                    }
                }
                // The composite is only inspectable after the first rail call
                // (LiveCatalogProvider.listSources() reads the already-built
                // composite), so the source set is re-read here and per-addon rails
                // are derived from it.
                val sources = catalogProvider.listSources()
                val addonRails =
                    coroutineScope {
                        sources
                            .filter { it.kind == CatalogSourceKind.ADDON }
                            .map { source -> async { loadAddonRail(source) } }
                            .awaitAll()
                    }
                applySources(sources)
                val loaded = settled.toList()
                val groupNotices = failedGroupsOf(specs, loaded)
                _uiState.update {
                    it.copy(
                        rails = loaded + addonRails,
                        failedRailGroups = groupNotices,
                        // A dismissal only survives while its group is still failing:
                        // a fresh failure of the same group speaks up again.
                        dismissedRailGroups = it.dismissedRailGroups.intersect(groupNotices.toSet()),
                    )
                }
            }
    }

    /**
     * Groups whose every rail settled as [DiscoverRailState.Error]. A single
     * failing rail is deliberately excluded: it keeps its own inline error and
     * retry, so the group notice never repeats the same sentence about it.
     * Loading rails are never [DiscoverRailState.Error], so a group still in
     * flight can never be reported as failed.
     */
    private fun failedGroupsOf(
        specs: List<RailSpec>,
        rails: List<DiscoverRailState>,
    ): List<DiscoverRailGroup> {
        val groups = specs.map(::groupOf)
        return DiscoverRailGroup.entries.filter { group ->
            val indexes = groups.indices.filter { groups[it] == group }
            indexes.isNotEmpty() && indexes.all { rails.getOrNull(it) is DiscoverRailState.Error }
        }
    }

    /**
     * Retry for a grouped notice: re-resolves ONLY the rails of [group] that
     * are currently failed and leaves every other shelf exactly as it was —
     * including a sibling of the same source that is already serving books. The
     * two author rails share one Google Books quota, so refetching a working
     * rail would burn a request for nothing.
     */
    fun retryRailGroup(group: DiscoverRailGroup) {
        val specs = railSpecs()
        val retried =
            specs.indices.filter { index ->
                groupOf(specs[index]) == group &&
                    _uiState.value.rails.getOrNull(index) is DiscoverRailState.Error
            }
        // Nothing failed in this group has a rail in today's plan: a retry has
        // no rail to re-resolve and must not touch a working sibling.
        if (retried.isEmpty()) return
        railsJob?.cancel()
        railsJob =
            viewModelScope.launch(mainDispatcher) {
                _uiState.update { state ->
                    val rails = state.rails.toMutableList()
                    retried.forEach { index ->
                        if (index < rails.size) rails[index] = DiscoverRailState.Loading
                    }
                    state.copy(rails = rails, failedRailGroups = emptyList())
                }
                coroutineScope {
                    retried.forEach { index ->
                        launch {
                            val settled = loadRail(specs[index])
                            _uiState.update { state ->
                                val rails = state.rails.toMutableList()
                                if (index < rails.size) rails[index] = settled
                                state.copy(rails = rails)
                            }
                        }
                    }
                }
                _uiState.update { state ->
                    state.copy(failedRailGroups = failedGroupsOf(specs, state.rails))
                }
            }
    }

    /**
     * Retry for ONE rail's own inline error: re-resolves exactly that rail and
     * never its siblings, so a failing author shelf cannot drag a working one
     * back through the shared Google Books quota. A rail that is not currently
     * [DiscoverRailState.Error] (or an index outside the plan) is left alone.
     */
    fun retryRail(index: Int) {
        val specs = railSpecs()
        if (index !in specs.indices) return
        if (_uiState.value.rails.getOrNull(index) !is DiscoverRailState.Error) return
        railsJob?.cancel()
        railsJob =
            viewModelScope.launch(mainDispatcher) {
                _uiState.update { state ->
                    val rails = state.rails.toMutableList()
                    if (index < rails.size) rails[index] = DiscoverRailState.Loading
                    state.copy(rails = rails, failedRailGroups = emptyList())
                }
                val settled = loadRail(specs[index])
                _uiState.update { state ->
                    val rails = state.rails.toMutableList()
                    if (index < rails.size) rails[index] = settled
                    state.copy(rails = rails)
                }
                _uiState.update { state ->
                    state.copy(failedRailGroups = failedGroupsOf(specs, state.rails))
                }
            }
    }

    /** The group a plan rail belongs to; Standard Ebooks is a group of one. */
    private fun groupOf(spec: RailSpec): DiscoverRailGroup =
        when (spec) {
            is RailSpec.Topic -> DiscoverRailGroup.Gutendex
            is RailSpec.Popular -> DiscoverRailGroup.Gutendex
            is RailSpec.AudiobookInLanguage,
            is RailSpec.AudiobookClassics,
            is RailSpec.AudiobookArchive,
            is RailSpec.AudiobookGenre,
            -> DiscoverRailGroup.Audiobooks
            is RailSpec.StandardEbooks -> DiscoverRailGroup.StandardEbooks
            is RailSpec.Source -> spec.group
        }

    /** Retries all IDLE rails (used by the single discrete fallback when all rails fail). */
    fun retryRails() {
        refreshRails()
    }

    /** Hides one grouped notice for the rest of the session; no I/O, no refetch. */
    fun dismissRailGroup(group: DiscoverRailGroup) {
        _uiState.update { it.copy(dismissedRailGroups = it.dismissedRailGroups + group) }
    }

    /**
     * The IDLE rail plan: the day's topic shelves followed by the two
     * fixed-source shelves. [LocalDate.now] is read here, at rail-refresh time,
     * so a session that crosses local midnight picks up the new rotation on the
     * next refresh — the rotation is never frozen at construction.
     *
     * The title mapping lives in this layer deliberately: `TopicEntry.titleKey`
     * is a stable string key because the domain layer must not carry Android
     *
     * Fail closed on the title: a rotation entry whose title key has no resource
     * is DROPPED rather than carried with an unresolved title, and its term is
     * consequently never handed to the upstream either. [TOPIC_ROTATION] is a
     * closed, probed table and only a member of it can become a topic rail.
     */
    private fun railSpecs(date: LocalDate = LocalDate.now()): List<RailSpec> {
        val mediaType = _uiState.value.filters.mediaType
        val audiobookSpecs = audiobookRailSpecs(date)
        if (mediaType == DiscoverMediaTypeFilter.AUDIOBOOKS) {
            return audiobookSpecs
        }
        val bookSpecs = bookRailSpecs(date)
        return when (mediaType) {
            DiscoverMediaTypeFilter.BOOKS -> bookSpecs
            DiscoverMediaTypeFilter.ALL -> bookSpecs + audiobookSpecs
            DiscoverMediaTypeFilter.AUDIOBOOKS -> audiobookSpecs
        }
    }

    private fun bookRailSpecs(date: LocalDate): List<RailSpec> {
        val topics =
            entriesFor(date, rotationOffset = _uiState.value.topicRotationOffset).mapNotNull { entry ->
                val term = entry.term.takeIf { it in TOPIC_ROTATION_TERMS } ?: return@mapNotNull null
                val titleRes = TOPIC_TITLE_RES[entry.titleKey] ?: return@mapNotNull null
                RailSpec.Topic(titleRes, term)
            }
        return topics +
            RailSpec.Popular(R.string.discover_rail_gutendex_popular) +
            RailSpec.StandardEbooks(R.string.discover_rail_standard_ebooks) +
            RailSpec.Source(
                sectionTitleRes = R.string.discover_rail_internet_archive_ebooks,
                sourceId = BUILTIN_INTERNET_ARCHIVE_EBOOKS,
                railLogId = "internet-archive-ebooks",
                group = DiscoverRailGroup.InternetArchiveEbooks,
            ) +
            RailSpec.Source(
                sectionTitleRes = R.string.discover_rail_gutenberg_opds,
                sourceId = BUILTIN_GUTENBERG_OPDS,
                railLogId = "gutenberg-opds",
                group = DiscoverRailGroup.GutenbergOpds,
            ) +
            RailSpec.Source(
                sectionTitleRes = R.string.discover_rail_wikisource,
                sourceId = BUILTIN_WIKISOURCE,
                railLogId = "wikisource",
                group = DiscoverRailGroup.Wikisource,
            ) +
            RailSpec.Source(
                sectionTitleRes = R.string.discover_rail_doab_oapen,
                sourceId = BUILTIN_DOAB_OAPEN,
                railLogId = "doab-oapen",
                group = DiscoverRailGroup.DoabOapen,
            )
    }

    private fun audiobookRailSpecs(date: LocalDate): List<RailSpec> {
        val targetLang = audiobookPreferredLanguage()
        val dailyGenre = audiobookGenreFor(date, rotationOffset = _uiState.value.topicRotationOffset)
        val genreTitleRes =
            AUDIOBOOK_GENRE_TITLE_RES[dailyGenre.titleKey]
                ?: R.string.discover_rail_audiobook_genre_science_fiction
        return listOf(
            RailSpec.AudiobookInLanguage(
                sectionTitleRes = R.string.discover_rail_audiobook_in_your_language,
                targetLanguage = targetLang,
            ),
            RailSpec.AudiobookClassics(
                sectionTitleRes = R.string.discover_rail_audiobook_classics,
            ),
            RailSpec.AudiobookArchive(
                sectionTitleRes = R.string.discover_rail_audiobook_archive,
            ),
            RailSpec.AudiobookGenre(
                sectionTitleRes = genreTitleRes,
                genreTerm = dailyGenre.term,
            ),
        )
    }

    private fun audiobookPreferredLanguage(): String {
        val explicit = _uiState.value.filters.language.iso639_1
        if (explicit != null) return explicit
        val localeLang =
            Locale
                .getDefault()
                .language
                .trim()
                .lowercase()
                .substringBefore('-')
        return if (localeLang in AUDIOBOOK_SUPPORTED_LANGUAGES) localeLang else "en"
    }

    /**
     * Fail-closed rail resolution: an empty page yields
     * [DiscoverRailState.Hidden] — the section is skipped entirely instead of
     * rendering an empty rail. An upstream failure is different: it yields
     * [DiscoverRailState.Error] with the stable [CatalogErrorCode], so a failed
     * shelf keeps its own retry, and a source whose every rail failed can report
     * itself once as a group.
     *
     * An EMPTY page is never an error and never a connectivity failure: the
     * source answered and had nothing to give, which is not the same statement as
     * "you are offline". Only a thrown transport/upstream failure reaches the
     * [DiscoverRailState.Error] branch below.
     *
     * A shelf shows only books whose cover actually loaded (see
     * [withLoadedCovers]); one left with fewer than [MIN_RAIL_COVERS] is
     * [DiscoverRailState.Hidden], so a cover host outage hides its shelves
     * instead of filling them with text cards. This is rail-only on purpose:
     * search keeps showing every match.
     */
    private suspend fun loadRail(spec: RailSpec): DiscoverRailState =
        try {
            val language = _uiState.value.filters.language.iso639_1
            val rawResult = fetchRailResult(spec, language)
            val strictAudiobookLang = spec.railLanguage ?: language
            val result =
                if (spec.isAudiobookRail) {
                    val audiobooks =
                        rawResult.results.filter { book ->
                            book.isAudiobook() &&
                                (strictAudiobookLang == null || book.matchesStrictLanguage(strictAudiobookLang))
                        }
                    PagedResult(
                        results = audiobooks,
                        nexoPage = rawResult.nexoPage,
                        totalCount = rawResult.totalCount.coerceAtLeast(audiobooks.size),
                    )
                } else {
                    rawResult
                }
            val books = withLoadedCovers(result.results)
            if (result.results.isEmpty()) {
                // An empty page is not an error: say so, and say which rail and
                // which upstream term produced it. Without this a hidden shelf is
                // indistinguishable from a swallowed exception.
                CatalogRailLog.hidden(spec.railLogId, spec.railLogSource, spec.railLogTerm, "empty page")
                DiscoverRailState.Hidden
            } else if (books.size < MIN_RAIL_COVERS && railCoverProbe != null) {
                CatalogRailLog.hidden(
                    spec.railLogId,
                    spec.railLogSource,
                    spec.railLogTerm,
                    "${books.size} of ${result.results.size} covers loaded",
                )
                DiscoverRailState.Hidden
            } else {
                val rankedBooks =
                    rankRailBooksForUser(
                        books = books,
                        preferredLang = effectivePreferredLanguage(),
                        ownedSourceIds = ownedSourceIds.value,
                    )
                val effectiveSourceId =
                    if (spec is RailSpec.AudiobookInLanguage &&
                        rankedBooks.isNotEmpty() &&
                        rankedBooks.all { it.provider == BUILTIN_INTERNET_ARCHIVE }
                    ) {
                        BUILTIN_INTERNET_ARCHIVE
                    } else {
                        spec.sourceId
                    }
                CatalogRailLog.loaded(spec.railLogId, spec.railLogSource, spec.railLogTerm, rankedBooks.size)
                DiscoverRailState.Loaded(
                    sectionTitleRes = spec.sectionTitleRes,
                    sort = spec.sort?.name,
                    sourceId = effectiveSourceId,
                    books = rankedBooks,
                    totalCount = result.totalCount,
                    topicTerm = spec.topicTerm,
                    isAudiobookRail = spec.isAudiobookRail,
                    searchTerm = spec.searchTerm,
                    railLanguage = spec.railLanguage,
                )
            }
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            CatalogRailLog.hidden(
                spec.railLogId,
                spec.railLogSource,
                spec.railLogTerm,
                "exception ${err.javaClass.simpleName}: ${err.message}",
            )
            DiscoverRailState.Error(codeOf(err), spec.sourceId ?: BUILTIN_GUTENDEX)
        }

    private suspend fun fetchAudiobookInLanguage(targetLanguage: String): PagedResult {
        var librivoxError: Throwable? = null
        val librivoxStrict =
            try {
                catalogProvider
                    .searchSource(
                        sourceId = BUILTIN_LIBRIVOX,
                        query = "",
                        page = 1,
                        language = targetLanguage,
                        sort = DiscoverSortOrder.RELEVANCE,
                    ).results
                    .filter { it.isAudiobook() && it.matchesStrictLanguage(targetLanguage) }
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                librivoxError = err
                emptyList()
            }
        if (librivoxStrict.size >= MIN_RAIL_COVERS) {
            return PagedResult(librivoxStrict, null, librivoxStrict.size)
        }
        val archiveStrict =
            try {
                catalogProvider
                    .searchSource(
                        sourceId = BUILTIN_INTERNET_ARCHIVE,
                        query = "",
                        page = 1,
                        language = targetLanguage,
                        sort = DiscoverSortOrder.POPULAR,
                    ).results
                    .filter { it.isAudiobook() && it.matchesStrictLanguage(targetLanguage) }
            } catch (err: CancellationException) {
                throw err
            } catch (_: Throwable) {
                emptyList()
            }
        val merged = (librivoxStrict + archiveStrict).distinctBy { it.id }
        if (merged.isEmpty() && librivoxError != null) {
            throw librivoxError
        }
        return PagedResult(merged, null, merged.size)
    }

    private suspend fun fetchRailResult(
        spec: RailSpec,
        language: String?,
    ): PagedResult =
        when (spec) {
            // The `?topic=` selector, never a free-text search: the same words
            // passed to `search` answer 6 books against 3 530 from `topic`.
            is RailSpec.Topic -> catalogProvider.topic(spec.topicTerm, page = 1, language = language)
            is RailSpec.Popular -> catalogProvider.featured(CatalogFeaturedSort.POPULAR, page = 1, language = language)
            is RailSpec.AudiobookInLanguage -> fetchAudiobookInLanguage(spec.targetLanguage)
            is RailSpec.AudiobookClassics ->
                catalogProvider.searchSource(
                    sourceId = BUILTIN_LIBRIVOX,
                    query = "",
                    page = 1,
                    language = language,
                    sort = DiscoverSortOrder.POPULAR,
                )
            is RailSpec.AudiobookArchive ->
                catalogProvider.searchSource(
                    sourceId = BUILTIN_INTERNET_ARCHIVE,
                    query = "",
                    page = 1,
                    language = language,
                    sort = DiscoverSortOrder.POPULAR,
                )
            is RailSpec.AudiobookGenre -> {
                val archive =
                    try {
                        catalogProvider.searchSource(
                            sourceId = BUILTIN_INTERNET_ARCHIVE,
                            query = spec.genreTerm,
                            page = 1,
                            language = language,
                            sort = DiscoverSortOrder.RELEVANCE,
                        )
                    } catch (err: CancellationException) {
                        throw err
                    } catch (_: Throwable) {
                        PagedResult(emptyList(), null, 0)
                    }
                if (archive.results.any { it.isAudiobook() }) {
                    archive
                } else {
                    catalogProvider.searchSource(
                        sourceId = BUILTIN_LIBRIVOX,
                        query = spec.genreTerm,
                        page = 1,
                        language = language,
                        sort = DiscoverSortOrder.RELEVANCE,
                    )
                }
            }
            is RailSpec.StandardEbooks ->
                catalogProvider.searchSource(
                    sourceId = BUILTIN_STANDARD_EBOOKS,
                    query = STANDARD_EBOOKS_RAIL_TERM,
                    page = 1,
                    language = language,
                )
            is RailSpec.Source ->
                catalogProvider.searchSource(
                    sourceId = spec.sourceId,
                    query = "",
                    page = 1,
                    language = language,
                )
        }

    /**
     * The first [RAIL_COVER_PROBE_LIMIT] books whose cover loaded, in upstream
     * order. Every cover is checked in parallel and one that has not answered
     * within [RAIL_COVER_PROBE_TIMEOUT_MS] counts as missing, so a slow cover
     * host delays a shelf by that much at most. Without a probe every book is
     * kept.
     */
    private suspend fun withLoadedCovers(books: List<CatalogBook>): List<CatalogBook> {
        val probe = railCoverProbe ?: return books
        val candidates = books.take(RAIL_COVER_PROBE_LIMIT)
        val loaded =
            coroutineScope {
                candidates
                    .map { book ->
                        async {
                            val url = book.coverUrl
                            !url.isNullOrBlank() &&
                                withTimeoutOrNull(RAIL_COVER_PROBE_TIMEOUT_MS) { probe.loads(url) } == true
                        }
                    }.awaitAll()
            }
        return candidates.filterIndexed { index, _ -> loaded[index] }
    }

    /**
     * Per-addon rail: `searchSource(sourceId, ADDON_RAIL_TERM, 1)`. Empty,
     * upstream error, or a source that vanished (uninstall) all fail closed to
     * [DiscoverRailState.Hidden] — an addon never crowds the IDLE shell with an
     * empty or placeholder section.
     */
    private suspend fun loadAddonRail(source: CatalogSourceInfo): DiscoverRailState =
        try {
            val language = _uiState.value.filters.language.iso639_1
            val result =
                catalogProvider.searchSource(
                    sourceId = source.sourceId,
                    query = ADDON_RAIL_TERM,
                    page = 1,
                    language = language,
                )
            if (result.results.isEmpty()) {
                CatalogRailLog.hidden("addon:${source.sourceId}", source.sourceId, ADDON_RAIL_TERM, "empty page")
                DiscoverRailState.Hidden
            } else {
                val rankedBooks =
                    rankRailBooksForUser(
                        books = result.results,
                        preferredLang = effectivePreferredLanguage(),
                        ownedSourceIds = ownedSourceIds.value,
                    )
                CatalogRailLog.loaded("addon:${source.sourceId}", source.sourceId, ADDON_RAIL_TERM, rankedBooks.size)
                DiscoverRailState.Loaded(
                    sectionTitleRes = R.string.discover_rail_from,
                    sort = null,
                    sourceId = source.sourceId,
                    addonName = source.name,
                    books = rankedBooks,
                    totalCount = result.totalCount,
                )
            }
        } catch (err: CancellationException) {
            throw err
        } catch (err: Throwable) {
            CatalogRailLog.hidden(
                "addon:${source.sourceId}",
                source.sourceId,
                ADDON_RAIL_TERM,
                "exception ${err.javaClass.simpleName}: ${err.message}",
            )
            DiscoverRailState.Hidden
        }

    /**
     * One IDLE rail, as a closed union so each upstream is reached through the
     * resolution it actually supports: a topic shelf through a per-source
     * Gutendex `topic` search of a term from [TOPIC_ROTATION], the popular shelf
     * through the closed [CatalogFeaturedSort] ordering, the Standard Ebooks
     * shelf through its own source. The union is why [loadRail] needs no
     * capability probing.
     */
    private sealed interface RailSpec {
        val sectionTitleRes: Int

        /** Featured ordering for a rail served by `featured`; null otherwise. */
        val sort: CatalogFeaturedSort? get() = null

        /** Per-source selector for a rail served by `searchSource`; null otherwise. */
        val sourceId: String? get() = null

        /** Topic term carried so "See all" can page the same query. */
        val topicTerm: String? get() = null

        /** True for the dedicated audiobook shelves. */
        val isAudiobookRail: Boolean get() = false

        /** Optional per-source query term carried to "See all". */
        val searchTerm: String? get() = null

        /** Optional fixed language override carried to "See all". */
        val railLanguage: String? get() = null

        /** Stable rail name for [CatalogRailLog] — never a resource id. */
        val railLogId: String

        /** Upstream this rail is served by, for [CatalogRailLog]. */
        val railLogSource: String

        /** Selector term sent upstream, for [CatalogRailLog]; null when none. */
        val railLogTerm: String? get() = null

        data class Topic(
            override val sectionTitleRes: Int,
            override val topicTerm: String,
        ) : RailSpec {
            override val sourceId: String get() = BUILTIN_GUTENDEX

            override val railLogId: String get() = "topic"

            override val railLogSource: String get() = BUILTIN_GUTENDEX

            override val railLogTerm: String get() = topicTerm
        }

        data class Popular(
            override val sectionTitleRes: Int,
        ) : RailSpec {
            override val sort: CatalogFeaturedSort get() = CatalogFeaturedSort.POPULAR

            override val sourceId: String get() = BUILTIN_GUTENDEX

            override val railLogId: String get() = "popular"

            override val railLogSource: String get() = BUILTIN_GUTENDEX

            override val railLogTerm: String get() = "sort=popular"
        }

        data class AudiobookInLanguage(
            override val sectionTitleRes: Int,
            val targetLanguage: String,
        ) : RailSpec {
            override val sourceId: String get() = BUILTIN_LIBRIVOX

            override val isAudiobookRail: Boolean get() = true

            override val railLanguage: String get() = targetLanguage

            override val railLogId: String get() = "audiobook-in-language"

            override val railLogSource: String get() = BUILTIN_LIBRIVOX

            override val railLogTerm: String get() = "lang=$targetLanguage"
        }

        data class AudiobookClassics(
            override val sectionTitleRes: Int,
        ) : RailSpec {
            override val sourceId: String get() = BUILTIN_LIBRIVOX

            override val isAudiobookRail: Boolean get() = true

            override val railLogId: String get() = "audiobook-classics"

            override val railLogSource: String get() = BUILTIN_LIBRIVOX

            override val railLogTerm: String get() = "sort=popular"
        }

        data class AudiobookArchive(
            override val sectionTitleRes: Int,
        ) : RailSpec {
            override val sourceId: String get() = BUILTIN_INTERNET_ARCHIVE

            override val isAudiobookRail: Boolean get() = true

            override val railLogId: String get() = "audiobook-archive"

            override val railLogSource: String get() = BUILTIN_INTERNET_ARCHIVE

            override val railLogTerm: String get() = "collection=audio_bookspoetry"
        }

        data class AudiobookGenre(
            override val sectionTitleRes: Int,
            val genreTerm: String,
        ) : RailSpec {
            override val sourceId: String get() = BUILTIN_INTERNET_ARCHIVE

            override val isAudiobookRail: Boolean get() = true

            override val searchTerm: String get() = genreTerm

            override val railLogId: String get() = "audiobook-genre"

            override val railLogSource: String get() = BUILTIN_INTERNET_ARCHIVE

            override val railLogTerm: String get() = genreTerm
        }

        data class StandardEbooks(
            override val sectionTitleRes: Int,
        ) : RailSpec {
            override val sourceId: String get() = BUILTIN_STANDARD_EBOOKS

            override val railLogId: String get() = "standard-ebooks"

            override val railLogSource: String get() = BUILTIN_STANDARD_EBOOKS

            override val railLogTerm: String get() = STANDARD_EBOOKS_RAIL_TERM
        }

        data class Source(
            override val sectionTitleRes: Int,
            override val sourceId: String,
            override val railLogId: String,
            val group: DiscoverRailGroup,
        ) : RailSpec {
            override val railLogSource: String get() = sourceId

            override val railLogTerm: String get() = ""
        }
    }

    /**
     * OFFLINE precedence (design PART 1 Decision 4): the pre-emptive observer
     * state wins; a NETWORK_ERROR only maps to OFFLINE when the observer already
     * reports offline at failure time (read through `!isOnline`). RATE_LIMITED
     * and every other upstream failure stay ERROR, so a single flaky socket is
     * never misreported as "no connection".
     */
    private fun effectiveStatusFor(code: CatalogErrorCode): DiscoverStatus =
        when {
            !_uiState.value.isOnline -> DiscoverStatus.OFFLINE
            code == CatalogErrorCode.NETWORK_ERROR -> DiscoverStatus.ERROR
            else -> DiscoverStatus.ERROR
        }

    private fun codeOf(err: Throwable): CatalogErrorCode = (err as? CatalogException)?.code ?: CatalogErrorCode.UPSTREAM_ERROR

    companion object {
        /** Log tag for the guarded download entry points (never silent). */
        private const val TAG = "DiscoverViewModel"

        /** Task-phase parameter (design §7.5): injectable for tests. */
        const val DEFAULT_DEBOUNCE_MS = 250L

        /**
         * Fixed query for per-addon IDLE rails. Addon manifests expose a search
         * template only (no featured endpoint), so a deterministic broad term
         * keeps the rail cacheable and comparable across catalogs. "the" is the
         * most widely matching English stopword and is deliberately not
         * user-editable.
         */
        const val ADDON_RAIL_TERM = "the"

        /**
         * Term passed for the Standard Ebooks shelf. The feed publishes one
         * newest-releases page and has no query parameter, so the blank term is
         * the only query it can answer — the provider treats a real keyword as
         * unsupported and answers only blank. Same value as desktop's
         * `STANDARD_EBOOKS_RAIL_QUERY`.
         */
        private const val STANDARD_EBOOKS_RAIL_TERM = ""

        /** A featured shelf with fewer loaded covers than this is hidden. */
        private const val MIN_RAIL_COVERS = 4

        /** Covers checked per shelf; enough for a full carousel without flooding cold startup. */
        private const val RAIL_COVER_PROBE_LIMIT = 10

        /**
         * Outer safety bound for a single cover probe (includes any semaphore wait
         * across concurrent rails; [CoilRailCoverProbe] applies its own tighter
         * per-request timeout once a permit is acquired).
         */
        private const val RAIL_COVER_PROBE_TIMEOUT_MS = 15_000L

        /** The closed rotation terms; only a member may ever reach `?topic=`. */
        private val TOPIC_ROTATION_TERMS: Set<String> = TOPIC_ROTATION.map { it.term }.toSet()

        /**
         * Topic rail title keys (S1's [TopicEntry.titleKey] strings) to their
         * string resources. Kept beside the rails so a key with no resource is
         * caught by TopicRailTitlesTest instead of surfacing an unresolved
         * shelf.
         */
        private val TOPIC_TITLE_RES: Map<String, Int> =
            mapOf(
                "discover_rail_topic_science_fiction" to R.string.discover_rail_topic_science_fiction,
                "discover_rail_topic_adventure" to R.string.discover_rail_topic_adventure,
                "discover_rail_topic_history" to R.string.discover_rail_topic_history,
                "discover_rail_topic_travel" to R.string.discover_rail_topic_travel,
                "discover_rail_topic_poetry" to R.string.discover_rail_topic_poetry,
                "discover_rail_topic_philosophy" to R.string.discover_rail_topic_philosophy,
                "discover_rail_topic_drama" to R.string.discover_rail_topic_drama,
                "discover_rail_topic_romance" to R.string.discover_rail_topic_romance,
                "discover_rail_topic_mystery" to R.string.discover_rail_topic_mystery,
                "discover_rail_topic_horror" to R.string.discover_rail_topic_horror,
            )

        private val AUDIOBOOK_GENRE_TITLE_RES: Map<String, Int> =
            mapOf(
                "discover_rail_audiobook_genre_science_fiction" to R.string.discover_rail_audiobook_genre_science_fiction,
                "discover_rail_audiobook_genre_mystery" to R.string.discover_rail_audiobook_genre_mystery,
                "discover_rail_audiobook_genre_adventure" to R.string.discover_rail_audiobook_genre_adventure,
                "discover_rail_audiobook_genre_short_stories" to R.string.discover_rail_audiobook_genre_short_stories,
                "discover_rail_audiobook_genre_philosophy" to R.string.discover_rail_audiobook_genre_philosophy,
            )

        private val AUDIOBOOK_SUPPORTED_LANGUAGES: Set<String> = setOf("es", "en", "fr", "de", "pt", "it")

        /** Curated quick-access genre chips derived from [TOPIC_ROTATION]. */
        val QUICK_TOPIC_GENRES: List<DiscoverGenreChip> =
            TOPIC_ROTATION.mapNotNull { entry ->
                val titleRes = TOPIC_TITLE_RES[entry.titleKey] ?: return@mapNotNull null
                DiscoverGenreChip(term = entry.term, titleRes = titleRes)
            }
    }
}

class DiscoverViewModelFactory(
    private val catalogProvider: CatalogProvider,
    private val connectivityObserver: ConnectivityObserver = AlwaysOnlineConnectivityObserver,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val debounceMillis: Long = DiscoverViewModel.DEFAULT_DEBOUNCE_MS,
    private val downloadAndImportBookUseCase: DownloadAndImportBookUseCase? = null,
    /** No default: a standalone provider has no account, and every download fails without one. */
    private val activeUser: ActiveUserProvider,
    private val addonNames: (String) -> String? = { null },
    private val registerAddonChangeListener: (((Int) -> Unit) -> Unit)? = null,
    private val addonConsent: (String) -> Boolean = { true },
    private val onAddonConsentChange: (String, Boolean) -> Unit = { _, _ -> },
    private val addonResolve: (suspend (String, CatalogBook) -> LegalAccess)? = null,
    private val railCoverProbe: RailCoverProbe? = null,
    private val initialLanguage: DiscoverLanguageFilter = DiscoverLanguageFilter.ALL,
    private val onLanguagePreferenceChange: (DiscoverLanguageFilter) -> Unit = {},
    private val audiobookDownloader: AudiobookDownloader? = null,
    private val libraryRepository: LibraryRepository? = null,
    private val audiobookBackgroundDownloads: AudiobookBackgroundDownloadManager? = null,
    private val ebookBackgroundDownloads: EbookBackgroundDownloader? = null,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(DiscoverViewModel::class.java)) {
            return DiscoverViewModel(
                catalogProvider = catalogProvider,
                connectivityObserver = connectivityObserver,
                mainDispatcher = mainDispatcher,
                debounceMillis = debounceMillis,
                downloadAndImportBookUseCase = downloadAndImportBookUseCase,
                activeUser = activeUser,
                addonNames = addonNames,
                registerAddonChangeListener = registerAddonChangeListener,
                addonConsent = addonConsent,
                onAddonConsentChange = onAddonConsentChange,
                addonResolve = addonResolve,
                railCoverProbe = railCoverProbe,
                initialLanguage = initialLanguage,
                onLanguagePreferenceChange = onLanguagePreferenceChange,
                audiobookDownloader = audiobookDownloader,
                libraryRepository = libraryRepository,
                audiobookBackgroundDownloads = audiobookBackgroundDownloads,
                ebookBackgroundDownloads = ebookBackgroundDownloads,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
