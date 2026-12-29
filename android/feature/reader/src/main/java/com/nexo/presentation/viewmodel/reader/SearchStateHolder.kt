package com.nexo.presentation.viewmodel.reader

import android.util.Log
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.ReadingPosition
import com.nexo.domain.model.SearchResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.search.SearchService
import org.readium.r2.shared.publication.services.search.search

/**
 * UI-level state for the search feature in the reader.
 *
 * Re-exported by the VM as [SearchUiState] — the Search slice of the
 * reader facade split (SDD reader-facade-split, slice 1). Single owner:
 * only this holder holds the search MutableStateFlow and mutating funs.
 */
typealias SearchUiState = SearchState

/**
 * UI-level state for the search feature in the reader.
 */
data class SearchState(
    val isSearchActive: Boolean = false,
    val searchQuery: String = "",
    val searchResults: List<SearchResult> = emptyList(),
    val isSearching: Boolean = false,
    /**
     * True when the open book's format never answered the query at all — a PDF read
     * by the release viewer, which has no in-document search. It is what keeps
     * "this build cannot search a PDF" apart from "this query has no matches".
     */
    val isSearchUnavailable: Boolean = false,
)

/**
 * Manages all search-related state for [ReaderViewModel].
 *
 * Handles debounced EPUB search (via Readium [Publication] resources),
 * PDF search results (from the pdf.js viewer's find controller), and locator
 * resolution for search-result navigation.
 *
 * @param scope           CoroutineScope for async search jobs (e.g. viewModelScope)
 * @param onNavigateToLocator  Emits a [Locator] for the Readium navigator to follow
 * @param onGoToChapter       Navigate to an EPUB chapter index (legacy fallback)
 * @param onGoToPdfPage       Navigate to a PDF page index
 * @param mainDispatcher      Dispatcher for UI-side work (default: [Dispatchers.Main])
 */
