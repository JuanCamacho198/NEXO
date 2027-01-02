package com.nexo.presentation.feature.discover

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nexo.data.audiobook.AudiobookBackgroundDownloader
import com.nexo.data.audiobook.AudiobookDownloadProgress
import com.nexo.data.audiobook.AudiobookDownloadState
import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.data.download.EbookBackgroundDownloader
import com.nexo.data.remote.catalog.CatalogFeaturedSort
import com.nexo.data.remote.catalog.CatalogProvider
import com.nexo.data.remote.catalog.PagedResult
import com.nexo.debug.DebugLog
import com.nexo.debug.SentryMetrics
import com.nexo.domain.discover.DiscoverDetailStatus
import com.nexo.domain.discover.DiscoverFilters
import com.nexo.domain.discover.DiscoverFormatFilter
import com.nexo.domain.discover.DiscoverLanguageFilter
import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.discover.DiscoverStatus
import com.nexo.domain.discover.applyClientFilters
import com.nexo.domain.discover.deduplicateCatalogBooksByTitle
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Immutable state of the "Ver todo" section list (RESULTADOS layout minus search). */
data class DiscoverSectionUiState(
    val sectionTitle: String = "",
    val status: DiscoverStatus = DiscoverStatus.LOADING,
    val books: List<CatalogBook> = emptyList(),
    val totalCount: Int = 0,
    val nextPage: Int? = null,
    val activePage: Int = 0,
    val errorCode: CatalogErrorCode? = null,
    val detail: CatalogBook? = null,
    val detailStatus: DiscoverDetailStatus = DiscoverDetailStatus.CLOSED,
    /** Download → import lifecycle for the detail book currently on screen. */
    val download: DownloadImportState = DownloadImportState.Idle,
    /** Multi-track offline download lifecycle for an audiobook detail. */
    val audiobookDownload: AudiobookDownloadState = AudiobookDownloadState.Idle,
    /** Library book already owning the open audiobook, when known. */
    val ownedAudiobook: Book? = null,
    /** Active section filters (language, downloadable-only, format, sort). */
    val filters: DiscoverFilters = DiscoverFilters(),
) {
    /** [books] narrowed in memory by client-side [filters] (downloadableOnly, format). */
    val visibleBooks: List<CatalogBook>
        get() = books.applyClientFilters(filters)
}

/**
 * Backing ViewModel for [DiscoverSectionScreen].
 *
 * Pages through exactly one selector: [sort] (featured rail), a Gutendex
 * [topicTerm] (a rotating topic shelf) or [sourceId] (a per-source list,
 * optionally narrowed by [term]). Zero or more than one present fails closed
 * with an empty page, so a malformed route can never trigger a composite search
 * or a crash.
 *
 * [topicTerm] is deliberately NOT [term]: the shelf it pages must go back through
 * Gutendex's `?topic=` selector, and handing the same words to a free-text search
 * answers a different (far smaller) page. [term] stays the per-source query.
 */
class DiscoverSectionViewModel(
    private val catalogProvider: CatalogProvider,
    sectionTitle: String,
    private val sort: CatalogFeaturedSort?,
    private val sourceId: String?,
    private val term: String = "",
    private val topicTerm: String? = null,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val downloadAndImportBookUseCase: DownloadAndImportBookUseCase? = null,
    private val activeUser: ActiveUserProvider = ActiveUserProvider(),
    private val initialLanguage: DiscoverLanguageFilter = DiscoverLanguageFilter.ALL,
    private val audiobookDownloader: AudiobookDownloader? = null,
    private val libraryRepository: LibraryRepository? = null,
    private val audiobookBackgroundDownloads: AudiobookBackgroundDownloader? = null,
    private val ebookBackgroundDownloads: EbookBackgroundDownloader? = null,
) : ViewModel() {
    private val _uiState =
        MutableStateFlow(
            DiscoverSectionUiState(
                sectionTitle = sectionTitle,
                filters = DiscoverFilters(language = initialLanguage),
            ),
        )
    val uiState: StateFlow<DiscoverSectionUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var downloadJob: Job? = null
    private var downloadingBookId: String? = null
    private var audiobookDownloadJob: Job? = null
    private var audiobookDownloadingBookId: String? = null

    init {
        loadFirstPage()
    }

    fun loadFirstPage() = load(page = 1, append = false)

    /** No-op once the list is exhausted: `nextPage == null` stops all fetching. */
    fun loadNextPage() {
        val state = _uiState.value
        val page = state.nextPage ?: return
        if (state.status == DiscoverStatus.LOADING || state.status == DiscoverStatus.LOADING_MORE) return
        load(page = page, append = true)
    }

    fun retry() {
        if (_uiState.value.activePage <= 1) loadFirstPage() else loadNextPage()
    }

    fun setLanguageFilter(language: DiscoverLanguageFilter) {
        if (_uiState.value.filters.language == language) return
        _uiState.update { it.copy(filters = it.filters.copy(language = language)) }
        loadFirstPage()
    }

    fun toggleDownloadableOnly() {
        _uiState.update {
            it.copy(filters = it.filters.copy(downloadableOnly = !it.filters.downloadableOnly))
        }
    }

    fun setFormatFilter(format: DiscoverFormatFilter) {
        _uiState.update { it.copy(filters = it.filters.copy(format = format)) }
    }

    fun setSortOrder(sort: DiscoverSortOrder) {
        if (_uiState.value.filters.sort == sort) return
        _uiState.update { it.copy(filters = it.filters.copy(sort = sort)) }
        loadFirstPage()
    }

    fun clearFilters() {
        val current = _uiState.value.filters
        val needsReload =
            current.language != DiscoverLanguageFilter.ALL ||
                current.sort != DiscoverSortOrder.RELEVANCE
        _uiState.update { it.copy(filters = DiscoverFilters()) }
        if (needsReload) {
            loadFirstPage()
        }
    }

    /**
     * Opens the same base detail sheet as the search grid (existing fields only).
     * The details call only enriches: when it fails for a listed book, the sheet
     * shows the card's own data.
     */
    fun openDetail(id: String) {
        val card = _uiState.value.books.firstOrNull { it.id == id }
        // Opening a different book supersedes any download in flight for the
        // previous one; reopening the same book keeps its progress/outcome.
        if (downloadingBookId != id) {
            downloadJob?.cancel()
            downloadJob = null
            downloadingBookId = null
            audiobookDownloadJob?.cancel()
            audiobookDownloadJob = null
            audiobookDownloadingBookId = null
            _uiState.update {
                it.copy(
                    download = DownloadImportState.Idle,
                    audiobookDownload = AudiobookDownloadState.Idle,
                    ownedAudiobook = null,
                )
            }
        } else if (audiobookDownloadingBookId != id && _uiState.value.detail?.id != id) {
            _uiState.update { it.copy(audiobookDownload = AudiobookDownloadState.Idle, ownedAudiobook = null) }
        }
        viewModelScope.launch {
            _uiState.update { it.copy(detailStatus = DiscoverDetailStatus.LOADING, detail = null) }
            try {
                val detail = catalogProvider.getDetails(id)
                _uiState.update {
                    it.copy(detailStatus = DiscoverDetailStatus.LOADED, detail = detail)
                }
                refreshOwnedAudiobook(detail)
                resumeAudiobookDownloadObservation(detail)
                resumeCatalogDownloadObservation(detail)
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                val code = (err as? CatalogException)?.code ?: CatalogErrorCode.UPSTREAM_ERROR
                if (card != null) {
                    DebugLog.info(TAG, "details unavailable ($code) for ${card.provider}: showing card data")
                    _uiState.update { it.copy(detailStatus = DiscoverDetailStatus.LOADED, detail = card) }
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
                    )
                }
            }
        }
    }

    fun dismissDetail() {
        _uiState.update { it.copy(detail = null, detailStatus = DiscoverDetailStatus.CLOSED) }
    }

    /**
     * Starts (or retries) the in-app download → import of the open detail book.
     * Mirrors [com.nexo.presentation.viewmodel.DiscoverViewModel.startDownload]:
     * guarded entries log instead of returning silently, a blank download URL
     * surfaces Failure (retryable via the existing CTA string), and Idle →
     * Downloading applies synchronously so progress shows on tap.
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
     * Attributes stay {provider[, code]} — NEVER book id, title, or user id.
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

    /** User-initiated cancel: stops the job and returns the CTA to Idle. */
    fun cancelDownload() {
        val bookId = downloadingBookId ?: _uiState.value.detail?.id
        downloadJob?.cancel()
        downloadJob = null
        downloadingBookId = null
        if (bookId != null) {
            ebookBackgroundDownloads?.cancelCatalogDownload(bookId)
        }
        _uiState.update { it.copy(download = DownloadImportState.Idle) }
    }

    /**
     * Saves the open audiobook for instant streaming and invokes [onReady] with
     * the local book id.
     */
    fun listenNow(onReady: (String) -> Unit) {
        val downloader = audiobookDownloader ?: return
        val book = _uiState.value.detail
        if (book == null || !book.isAudiobook() || book.tracks.isEmpty()) return
        val userId = runCatching { activeUser.requireUserId() }.getOrNull() ?: return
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
        if (background == null && downloader == null) return
        val book = _uiState.value.detail
        if (book == null || !book.isAudiobook()) return
        if (background == null && audiobookDownloadJob?.isActive == true) return
        val userId =
            try {
                activeUser.requireUserId()
            } catch (_: Throwable) {
                _uiState.update {
                    it.copy(audiobookDownload = AudiobookDownloadState.Failure(CatalogErrorCode.UNAVAILABLE_DOWNLOAD))
                }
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
                                ownedAudiobook = (state as? AudiobookDownloadState.Success)?.book ?: current.ownedAudiobook,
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

    /** Cancels an active audiobook download for the currently open detail book. */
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
                        if (state is AudiobookDownloadState.Downloading) {
                            audiobookDownloadingBookId = bookId
                        } else {
                            audiobookDownloadingBookId = null
                        }
                        _uiState.update { current ->
                            if (current.detail?.id != bookId) {
                                current
                            } else {
                                current.copy(
                                    audiobookDownload = state,
                                    ownedAudiobook = (state as? AudiobookDownloadState.Success)?.book ?: current.ownedAudiobook,
                                )
                            }
                        }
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

    private fun load(
        page: Int,
        append: Boolean,
    ) {
        loadJob?.cancel()
        loadJob =
            viewModelScope.launch(mainDispatcher) {
                _uiState.update {
                    it.copy(
                        status = if (append) DiscoverStatus.LOADING_MORE else DiscoverStatus.LOADING,
                        errorCode = null,
                    )
                }
                try {
                    val result = fetchPage(page)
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
                    val code = (err as? CatalogException)?.code ?: CatalogErrorCode.UPSTREAM_ERROR
                    _uiState.update { it.copy(status = DiscoverStatus.ERROR, errorCode = code) }
                }
            }
    }

    private suspend fun fetchPage(page: Int): PagedResult {
        val filters = _uiState.value.filters
        val language = filters.language.iso639_1
        return when {
            // Exactly one selector decides the request. A topic section pages the
            // SAME `?topic=` selector its rail used: sending those words to a
            // free-text search would answer a different, far smaller page.
            topicTerm != null && sourceId == null && sort == null ->
                catalogProvider.topic(topicTerm, page, language, filters.sort)
            sourceId != null && sort == null ->
                catalogProvider.searchSource(sourceId, term, page, language, filters.sort)
            sort != null && sourceId == null -> {
                val effectiveSort =
                    when (filters.sort) {
                        DiscoverSortOrder.POPULAR -> CatalogFeaturedSort.POPULAR
                        DiscoverSortOrder.NEWEST -> CatalogFeaturedSort.NEWEST
                        DiscoverSortOrder.RELEVANCE -> sort
                    }
                catalogProvider.featured(effectiveSort, page, language)
            }
            // Zero or multiple selectors: fail closed, never a composite-wide search.
            else -> PagedResult(emptyList(), null, 0)
        }
    }

    private companion object {
        /** Log tag for the guarded download entry points (never silent). */
        const val TAG = "DiscoverSectionViewModel"
    }
}

class DiscoverSectionViewModelFactory(
    private val catalogProvider: CatalogProvider,
    private val sectionTitle: String,
    private val sort: CatalogFeaturedSort?,
    private val sourceId: String?,
    private val term: String = "",
    private val topicTerm: String? = null,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val downloadAndImportBookUseCase: DownloadAndImportBookUseCase? = null,
    /** No default: a standalone provider has no account, and every download fails without one. */
    private val activeUser: ActiveUserProvider,
    private val initialLanguage: DiscoverLanguageFilter = DiscoverLanguageFilter.ALL,
    private val audiobookDownloader: AudiobookDownloader? = null,
    private val libraryRepository: LibraryRepository? = null,
    private val audiobookBackgroundDownloads: AudiobookBackgroundDownloader? = null,
    private val ebookBackgroundDownloads: EbookBackgroundDownloader? = null,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(DiscoverSectionViewModel::class.java)) {
            return DiscoverSectionViewModel(
                catalogProvider = catalogProvider,
                sectionTitle = sectionTitle,
                sort = sort,
                sourceId = sourceId,
                term = term,
                topicTerm = topicTerm,
                mainDispatcher = mainDispatcher,
                downloadAndImportBookUseCase = downloadAndImportBookUseCase,
                activeUser = activeUser,
                initialLanguage = initialLanguage,
                audiobookDownloader = audiobookDownloader,
                libraryRepository = libraryRepository,
                audiobookBackgroundDownloads = audiobookBackgroundDownloads,
                ebookBackgroundDownloads = ebookBackgroundDownloads,
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