class SearchStateHolder(
    private val scope: CoroutineScope,
    private val onNavigateToLocator: (Locator) -> Unit,
    private val onGoToChapter: (Int) -> Unit,
    private val onGoToPdfPage: (Int) -> Unit,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    private var searchJob: Job? = null

    /**
     * Watches for a PDF search that never answers. The viewer answers a live
     * search within a frame or two, so a silent format here is one with no search
     * at all, not a slow book.
     */
    private var pdfSearchWatchdog: Job? = null

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 300L
        private const val PDF_SEARCH_TIMEOUT_MS = 4_000L
        private const val TAG = "SearchStateHolder"
        private const val LOCATOR_HIGHLIGHT_LIMIT = 50
    }

    /**
     * Toggle the search bar visibility. Resets all search state.
     */
    fun onToggleSearch() {
        _state.update { SearchState(isSearchActive = !it.isSearchActive) }
    }

    /**
     * Update the search query with debounce.
     * For EPUB publications, triggers a full-text search through reading-order resources.
     * For PDF, the query stays here and the UI forwards it to the pdf.js viewer,
     * which answers through [onPdfSearchResults].
     *
     * @param query       The raw search text from the UI
     * @param publication The current Readium [Publication] (nullable — may not be loaded yet)
     * @param bookFormat  the open book's format; `null` when none is open
     */
    fun onSearchQuery(
        query: String,
        publication: Publication?,
        bookFormat: BookFormat?,
        chapters: List<BookChapter> = emptyList(),
    ) {
        if (query.isBlank()) {
            cancelSearches()
            _state.update { it.copy(searchQuery = "", searchResults = emptyList(), isSearching = false, isSearchUnavailable = false) }
            return
        }
        // One letter matches most of a book: keep the query but do not search
        // until it can narrow anything down.
        if (query.trim().length < MIN_SEARCH_QUERY_LENGTH) {
            cancelSearches()
            _state.update { it.copy(searchQuery = query, searchResults = emptyList(), isSearching = false, isSearchUnavailable = false) }
            return
        }

        _state.update { it.copy(searchQuery = query, isSearching = true, isSearchUnavailable = false) }

        when (bookFormat?.readerEngine) {
            ReaderEngine.PDF_JS -> {
                startPdfSearchWatchdog()
                return
            }
            ReaderEngine.CBZ -> {
                cancelSearches()
                _state.update { it.copy(searchResults = emptyList(), isSearching = false, isSearchUnavailable = true) }
                return
            }
            ReaderEngine.READIUM, null -> Unit
        }

        searchJob?.cancel()
        searchJob =
            scope.launch(mainDispatcher) {
                delay(SEARCH_DEBOUNCE_MS)
                val results = searchReadiumPublication(query.trim(), publication, bookFormat, chapters)
                _state.update { it.copy(searchResults = results, isSearching = false) }
            }
    }

    /**
     * Clear the current search query and results without closing the search bar.
     */
    fun onClearSearch() {
        cancelSearches()
        _state.update { it.copy(searchQuery = "", searchResults = emptyList(), isSearching = false, isSearchUnavailable = false) }
    }

    /**
     * Dismiss search entirely — reset state to defaults.
     */
    fun onDismissSearch() {
        cancelSearches()
        _state.update { SearchState() }
    }

    /**
     * Process PDF search results received from the pdf.js viewer.
     *
     * When [json] is present it is expected to be an array of objects with:
     *   pageIndex, pageLabel, snippet
     * — one per hit, in page order. `pageIndex` is 0-based, which is what the
     * `pdfpage:N` cfi below stores and [onSearchResultSelected] turns back into a
     * page. A null [json] is a count-only answer (see [pending]).
     *
     * @param json    Raw JSON array from the viewer, or null when the viewer only
     *                reported that it answered (count-only) or is still matching
     * @param pending True while the viewer is still matching the query; it proves
     *                the format can search but says nothing about the hits yet
     */
    fun onPdfSearchResults(
        json: String?,
        pending: Boolean = false,
    ) {
        // Any answer proves this book's format can search, even a count-only one.
        pdfSearchWatchdog?.cancel()
        pdfSearchWatchdog = null
        if (pending || json == null) return
        val results = parsePdfSearchResults(json)
        _state.update { it.copy(searchResults = results, isSearching = false, isSearchUnavailable = false) }
    }

    /**
     * Navigate to the matched location when a search result is tapped.
     *
     * - PDF results navigate via [onGoToPdfPage] using the page index stored in [cfi].
     * - EPUB results resolve a [Locator] and emit it via [onNavigateToLocator].
     *
     * In both cases, the search UI is dismissed after navigation.
     */
    fun onSearchResultSelected(
        result: SearchResult,
        publication: Publication?,
        bookFormat: BookFormat?,
        currentChapterIndex: Int,
    ) {
        when (bookFormat?.readerEngine) {
            ReaderEngine.PDF_JS -> {
                when (val position = ReadingPosition.decode(result.cfi)) {
                    is ReadingPosition.PdfPage -> onGoToPdfPage(position.pageIndex)
                    is ReadingPosition.CbzPage, is ReadingPosition.EpubCfi, is ReadingPosition.ReadiumHref, is ReadingPosition.AudioPosition, null -> return
                }
            }
            ReaderEngine.CBZ -> return
            ReaderEngine.READIUM, null -> {
                if (publication != null) {
                    val locator =
                        result.locatorJson
                            ?.let { json -> runCatching { Locator.fromJSON(JSONObject(json)) }.getOrNull() }
                            ?: resolveLocatorForSearchResult(result, publication, currentChapterIndex)
                    if (locator != null) {
                        onNavigateToLocator(locator)
                    }
                }
            }
        }
        onDismissSearch()
    }

    // ── Private helpers ─────────────────────────────────────────────

    /** Drops every in-flight search, including the PDF answer watchdog. */
    private fun cancelSearches() {
        searchJob?.cancel()
        pdfSearchWatchdog?.cancel()
        pdfSearchWatchdog = null
    }

    /**
     * Declares the format unsupported when the viewer never answers.
     *
     * A live search answers within a frame or two, so silence here means this book
     * is read by a viewer without in-document search (the release PDF path), and
     * the sheet must say so instead of "no results".
     */
    private fun startPdfSearchWatchdog() {
        searchJob?.cancel()
        pdfSearchWatchdog?.cancel()
        pdfSearchWatchdog =
            scope.launch(mainDispatcher) {
                delay(PDF_SEARCH_TIMEOUT_MS)
                _state.update { if (it.isSearching) it.copy(isSearching = false, isSearchUnavailable = true) else it }
            }
    }

    /**
     * The viewer's rows as the reader's [SearchResult]s.
     *
     * `pageIndex` is both the stored page (`pdfpage:N`) and the group key, so the
     * sheet groups hits by page and a tap lands on the page the hit is on.
     */
    private fun parsePdfSearchResults(json: String): List<SearchResult> =
        try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val pageIndex = obj.optInt("pageIndex", 0)
                SearchResult(
                    text = obj.optString("snippet", ""),
                    offset = i,
                    page = pageIndex.toFloat(),
                    chapterIndex = pageIndex,
                    chapterTitle = obj.optString("pageLabel", ""),
                    cfi = ReadingPosition.PdfPage(pageIndex).encode(),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse PDF search results", e)
            emptyList()
        }

    /**
     * Full-text search through Readium's search service.
     *
     * Replaces a scan of each chapter's raw HTML, which kept only the FIRST hit
     * per chapter, matched tag names and attributes ("div", "class"), cut
     * snippets mid-tag, and was accent-sensitive ("pasion" missed "pasión").
     * Readium searches the rendered text, case- and accent-insensitively, and
     * returns every hit with its exact locator and the text around it; the
     * locator is kept so a tap lands on the word, not on its chapter's start.
     * Collection stops at [MAX_SEARCH_RESULTS].
     */
    @OptIn(ExperimentalReadiumApi::class)
    private suspend fun searchReadiumPublication(
        query: String,
        publication: Publication?,
        bookFormat: BookFormat?,
        chapters: List<BookChapter>,
    ): List<SearchResult> {
        if (publication == null) return emptyList()
        when (bookFormat?.readerEngine) {
            ReaderEngine.READIUM -> Unit
            ReaderEngine.PDF_JS, ReaderEngine.CBZ, null -> return emptyList()
        }

        return withContext(Dispatchers.IO) {
            val results = mutableListOf<SearchResult>()
            val iterator =
                runCatching {
                    publication.search(
                        query,
                        SearchService.Options(caseSensitive = false, diacriticSensitive = false),
                    )
                }.getOrNull() ?: return@withContext legacySearch(query, publication)
            try {
                while (results.size < MAX_SEARCH_RESULTS) {
                    val page = iterator.next().getOrNull() ?: break
                    if (page.locators.isEmpty()) break
                    page.locators.forEach { locator ->
                        if (results.size < MAX_SEARCH_RESULTS) results += locator.toSearchResult(publication, chapters, results.size)
                    }
                }
            } finally {
                runCatching { iterator.close() }
            }
            results
        }
    }

    /** A Readium search hit as the reader's [SearchResult], with its chapter resolved from the TOC. */
    private fun Locator.toSearchResult(
        publication: Publication,
        chapters: List<BookChapter>,
        ordinal: Int,
    ): SearchResult {
        val file =
            href
                .toString()
                .substringBefore('#')
                .substringAfterLast('/')
                .lowercase()
        val chapterListIndex =
            chapters.indexOfFirst {
                it.href
                    .substringBefore('#')
                    .substringAfterLast('/')
                    .lowercase() == file
            }
        val readingOrderIndex =
            publication.readingOrder.indexOfFirst {
                it.href
                    .toString()
                    .substringBefore('#')
                    .substringAfterLast('/')
                    .lowercase() == file
            }
        val chapterTitle =
            cleanChapterTitle(chapters.getOrNull(chapterListIndex)?.title)
                ?: cleanChapterTitle(title)
                ?: ""
        return SearchResult(
            text = text.highlight.orEmpty(),
            offset = ordinal,
            chapterIndex = if (chapterListIndex >= 0) chapterListIndex else readingOrderIndex.coerceAtLeast(0),
            chapterTitle = chapterTitle,
            before = snippetBefore(text.before.orEmpty()),
            after = snippetAfter(text.after.orEmpty()),
            locatorJson = toJSON().toString(),
            bookProgression = locations.totalProgression?.toFloat(),
        )
    }

    /**
     * The previous raw-HTML scan, kept only for a publication without a search
     * service (Readium registers one for every EPUB it opens).
     */
    private suspend fun legacySearch(
        query: String,
        publication: Publication,
    ): List<SearchResult> {
        val results = mutableListOf<SearchResult>()
        for ((index, link) in publication.readingOrder.withIndex()) {
            try {
                val resource = publication.get(link) ?: continue
                val text =
                    resource
                        .read()
                        .getOrNull()
                        ?.decodeToString()
                        ?.replace(Regex("<[^>]*>"), " ") ?: continue
                val at = text.indexOf(query, ignoreCase = true)
                if (at < 0) continue
                results +=
                    SearchResult(
                        text = text.substring(at, at + query.length),
                        offset = at,
                        chapterIndex = index,
                        chapterTitle = cleanChapterTitle(link.title).orEmpty(),
                        before = snippetBefore(text.substring(0, at)),
                        after = snippetAfter(text.substring(at + query.length)),
                    )
            } catch (_: Exception) {
                // Skip resources that can't be read
            }
        }
        return results
    }

    /**
     * Build a [Locator] for the given search result so the Readium navigator
     * can jump to the correct chapter and approximate position.
     */
    private fun resolveLocatorForSearchResult(
        result: SearchResult,
        publication: Publication,
        currentChapterIndex: Int,
    ): Locator? {
        val link = publication.readingOrder.getOrNull(result.chapterIndex) ?: return null
        // Build via JSON to avoid depending on Readium's internal
        // [Url] and [MediaType] constructor types directly.
        val json =
            JSONObject().apply {
                put("href", link.href.toString())
                put("mediaType", link.mediaType?.toString() ?: "application/xhtml+xml")
                put("title", result.chapterTitle)
                put(
                    "locations",
                    JSONObject().apply {
                        put("progression", 0.0)
                        put("totalProgression", result.chapterIndex.toDouble() / publication.readingOrder.size)
                    },
                )
                put(
                    "text",
                    JSONObject().apply {
                        put("before", "")
                        put("highlight", result.text.take(LOCATOR_HIGHLIGHT_LIMIT))
                        put("after", "")
                    },
                )
            }
        return Locator.fromJSON(json)
    }
}
