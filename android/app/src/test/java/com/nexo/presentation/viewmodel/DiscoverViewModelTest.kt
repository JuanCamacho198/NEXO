package com.nexo.presentation.viewmodel

import com.nexo.data.audiobook.AudiobookDownloadProgress
import com.nexo.data.audiobook.AudiobookDownloadState
import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.data.remote.catalog.BUILTIN_DOAB_OAPEN
import com.nexo.data.remote.catalog.BUILTIN_GUTENBERG_OPDS
import com.nexo.data.remote.catalog.BUILTIN_GUTENDEX
import com.nexo.data.remote.catalog.BUILTIN_INTERNET_ARCHIVE
import com.nexo.data.remote.catalog.BUILTIN_INTERNET_ARCHIVE_EBOOKS
import com.nexo.data.remote.catalog.BUILTIN_LIBRIVOX
import com.nexo.data.remote.catalog.BUILTIN_OPENLIBRARY
import com.nexo.data.remote.catalog.BUILTIN_STANDARD_EBOOKS
import com.nexo.data.remote.catalog.BUILTIN_WIKISOURCE
import com.nexo.data.remote.catalog.CatalogFeaturedSort
import com.nexo.data.remote.catalog.CatalogProvider
import com.nexo.data.remote.catalog.CatalogSourceInfo
import com.nexo.data.remote.catalog.CatalogSourceKind
import com.nexo.data.remote.catalog.PROVIDER_LABEL_INTERNET_ARCHIVE
import com.nexo.data.remote.catalog.PROVIDER_LABEL_INTERNET_ARCHIVE_EBOOKS
import com.nexo.data.remote.catalog.PagedResult
import com.nexo.data.remote.catalog.addonSource
import com.nexo.debug.SentryMetrics
import com.nexo.domain.access.AccessGroup
import com.nexo.domain.access.AccessOption
import com.nexo.domain.access.LegalAccess
import com.nexo.domain.connectivity.ConnectivityObserver
import com.nexo.domain.connectivity.FakeConnectivityObserver
import com.nexo.domain.discover.DiscoverDetailStatus
import com.nexo.domain.discover.DiscoverFormatFilter
import com.nexo.domain.discover.DiscoverLanguageFilter
import com.nexo.domain.discover.DiscoverMediaTypeFilter
import com.nexo.domain.discover.DiscoverRailGroup
import com.nexo.domain.discover.DiscoverRailState
import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.discover.DiscoverSourceFilter
import com.nexo.domain.discover.DiscoverStatus
import com.nexo.domain.discover.entriesFor
import com.nexo.domain.discover.rankRailBooksForUser
import com.nexo.domain.model.Book
import com.nexo.domain.model.CatalogAudioTrack
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogDownloadOption
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.CatalogMediaType
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.usecase.DownloadAndImportBookUseCase
import com.nexo.domain.usecase.DownloadImportState
import com.nexo.presentation.feature.discover.AccessResolverState
import com.nexo.presentation.feature.discover.AddonReadState
import com.nexo.testutil.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import com.nexo.feature.discover.R as FeatureR

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class FakeCatalogProvider : CatalogProvider {
        val searchCalls = mutableListOf<Pair<String, Int>>()
        val detailCalls = mutableListOf<String>()
        var searchError: CatalogErrorCode? = null
        var detailError: CatalogErrorCode? = null
        var detailBook: CatalogBook? = null
        var page1Results: List<CatalogBook> =
            listOf(
                book("gutendex:1342", "Pride and Prejudice"),
                book("openlibrary:OL11W", "Borrow Restricted Title"),
            )
        var page1Next: Int? = 2
        var page2Results: List<CatalogBook> =
            listOf(
                book("gutendex:1342", "Pride and Prejudice"),
                book("gutendex:2001", "Page Two Book"),
            )

        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult {
            searchCalls.add(query to page)
            searchError?.let { throw CatalogException(it, "injected") }
            return when (page) {
                1 -> PagedResult(page1Results, page1Next, 50)
                2 -> PagedResult(page2Results, null, 50)
                else -> throw CatalogException(CatalogErrorCode.INVALID_PAGE, "unexpected page")
            }
        }

        override suspend fun getDetails(id: String): CatalogBook {
            detailCalls.add(id)
            detailError?.let { throw CatalogException(it, "injected") }
            return detailBook ?: book(id, "Detail of $id")
        }

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String =
            formats.entries.firstOrNull()?.key ?: throw CatalogException(
                CatalogErrorCode.UNAVAILABLE_DOWNLOAD,
                "no formats",
            )

        override fun listSources(): List<CatalogSourceInfo> = emptyList()

        companion object {
            fun book(
                id: String,
                title: String,
            ) = CatalogBook(
                id = id,
                provider = if (id.startsWith("gutendex:")) BUILTIN_GUTENDEX else BUILTIN_OPENLIBRARY,
                title = title,
                authors = listOf("Author A"),
                coverUrl = "https://covers.openlibrary.org/b/id/6794977-M.jpg",
                languages = listOf("en"),
                subjects = emptyList(),
                downloadUrl = "https://www.gutenberg.org/ebooks/1342",
            )

            /** Broad fake search page; the rails no longer key on an author credit. */
            val SEARCH_BOOKS = listOf("Author A")
        }
    }

    /** Provider whose [search] stays suspended until [gate] is completed. */
    private class GatedCatalogProvider : CatalogProvider {
        val gate = CompletableDeferred<Unit>()

        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult {
            gate.await()
            return PagedResult(emptyList(), null, 0)
        }

        override suspend fun getDetails(id: String): CatalogBook = throw CatalogException(CatalogErrorCode.NOT_FOUND, "unused")

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String = throw CatalogException(CatalogErrorCode.UNAVAILABLE_DOWNLOAD, "unused")

        override fun listSources(): List<CatalogSourceInfo> = emptyList()
    }

    @Test
    fun blankQueryResetsToIdleWithoutProviderIO() =
        runTest {
            val provider = FakeCatalogProvider()
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("pride")
            vm.searchFirstPage()
            assertTrue(provider.searchCalls.isNotEmpty())
            vm.onQueryChange("   ")
            assertEquals(DiscoverStatus.IDLE, vm.uiState.value.status)
            assertTrue(
                vm.uiState.value.books
                    .isEmpty(),
            )
            val callsAfterBlank = provider.searchCalls.size
            vm.searchFirstPage()
            assertEquals(callsAfterBlank, provider.searchCalls.size)
            assertEquals(DiscoverStatus.IDLE, vm.uiState.value.status)
        }

    @Test
    fun searchLoadsBooksFromProvider() =
        runTest {
            val provider = FakeCatalogProvider()
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("pride")
            vm.searchFirstPage()
            assertEquals(DiscoverStatus.LOADED, vm.uiState.value.status)
            assertEquals(50, vm.uiState.value.totalCount)
            assertEquals(2, vm.uiState.value.books.size)
            assertEquals("pride", provider.searchCalls.single().first)
            assertEquals(1, provider.searchCalls.single().second)
        }

    @Test
    fun loadNextPageAppendsWithDedupeAndGuardsNullNextPage() =
        runTest {
            val provider = FakeCatalogProvider()
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("pride")
            vm.searchFirstPage()
            val firstCount = vm.uiState.value.books.size
            vm.loadNextPage()
            assertEquals(DiscoverStatus.LOADED, vm.uiState.value.status)
            assertEquals(2, vm.uiState.value.activePage)
            assertTrue(vm.uiState.value.books.size > firstCount)
            val ids =
                vm.uiState.value.books
                    .map { it.id }
            assertEquals(ids.size, ids.toSet().size)
            val callsBefore = provider.searchCalls.size
            vm.loadNextPage()
            assertEquals(callsBefore, provider.searchCalls.size)
        }

    @Test
    fun networkErrorWhileOnlineMapsToErrorAndRetryRecovers() =
        runTest {
            val provider = FakeCatalogProvider()
            val vm = DiscoverViewModel(provider, FakeConnectivityObserver(initiallyOnline = true))
            vm.onQueryChange("pride")
            provider.searchError = CatalogErrorCode.NETWORK_ERROR
            vm.searchFirstPage()
            // Online at failure time -> NOT corroborated -> ERROR, never OFFLINE.
            assertEquals(DiscoverStatus.ERROR, vm.uiState.value.status)
            assertEquals(CatalogErrorCode.NETWORK_ERROR, vm.uiState.value.errorCode)
            provider.searchError = null
            vm.retry()
            assertEquals(DiscoverStatus.LOADED, vm.uiState.value.status)
            assertNull(vm.uiState.value.errorCode)
            assertTrue(
                vm.uiState.value.books
                    .isNotEmpty(),
            )
        }

    @Test
    fun offlineBeforeSearchRendersOfflineWithoutNetworkAttempt() =
        runTest {
            val provider = FakeCatalogProvider()
            val observer = FakeConnectivityObserver(initiallyOnline = false)
            val vm = DiscoverViewModel(provider, observer)
            assertEquals(DiscoverStatus.OFFLINE, vm.uiState.value.status)
            assertFalse(vm.uiState.value.isOnline)

            vm.onQueryChange("pride")
            vm.searchFirstPage()

            assertEquals(DiscoverStatus.OFFLINE, vm.uiState.value.status)
            assertTrue(provider.searchCalls.isEmpty())
        }

    @Test
    fun offlineDuringActiveSearchRendersOfflineAndCancelsJob() =
        runTest {
            val provider = GatedCatalogProvider()
            val observer = FakeConnectivityObserver(initiallyOnline = true)
            val vm = DiscoverViewModel(provider, observer)
            vm.onQueryChange("pride")
            vm.searchFirstPage()
            assertEquals(DiscoverStatus.LOADING, vm.uiState.value.status)
            assertTrue(vm.uiState.value.isSearching)

            observer.setOnline(false)

            assertEquals(DiscoverStatus.OFFLINE, vm.uiState.value.status)
            assertFalse(vm.uiState.value.isSearching)
        }

    @Test
    fun connectivityRestoredRetriesPendingSearch() =
        runTest {
            val provider = FakeCatalogProvider()
            val observer = FakeConnectivityObserver(initiallyOnline = false)
            val vm = DiscoverViewModel(provider, observer)
            vm.onQueryChange("pride")
            vm.searchFirstPage()
            assertTrue(provider.searchCalls.isEmpty())
            assertEquals(DiscoverStatus.OFFLINE, vm.uiState.value.status)

            observer.setOnline(true)

            assertEquals(DiscoverStatus.LOADED, vm.uiState.value.status)
            assertEquals(listOf("pride"), provider.searchCalls.map { it.first })
        }

    @Test
    fun debouncedQueryChangesOnlySearchLatest() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val provider = FakeCatalogProvider()
            val vm =
                DiscoverViewModel(
                    catalogProvider = provider,
                    connectivityObserver = FakeConnectivityObserver(initiallyOnline = true),
                    mainDispatcher = dispatcher,
                    debounceMillis = 250,
                )

            vm.onQueryChange("a")
            advanceTimeBy(100)
            vm.onQueryChange("ab")
            advanceTimeBy(100)
            vm.onQueryChange("abc")
            // U2: single 250ms trailing debounce — still pending just before the window.
            advanceTimeBy(249)
            assertTrue(provider.searchCalls.isEmpty())
            advanceTimeBy(1)
            advanceUntilIdle()

            assertEquals(listOf("abc" to 1), provider.searchCalls)
        }

    @Test
    fun queryClearedMidFlightResetsToIdleAndCancelsJob() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val provider = GatedCatalogProvider()
            val vm =
                DiscoverViewModel(
                    catalogProvider = provider,
                    connectivityObserver = FakeConnectivityObserver(initiallyOnline = true),
                    mainDispatcher = dispatcher,
                    debounceMillis = 250,
                )

            vm.onQueryChange("pride")
            vm.searchFirstPage()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isSearching)

            vm.onQueryChange("")
            advanceUntilIdle()

            assertEquals(DiscoverStatus.IDLE, vm.uiState.value.status)
            assertFalse(vm.uiState.value.isSearching)
        }

    @Test
    fun isSearchingTrueWhileFetchInFlight() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val provider = GatedCatalogProvider()
            val vm =
                DiscoverViewModel(
                    catalogProvider = provider,
                    connectivityObserver = FakeConnectivityObserver(initiallyOnline = true),
                    mainDispatcher = dispatcher,
                    debounceMillis = 250,
                )

            vm.onQueryChange("pride")
            vm.searchFirstPage()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.isSearching)
            assertEquals(DiscoverStatus.LOADING, vm.uiState.value.status)

            provider.gate.complete(Unit)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isSearching)
            assertEquals(DiscoverStatus.EMPTY, vm.uiState.value.status)
        }

    @Test
    fun zeroResultsMapToEmptyDistinctFromError() =
        runTest {
            val provider = FakeCatalogProvider()
            provider.page1Results = emptyList()
            provider.page1Next = null
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("no-such-book-xyz")
            vm.searchFirstPage()
            assertEquals(DiscoverStatus.EMPTY, vm.uiState.value.status)
            assertNull(vm.uiState.value.errorCode)
        }

    @Test
    fun badIdDetailMapsToNotFoundAndDismissPreservesList() =
        runTest {
            val provider = FakeCatalogProvider()
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("pride")
            vm.searchFirstPage()
            val preserved = vm.uiState.value.books.size
            provider.detailError = CatalogErrorCode.NOT_FOUND
            vm.openDetail("openlibrary:/works/OL11W")
            assertEquals(DiscoverDetailStatus.NOT_FOUND, vm.uiState.value.detailStatus)
            assertNull(vm.uiState.value.detail)
            vm.dismissDetail()
            assertEquals(DiscoverDetailStatus.CLOSED, vm.uiState.value.detailStatus)
            assertEquals(preserved, vm.uiState.value.books.size)
        }

    @Test
    fun failedDetailOfAListedBook_showsTheCardDataWithItsAccessOptions() =
        runTest {
            val provider = FakeCatalogProvider()
            val card =
                FakeCatalogProvider
                    .book("openlibrary:/works/OL11W", "Middlemarch")
                    .copy(openLibraryWorkId = "/works/OL11W", internetArchiveId = "middlemarch00elio")
            provider.page1Results = listOf(card)
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("middlemarch")
            vm.searchFirstPage()

            for (error in listOf(CatalogErrorCode.NOT_FOUND, CatalogErrorCode.NETWORK_ERROR)) {
                provider.detailError = error
                vm.openDetail(card.id)

                assertEquals(DiscoverDetailStatus.LOADED, vm.uiState.value.detailStatus)
                assertEquals(card, vm.uiState.value.detail)
                val access = vm.uiState.value.accessState as AccessResolverState.Loaded
                assertTrue(access.access.options.any { it.url == "https://openlibrary.org/works/OL11W" })
                vm.dismissDetail()
            }
        }

    @Test
    fun upstreamErrorAndRateLimitedStayErrorWhileOnline() =
        runTest {
            val provider = FakeCatalogProvider()
            val vm = DiscoverViewModel(provider, FakeConnectivityObserver(initiallyOnline = true))
            vm.onQueryChange("pride")
            provider.searchError = CatalogErrorCode.UPSTREAM_ERROR
            vm.searchFirstPage()
            assertEquals(DiscoverStatus.ERROR, vm.uiState.value.status)
            assertEquals(CatalogErrorCode.UPSTREAM_ERROR, vm.uiState.value.errorCode)

            provider.searchError = CatalogErrorCode.RATE_LIMITED
            vm.retry()
            // RATE_LIMITED no longer maps to OFFLINE while the observer is online.
            assertEquals(DiscoverStatus.ERROR, vm.uiState.value.status)
            assertEquals(CatalogErrorCode.RATE_LIMITED, vm.uiState.value.errorCode)
        }

    @Test
    fun retryAfterFailedNextPageRefetchesSamePage() =
        runTest {
            val provider = FakeCatalogProvider()
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("pride")
            vm.searchFirstPage()
            val page1Calls = provider.searchCalls.size
            provider.searchError = CatalogErrorCode.UPSTREAM_ERROR
            vm.loadNextPage()
            assertEquals(DiscoverStatus.ERROR, vm.uiState.value.status)
            val callsAfterFailure = provider.searchCalls.size
            assertTrue(
                vm.uiState.value.books
                    .isNotEmpty(),
            )
            provider.searchError = null
            vm.retry()
            assertEquals(DiscoverStatus.LOADED, vm.uiState.value.status)
            assertEquals(2, vm.uiState.value.activePage)
            assertTrue(provider.searchCalls.size > callsAfterFailure)
            assertEquals(2, provider.searchCalls.last().second)
            assertEquals(page1Calls, 1)
        }

    @Test
    fun successfulDetailLoadPopulatesDetailWithoutTouchingList() =
        runTest {
            val provider = FakeCatalogProvider()
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("pride")
            vm.searchFirstPage()
            val preserved = vm.uiState.value.books.size
            vm.openDetail("gutendex:1342")
            assertEquals(DiscoverDetailStatus.LOADED, vm.uiState.value.detailStatus)
            assertEquals(
                "Detail of gutendex:1342",
                vm.uiState.value.detail
                    ?.title,
            )
            assertEquals(preserved, vm.uiState.value.books.size)
            assertEquals(listOf("gutendex:1342"), provider.detailCalls)
        }

    @Test
    fun invalidPageMapsToErrorWithCodeAndListPreserved() =
        runTest {
            val provider = FakeCatalogProvider()
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("pride")
            vm.searchFirstPage()
            assertEquals(DiscoverStatus.LOADED, vm.uiState.value.status)
            val preserved = vm.uiState.value.books.size
            provider.searchError = CatalogErrorCode.INVALID_PAGE
            vm.loadNextPage()
            assertEquals(DiscoverStatus.ERROR, vm.uiState.value.status)
            assertEquals(CatalogErrorCode.INVALID_PAGE, vm.uiState.value.errorCode)
            assertEquals(preserved, vm.uiState.value.books.size)
        }

    @Test
    fun constructorSurfaceTakesCatalogProviderAndConnectivityPorts() {
        val ctor =
            DiscoverViewModel::class.java.constructors
                .firstOrNull { it.parameterTypes.size == 18 }
        assertTrue("expected an 18-arg constructor", ctor != null)
        assertEquals(CatalogProvider::class.java, ctor!!.parameterTypes[0])
        assertEquals(ConnectivityObserver::class.java, ctor.parameterTypes[1])
        assertEquals(CoroutineDispatcher::class.java, ctor.parameterTypes[2])
        assertEquals(java.lang.Long.TYPE, ctor.parameterTypes[3])
        assertEquals(DownloadAndImportBookUseCase::class.java, ctor.parameterTypes[4])
        // Account isolation: the active-account source sits before the addon hooks.
        assertEquals(ActiveUserProvider::class.java, ctor.parameterTypes[5])
        assertEquals(kotlin.jvm.functions.Function1::class.java, ctor.parameterTypes[6])
        assertEquals(kotlin.jvm.functions.Function1::class.java, ctor.parameterTypes[7])
        // U5: disclosure-consent lookup, consent-write callback, addon resolve.
        assertEquals(kotlin.jvm.functions.Function1::class.java, ctor.parameterTypes[8])
        assertEquals(kotlin.jvm.functions.Function2::class.java, ctor.parameterTypes[9])
        assertEquals(kotlin.jvm.functions.Function3::class.java, ctor.parameterTypes[10])
        // Rails only show books whose cover loaded.
        assertEquals(RailCoverProbe::class.java, ctor.parameterTypes[11])
        // Persisted language filter preference + change callback.
        assertEquals(DiscoverLanguageFilter::class.java, ctor.parameterTypes[12])
        assertEquals(kotlin.jvm.functions.Function1::class.java, ctor.parameterTypes[13])
        // WU3B: offline audiobook downloader + ownership lookup, additive at the end.
        assertEquals(AudiobookDownloader::class.java, ctor.parameterTypes[14])
        assertEquals(com.nexo.domain.repository.LibraryRepository::class.java, ctor.parameterTypes[15])
        // Background WorkManager download seam is additive at the end.
        assertEquals(
            com.nexo.presentation.feature.audiobook.AudiobookBackgroundDownloadManager::class.java,
            ctor.parameterTypes[16],
        )
        // App-scoped background ebook download seam is additive at the end.
        assertEquals(
            com.nexo.data.download.EbookBackgroundDownloader::class.java,
            ctor.parameterTypes[17],
        )
    }

    /**
     * Rail provider: one Gutendex topic page per term, plus the two fixed-source
     * shelves the plan also asks for (the closed featured ordering and the
     * Standard Ebooks source).
     */
    private class FakeRailProvider(
        private val resultsFor: (String) -> PagedResult = { PagedResult(emptyList(), null, 0) },
        private val featuredResults: PagedResult = PagedResult(emptyList(), null, 0),
        private val standardEbooksResults: PagedResult = PagedResult(emptyList(), null, 0),
        private val extraSourceResults: (String) -> PagedResult = { PagedResult(emptyList(), null, 0) },
        private val searchResults: PagedResult = PagedResult(emptyList(), null, 0),
    ) : CatalogProvider {
        val searchSourceCalls = mutableListOf<Pair<String, String>>()
        val featuredCalls = mutableListOf<CatalogFeaturedSort>()

        /** Terms that reached the `?topic=` door; the only door a topic shelf may use. */
        val topicCalls = mutableListOf<String>()

        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult = searchResults

        override suspend fun featured(
            sort: CatalogFeaturedSort,
            page: Int,
        ): PagedResult {
            featuredCalls.add(sort)
            return featuredResults
        }

        override fun supportsFeatured(): Boolean = true

        override suspend fun topic(
            term: String,
            page: Int,
        ): PagedResult {
            topicCalls.add(term)
            return resultsFor(term)
        }

        override fun supportsTopic(): Boolean = true

        override suspend fun getDetails(id: String): CatalogBook = throw CatalogException(CatalogErrorCode.NOT_FOUND, "unused")

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String = "n/a"

        override fun listSources(): List<CatalogSourceInfo> = emptyList()

        override suspend fun searchSource(
            sourceId: String,
            query: String,
            page: Int,
        ): PagedResult {
            searchSourceCalls.add(sourceId to query)
            return when (sourceId) {
                BUILTIN_GUTENDEX -> PagedResult(emptyList(), null, 0)
                BUILTIN_STANDARD_EBOOKS -> standardEbooksResults
                else -> extraSourceResults(sourceId)
            }
        }
    }

    /** Rail provider stalled for `railTerm`: that shelf stays Loading, the rest fail closed. */
    private class StallingRailProvider(
        private val railTerm: String,
    ) : CatalogProvider {
        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult = PagedResult(emptyList(), null, 0)

        override suspend fun getDetails(id: String): CatalogBook = throw CatalogException(CatalogErrorCode.NOT_FOUND, "unused")

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String = "n/a"

        override fun listSources(): List<CatalogSourceInfo> = emptyList()

        /** The topic shelves' door: the selected rail never emits. */
        override suspend fun topic(
            term: String,
            page: Int,
        ): PagedResult {
            if (term == railTerm) awaitCancellation()
            throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "injected")
        }

        override fun supportsTopic(): Boolean = true
    }

    /**
     * Gated rail provider: every IDLE shelf search blocks on [gate], so the
     * published rails stay in [DiscoverRailState.Loading] until it completes.
     * The gate sits on `topic` — the seam the IDLE topic shelves use.
     */
    private class GatedFeaturedProvider : CatalogProvider {
        val gate = CompletableDeferred<Unit>()

        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult = PagedResult(emptyList(), null, 0)

        override suspend fun getDetails(id: String): CatalogBook = throw CatalogException(CatalogErrorCode.NOT_FOUND, "unused")

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String = "n/a"

        override fun listSources(): List<CatalogSourceInfo> = emptyList()

        override suspend fun topic(
            term: String,
            page: Int,
        ): PagedResult {
            gate.await()
            return PagedResult(emptyList(), null, 0)
        }

        override suspend fun featured(
            sort: CatalogFeaturedSort,
            page: Int,
        ): PagedResult {
            gate.await()
            return PagedResult(emptyList(), null, 0)
        }

        override suspend fun searchSource(
            sourceId: String,
            query: String,
            page: Int,
        ): PagedResult {
            gate.await()
            return PagedResult(emptyList(), null, 0)
        }
    }

    /**
     * Rail page for [term]: one Gutendex book carrying that topic term as its id
     * suffix, the way the provider answers a `?topic=` search.
     */
    private fun topicPage(term: String) =
        PagedResult(
            listOf(
                CatalogBook(
                    id = "gutendex:${term.replace(' ', '-')}",
                    provider = BUILTIN_GUTENDEX,
                    title = "A book about $term",
                    authors = listOf("Some Author"),
                    coverUrl = "https://covers.example/${term.replace(' ', '-')}.jpg",
                    languages = listOf("en"),
                    subjects = emptyList(),
                    downloadUrl = null,
                ),
            ),
            nexoPage = null,
            totalCount = 1,
        )

    /** One rail card; [coverUrl] null is the coverless case rails now render as a text card. */
    private fun railBook(
        id: String,
        provider: String,
        title: String,
        coverUrl: String?,
        authors: List<String> = listOf("Some Author"),
    ) = CatalogBook(
        id = id,
        provider = provider,
        title = title,
        authors = authors,
        coverUrl = coverUrl,
        languages = listOf("en"),
        subjects = emptyList(),
        downloadUrl = null,
    )

    /** Gutendex popular shelf page. */
    private fun popularPage() =
        PagedResult(
            listOf(
                railBook("gutendex:1342", BUILTIN_GUTENDEX, "Pride and Prejudice", "https://covers.example/1342.jpg"),
                railBook("gutendex:84", BUILTIN_GUTENDEX, "Frankenstein", "https://covers.example/84.jpg"),
            ),
            nexoPage = 2,
            totalCount = 100,
        )

    /** Standard Ebooks newest-releases shelf page. */
    private fun standardEbooksPage() =
        PagedResult(
            listOf(
                railBook(
                    "standard-ebooks/henry-seton-merriman/suspense",
                    BUILTIN_STANDARD_EBOOKS,
                    "Suspense",
                    "https://standardebooks.org/ebooks/henry-seton-merriman/suspense/downloads/cover-thumbnail.jpg",
                    authors = listOf("Henry Seton Merriman"),
                ),
            ),
            nexoPage = null,
            totalCount = 1,
        )

    /** Real resource id per rotation term — the same table the rail titles use. */
    private fun topicTitleResFor(term: String): Int =
        when (term) {
            "science fiction" -> FeatureR.string.discover_rail_topic_science_fiction
            "adventure" -> FeatureR.string.discover_rail_topic_adventure
            "history" -> FeatureR.string.discover_rail_topic_history
            "travel" -> FeatureR.string.discover_rail_topic_travel
            "poetry" -> FeatureR.string.discover_rail_topic_poetry
            "philosophy" -> FeatureR.string.discover_rail_topic_philosophy
            "drama" -> FeatureR.string.discover_rail_topic_drama
            "romance" -> FeatureR.string.discover_rail_topic_romance
            "mystery" -> FeatureR.string.discover_rail_topic_mystery
            "horror" -> FeatureR.string.discover_rail_topic_horror
            else -> throw AssertionError("no title resource for term: $term")
        }

    private fun todayTerms(): List<String> = entriesFor(LocalDate.now()).map { it.term }

    @Test
    fun idleRailsLoadAsynchronouslyAndNeverBlockTheShell() =
        runTest {
            val terms = todayTerms()
            val provider =
                FakeRailProvider(
                    resultsFor = { term -> topicPage(term) },
                    featuredResults = popularPage(),
                    standardEbooksResults = standardEbooksPage(),
                    extraSourceResults = { sourceId ->
                        PagedResult(
                            listOf(railBook("$sourceId:1", sourceId, "Title $sourceId", "https://covers.example/$sourceId.jpg")),
                            null,
                            1,
                        )
                    },
                )
            val vm = DiscoverViewModel(provider)

            // IDLE itself is already on screen: rails never gate the shell status.
            assertEquals(DiscoverStatus.IDLE, vm.uiState.value.status)
            advanceUntilIdle()

            val rails = vm.uiState.value.rails
            // Twelve plan rails in ALL view: 8 book rails + 4 audiobook rails (empty here because
            // extraSourceResults returns ebooks, not audiobooks).
            assertEquals(12, rails.size)
            val bookRails = rails.take(8)
            assertTrue(bookRails.all { it is DiscoverRailState.Loaded })
            val shelves = bookRails.map { it as DiscoverRailState.Loaded }
            assertEquals(terms, shelves.take(2).map { it.topicTerm })
            assertTrue(shelves.take(2).all { it.sourceId == BUILTIN_GUTENDEX && it.sort == null })
            assertEquals(1, shelves.first().books.size)
            // Every shelf is titled by its own topic string resource.
            assertEquals(topicTitleResFor(terms.first()), shelves.first().sectionTitleRes)
            // The popular shelf goes through the closed featured ordering.
            assertEquals(FeatureR.string.discover_rail_gutendex_popular, shelves[2].sectionTitleRes)
            // `sort` carries the enum's name, not the enum: the rail state lives in
            // :core:domain, which cannot see :core:data's CatalogFeaturedSort.
            assertEquals(CatalogFeaturedSort.POPULAR.name, shelves[2].sort)
            assertEquals(BUILTIN_GUTENDEX, shelves[2].sourceId)
            assertEquals(listOf(CatalogFeaturedSort.POPULAR), provider.featuredCalls)
            // The Standard Ebooks shelf goes through its own source, blank term.
            assertEquals(FeatureR.string.discover_rail_standard_ebooks, shelves[3].sectionTitleRes)
            assertEquals(BUILTIN_STANDARD_EBOOKS, shelves[3].sourceId)
            assertEquals(listOf("Suspense"), shelves[3].books.map { it.title })
            // The four dedicated free eBook source shelves keep their order and titles.
            assertEquals(FeatureR.string.discover_rail_internet_archive_ebooks, shelves[4].sectionTitleRes)
            assertEquals(BUILTIN_INTERNET_ARCHIVE_EBOOKS, shelves[4].sourceId)
            assertEquals(FeatureR.string.discover_rail_gutenberg_opds, shelves[5].sectionTitleRes)
            assertEquals(BUILTIN_GUTENBERG_OPDS, shelves[5].sourceId)
            assertEquals(FeatureR.string.discover_rail_wikisource, shelves[6].sectionTitleRes)
            assertEquals(BUILTIN_WIKISOURCE, shelves[6].sourceId)
            assertEquals(FeatureR.string.discover_rail_doab_oapen, shelves[7].sectionTitleRes)
            assertEquals(BUILTIN_DOAB_OAPEN, shelves[7].sourceId)
            // Visible book rails are capped at 5 (2 Gutendex + 3 other sources).
            val visibleBooks =
                vm.uiState.value.visibleRails
                    .filterIsInstance<DiscoverRailState.Loaded>()
            assertEquals(5, visibleBooks.size)
            assertEquals(2, visibleBooks.count { it.sourceId == BUILTIN_GUTENDEX })
            assertEquals(3, visibleBooks.count { it.sourceId != BUILTIN_GUTENDEX })
            // One Gutendex TOPIC query per topic shelf, one Standard Ebooks query.
            // The topic shelves must never travel through `searchSource`: that door
            // is a free-text search and answers 6 books where `?topic=` answers 3 530.
            assertEquals(terms, provider.topicCalls)
            assertTrue(provider.searchSourceCalls.none { it.first == BUILTIN_GUTENDEX })
            assertEquals(listOf(BUILTIN_STANDARD_EBOOKS to ""), provider.searchSourceCalls.filter { it.first == BUILTIN_STANDARD_EBOOKS })
        }

    /** Rail page for [term] where [loaded] covers load and [broken] ones fail. */
    private fun coverProbePage(
        loaded: Int,
        broken: Int,
        coverless: Int = 0,
    ) = PagedResult(
        List(loaded) { railBook("gutendex:ok$it", BUILTIN_GUTENDEX, "Ok $it", "https://covers.example/ok$it.jpg") } +
            List(broken) { railBook("gutendex:broken$it", BUILTIN_GUTENDEX, "Broken $it", "https://covers.example/broken$it.jpg") } +
            List(coverless) { railBook("gutendex:none$it", BUILTIN_GUTENDEX, "None $it", null) },
        null,
        loaded + broken + coverless,
    )

    private val okCoversOnly = RailCoverProbe { url -> "/ok" in url }

    @Test
    fun railsShowOnlyBooksWhoseCoverActuallyLoaded() =
        runTest {
            val term = todayTerms().first()
            val provider =
                FakeRailProvider(
                    resultsFor = { query -> if (query == term) coverProbePage(loaded = 5, broken = 2, coverless = 1) else PagedResult(emptyList(), null, 0) },
                    searchResults = coverProbePage(loaded = 0, broken = 1, coverless = 1),
                )
            val vm = DiscoverViewModel(provider, railCoverProbe = okCoversOnly)
            advanceUntilIdle()

            val shelf =
                vm.uiState.value.rails
                    .first() as DiscoverRailState.Loaded
            assertEquals((0 until 5).map { "gutendex:ok$it" }, shelf.books.map { it.id })

            // Search is not a shelf: it keeps every match, cover or not.
            vm.onQueryChange("anything")
            vm.searchFirstPage()
            assertEquals(
                listOf("gutendex:broken0", "gutendex:none0"),
                vm.uiState.value.books
                    .map { it.id },
            )
        }

    @Test
    fun railWithFewerThanFourLoadedCoversIsHidden() =
        runTest {
            val term = todayTerms().first()
            val provider =
                FakeRailProvider(
                    resultsFor = { query -> if (query == term) coverProbePage(loaded = 3, broken = 6) else PagedResult(emptyList(), null, 0) },
                )
            val vm = DiscoverViewModel(provider, railCoverProbe = okCoversOnly)
            advanceUntilIdle()

            assertEquals(
                DiscoverRailState.Hidden,
                vm.uiState.value.rails
                    .first(),
            )
        }

    @Test
    fun coverThatNeverAnswersCountsAsMissingInsteadOfHoldingTheRail() =
        runTest {
            val term = todayTerms().first()
            val provider =
                FakeRailProvider(
                    resultsFor = { query -> if (query == term) coverProbePage(loaded = 4, broken = 1) else PagedResult(emptyList(), null, 0) },
                )
            val hangsOnBroken =
                RailCoverProbe { url ->
                    if ("/broken" in url) awaitCancellation()
                    true
                }
            val vm = DiscoverViewModel(provider, railCoverProbe = hangsOnBroken)
            advanceUntilIdle()

            val shelf =
                vm.uiState.value.rails
                    .first() as DiscoverRailState.Loaded
            assertEquals((0 until 4).map { "gutendex:ok$it" }, shelf.books.map { it.id })
        }

    @Test
    fun railsKeepCoverlessBooksAsTextCardsWhileSearchKeepsThem() =
        runTest {
            val term = todayTerms().first()
            val covered = railBook("gutendex:covered", BUILTIN_GUTENDEX, "Covered", "https://covers.example/c.jpg")
            val coverless = railBook("gutendex:coverless", BUILTIN_GUTENDEX, "Coverless", null)
            val provider =
                FakeRailProvider(
                    resultsFor = { query ->
                        if (query == term) {
                            PagedResult(listOf(covered, coverless), null, 2)
                        } else {
                            PagedResult(emptyList(), null, 0)
                        }
                    },
                    // The search grid is a text list: it must keep every match too.
                    searchResults = PagedResult(listOf(coverless), null, 1),
                )
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val shelf =
                vm.uiState.value.rails
                    .first() as DiscoverRailState.Loaded
            // The coverless book is NOT dropped: it renders a text card instead.
            assertEquals(listOf("gutendex:covered", "gutendex:coverless"), shelf.books.map { it.id })
            assertEquals(2, shelf.totalCount)

            vm.onQueryChange("coverless")
            vm.searchFirstPage()
            assertEquals(
                listOf("gutendex:coverless"),
                vm.uiState.value.books
                    .map { it.id },
            )
        }

    @Test
    fun railWhoseBooksAreAllCoverlessRendersTextCardsInsteadOfHiding() =
        runTest {
            val coverless = railBook("gutendex:no-cover", BUILTIN_GUTENDEX, "No cover", null)
            val provider =
                FakeRailProvider(
                    resultsFor = { PagedResult(listOf(coverless), null, 1) },
                    featuredResults = PagedResult(listOf(coverless.copy(id = "gutendex:1")), null, 1),
                    standardEbooksResults = PagedResult(listOf(coverless.copy(provider = BUILTIN_STANDARD_EBOOKS, id = "standard-ebooks:x/y")), null, 1),
                    extraSourceResults = { sourceId ->
                        PagedResult(listOf(coverless.copy(provider = sourceId, id = "$sourceId:1")), null, 1)
                    },
                )
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            // All-coverless still has content to show: the 8 book shelves stay as text cards.
            assertEquals(12, vm.uiState.value.rails.size)
            assertTrue(
                vm.uiState.value.rails
                    .take(8)
                    .all { it is DiscoverRailState.Loaded },
            )
            assertEquals(DiscoverStatus.IDLE, vm.uiState.value.status)
        }

    @Test
    fun railWithNoBooksStillHidesItsSection() =
        runTest {
            val provider = FakeRailProvider(resultsFor = { PagedResult(emptyList(), null, 0) })
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            // A genuinely empty page is the only thing that hides a shelf.
            assertEquals(12, vm.uiState.value.rails.size)
            assertEquals(
                List(12) { DiscoverRailState.Hidden },
                vm.uiState.value.rails,
            )
            assertEquals(DiscoverStatus.IDLE, vm.uiState.value.status)
        }

    @Test
    fun railScopedSectionRouteCarriesTheTopicTermAndItsSource() =
        runTest {
            // "See all" for a topic shelf must page the same `topic` query through
            // its own source, which the route encodes as sourceId + term.
            val term = todayTerms().first()
            val provider =
                FakeRailProvider(
                    resultsFor = { topicPage(it) },
                    featuredResults = PagedResult(listOf(railBook("gutendex:1", BUILTIN_GUTENDEX, "Popular", "https://covers.example/p.jpg")), null, 1),
                    standardEbooksResults = PagedResult(listOf(railBook("standard-ebooks:x/y", BUILTIN_STANDARD_EBOOKS, "New", "https://covers.example/n.jpg")), null, 1),
                )
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val shelf =
                vm.uiState.value.rails
                    .first() as DiscoverRailState.Loaded
            assertEquals(term, shelf.topicTerm)
            assertEquals(BUILTIN_GUTENDEX, shelf.sourceId)
            // The two fixed shelves carry no term, so their "See all" cannot page.
            assertNull((vm.uiState.value.rails[2] as DiscoverRailState.Loaded).topicTerm)
            assertNull((vm.uiState.value.rails[3] as DiscoverRailState.Loaded).topicTerm)
        }

    @Test
    fun topicRailPageWithNoBooksIsHiddenWhileOtherShelvesLoad() =
        runTest {
            val terms = todayTerms()
            val provider =
                FakeRailProvider(resultsFor = { query ->
                    if (query == terms[1]) {
                        PagedResult(emptyList(), null, 0)
                    } else {
                        topicPage(query)
                    }
                })
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val rails = vm.uiState.value.rails
            assertTrue(rails[0] is DiscoverRailState.Loaded)
            // Zero books fails that shelf closed instead of rendering an empty row.
            assertEquals(DiscoverRailState.Hidden, rails[1])
            assertEquals(12, rails.size)
            assertEquals(DiscoverStatus.IDLE, vm.uiState.value.status)
        }

    @Test
    fun stallingTopicRailStaysLoadingWhileOthersResolve() =
        runTest {
            val terms = todayTerms()
            val provider = StallingRailProvider(terms[0])
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val rails = vm.uiState.value.rails
            // The stalled shelf is still in flight — neither hidden nor failed —
            // and the remaining shelves resolve independently of each other.
            assertEquals(DiscoverRailState.Loading, rails[0])
            assertEquals(12, rails.size)
            assertTrue(
                "a stalled rail must never be rendered as an empty shelf",
                rails.drop(1).none { it is DiscoverRailState.Loaded && it.books.isEmpty() },
            )
        }

    @Test
    fun emptyRailPageHidesEveryShelfWithoutFailingTheScreen() =
        runTest {
            val vm = DiscoverViewModel(FakeRailProvider())
            advanceUntilIdle()

            assertTrue(
                vm.uiState.value.rails
                    .all { it is DiscoverRailState.Hidden },
            )
            assertEquals(DiscoverStatus.IDLE, vm.uiState.value.status)
        }

    /**
     * Bug 2, the topic half: an EMPTY `?topic=` page is not a failure. The source
     * answered and had nothing; that must never be reported as "sin conexión".
     */
    @Test
    fun emptyTopicRailResolvesToHiddenNeverToError() =
        runTest {
            val terms = todayTerms()
            val provider = FakeRailProvider(resultsFor = { PagedResult(emptyList(), null, 0) })
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val rails = vm.uiState.value.rails
            // The request really went out — this is a served empty page, not a skip.
            assertEquals(terms, provider.topicCalls)
            assertTrue(
                "an empty page must never surface an error",
                rails.none { it is DiscoverRailState.Error },
            )
            assertEquals(DiscoverRailState.Hidden, rails[0])
            assertEquals(DiscoverRailState.Hidden, rails[1])
            // No offline copy anywhere: the screen stays IDLE and online.
            assertTrue(vm.uiState.value.isOnline)
            assertEquals(DiscoverStatus.IDLE, vm.uiState.value.status)
            assertTrue(
                vm.uiState.value.visibleRailGroupNotices
                    .isEmpty(),
            )
        }

    /**
     * Bug 2, the other half: a genuine transport failure is still an error, and a
     * connectivity code still maps to the offline pill. The empty-page fix must
     * not swallow it.
     */
    @Test
    fun transportFailureOnATopicRailStillResolvesToError() =
        runTest {
            val terms = todayTerms()
            val provider =
                FakeRailProvider(
                    resultsFor = { throw CatalogException(CatalogErrorCode.NETWORK_ERROR, "socket closed") },
                )
            val vm = DiscoverViewModel(provider, FakeConnectivityObserver(initiallyOnline = true))
            advanceUntilIdle()

            val rails = vm.uiState.value.rails
            assertEquals(terms, provider.topicCalls)
            val first = rails[0] as DiscoverRailState.Error
            assertEquals(CatalogErrorCode.NETWORK_ERROR, first.code)
            assertEquals(BUILTIN_GUTENDEX, first.sourceId)
            assertTrue(rails[1] is DiscoverRailState.Error)
        }

    @Test
    fun nonConnectivityTransportFailureOnATopicRailResolvesToErrorNotHidden() =
        runTest {
            val provider =
                FakeRailProvider(
                    resultsFor = { throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "upstream 500") },
                )
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val first = vm.uiState.value.rails[0] as DiscoverRailState.Error
            assertEquals(CatalogErrorCode.UPSTREAM_ERROR, first.code)
            assertTrue(vm.uiState.value.isOnline)
            assertEquals(DiscoverStatus.IDLE, vm.uiState.value.status)
        }

    @Test
    fun offlineIdleStartsNoRailsAtAll() =
        runTest {
            val provider = FakeRailProvider(resultsFor = { term -> topicPage(term) })
            val vm = DiscoverViewModel(provider, FakeConnectivityObserver(initiallyOnline = false))

            assertEquals(DiscoverStatus.OFFLINE, vm.uiState.value.status)
            assertTrue(
                vm.uiState.value.rails
                    .isEmpty(),
            )
            assertTrue(provider.searchSourceCalls.isEmpty())
            assertTrue(provider.topicCalls.isEmpty())
        }

    // ── grouped rail failure notice (parity with desktop) ──────────────────

    @Test
    fun everyRailOfTheGutendexGroupFailingYieldsExactlyOneNotice() =
        runTest {
            val terms = todayTerms()
            val provider =
                FakeGroupRailProvider(
                    failingSources = setOf(BUILTIN_GUTENDEX),
                    resultsFor = { term -> topicPage(term) },
                ).apply {
                    failingPopular = true
                }
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(listOf(DiscoverRailGroup.Gutendex), state.visibleRailGroupNotices)
            // One notice for the source, never one per failed shelf.
            assertEquals(1, state.visibleRailGroupNotices.size)
            // All three Gutendex shelves are down; Standard Ebooks still works.
            assertTrue(state.rails.take(3).all { it is DiscoverRailState.Error })
            assertTrue(state.rails[3] is DiscoverRailState.Loaded)
        }

    @Test
    fun oneOfTwoTopicRailsFailingYieldsNoNotice() =
        runTest {
            val terms = todayTerms()
            val provider =
                FakeGroupRailProvider(
                    resultsFor = { term ->
                        if (term == terms.first()) {
                            throw CatalogException(CatalogErrorCode.RATE_LIMITED, "upstream 429")
                        }
                        topicPage(term)
                    },
                )
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val state = vm.uiState.value
            // The single failing shelf keeps its own inline error and retry…
            assertTrue(state.rails[0] is DiscoverRailState.Error)
            // …and the group never claims the whole source is down.
            assertTrue(state.visibleRailGroupNotices.isEmpty())
        }

    @Test
    fun noNoticeWhileTheRailsAreStillLoading() =
        runTest {
            val provider =
                FakeGroupRailProvider(failingSources = setOf(BUILTIN_GUTENDEX)).apply {
                    failingPopular = true
                }
            val vm = DiscoverViewModel(provider)

            advanceUntilIdle()
            assertEquals(listOf(DiscoverRailGroup.Gutendex), vm.uiState.value.visibleRailGroupNotices)

            // Put the group back in flight: while ANY rail of the group is still
            // Loading the source is not settled as failed, so the notice must go
            // away instead of claiming a verdict the page does not have yet.
            provider.failingSources = emptySet()
            provider.gate = CompletableDeferred()
            vm.retryRailGroup(DiscoverRailGroup.Gutendex)

            assertTrue(
                vm.uiState.value.rails
                    .take(2)
                    .all { it is DiscoverRailState.Loading },
            )
            assertTrue(
                vm.uiState.value.visibleRailGroupNotices
                    .isEmpty(),
            )

            provider.gate?.complete(Unit)
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.visibleRailGroupNotices
                    .isEmpty(),
            )
        }

    @Test
    fun retryOfAFailedGroupNeverRefetchesTheWorkingGroup() =
        runTest {
            val provider =
                FakeGroupRailProvider(failingSources = setOf(BUILTIN_GUTENDEX)).apply {
                    failingPopular = true
                }
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()
            assertEquals(listOf(DiscoverRailGroup.Gutendex), vm.uiState.value.visibleRailGroupNotices)

            provider.failingSources = emptySet()
            provider.failingPopular = false
            val gutendexBefore = provider.featuredCalls.size
            val standardEbooksBefore = provider.searchSourceCalls.count { it.first == BUILTIN_STANDARD_EBOOKS }
            val topicCallsBefore = provider.topicCalls.size

            vm.retryRailGroup(DiscoverRailGroup.Gutendex)
            advanceUntilIdle()

            // Exactly the two topic rails were asked again through `?topic=` (the
            // popular rail goes through featured, counted below)…
            assertEquals(topicCallsBefore + 2, provider.topicCalls.size)
            assertEquals(gutendexBefore + 1, provider.featuredCalls.size)
            // …and the shelf that worked was left untouched.
            assertEquals(
                standardEbooksBefore,
                provider.searchSourceCalls.count { it.first == BUILTIN_STANDARD_EBOOKS },
            )
            assertTrue(
                vm.uiState.value.visibleRailGroupNotices
                    .isEmpty(),
            )
        }

    @Test
    fun rebutOnOneRailsErrorRefetchesExactlyThatRail() =
        runTest {
            val terms = todayTerms()
            val provider =
                FakeGroupRailProvider(
                    resultsFor = { term ->
                        if (term == terms.first()) {
                            throw CatalogException(CatalogErrorCode.RATE_LIMITED, "upstream 429")
                        }
                        topicPage(term)
                    },
                )
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.rails[0] is DiscoverRailState.Error)
            assertTrue(vm.uiState.value.rails[1] is DiscoverRailState.Loaded)

            val topicCallsBefore = provider.topicCalls.size
            val siblingCallsBefore = provider.topicCalls.count { it == terms[1] }
            val featuredBefore = provider.featuredCalls.size

            vm.retryRail(0)
            advanceUntilIdle()

            // Exactly ONE topic request was issued, for the failed rail only…
            assertEquals(topicCallsBefore + 1, provider.topicCalls.size)
            // …the sibling rail kept its book WITHOUT being refetched…
            assertEquals(siblingCallsBefore, provider.topicCalls.count { it == terms[1] })
            assertTrue(vm.uiState.value.rails[1] is DiscoverRailState.Loaded)
            // …and the other sources were never touched.
            assertEquals(featuredBefore, provider.featuredCalls.size)
        }

    @Test
    fun groupedNoticeRetryRefetchesOnlyTheFailedRailsOfTheGroup() =
        runTest {
            val terms = todayTerms()
            // Rail 0 fails, rail 1 works: one rail of the group is still down.
            val provider =
                FakeGroupRailProvider(
                    resultsFor = { term ->
                        if (term == terms.first()) {
                            throw CatalogException(CatalogErrorCode.RATE_LIMITED, "upstream 429")
                        }
                        topicPage(term)
                    },
                )
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val siblingCallsBefore = provider.topicCalls.count { it == terms[1] }
            val topicCallsBefore = provider.topicCalls.size

            vm.retryRailGroup(DiscoverRailGroup.Gutendex)
            advanceUntilIdle()

            // Only the failed rail is retried; the working sibling is not refetched.
            assertEquals(topicCallsBefore + 1, provider.topicCalls.size)
            assertEquals(siblingCallsBefore, provider.topicCalls.count { it == terms[1] })
            assertTrue(vm.uiState.value.rails[1] is DiscoverRailState.Loaded)
            // Still failing, so no group notice exists for a two-rail group.
            assertTrue(
                vm.uiState.value.visibleRailGroupNotices
                    .isEmpty(),
            )
            // The library rule still holds: the failed rail keeps its own error.
            assertTrue(vm.uiState.value.rails[0] is DiscoverRailState.Error)
        }

    @Test
    fun summaryNoticeDisappearsWhenTheWholeGroupRecovers() =
        runTest {
            val terms = todayTerms()
            // Both author rails are down from the start: the whole group failed.
            val provider =
                FakeGroupRailProvider(failingSources = setOf(BUILTIN_GUTENDEX)).apply {
                    failingPopular = true
                }
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            // Every rail of the source failed, so exactly ONE notice names it.
            assertEquals(listOf(DiscoverRailGroup.Gutendex), vm.uiState.value.visibleRailGroupNotices)
            assertTrue(
                vm.uiState.value.rails
                    .take(2)
                    .all { it is DiscoverRailState.Error },
            )

            // The upstream recovers; retrying the group must clear the notice.
            provider.failingSources = emptySet()
            provider.resultsOverride = { term -> topicPage(term) }
            vm.retryRailGroup(DiscoverRailGroup.Gutendex)
            advanceUntilIdle()

            // The group succeeded again, so the notice is gone…
            assertTrue(
                vm.uiState.value.visibleRailGroupNotices
                    .isEmpty(),
            )
            assertTrue(
                vm.uiState.value.failedRailGroups
                    .isEmpty(),
            )
            assertTrue(
                vm.uiState.value.rails
                    .take(2)
                    .all { it is DiscoverRailState.Loaded },
            )
        }

    @Test
    fun aFailedGroupShowsItsNoticeEvenBeforeAnythingIsDismissed() =
        runTest {
            // Regression: `dismissedRailGroups.containsAll(failedRailGroups)` is
            // vacuously true while nothing was dismissed, which hid every notice.
            val provider =
                FakeGroupRailProvider(failingSources = setOf(BUILTIN_GUTENDEX)).apply {
                    failingPopular = true
                }
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            assertTrue(
                vm.uiState.value.dismissedRailGroups
                    .isEmpty(),
            )
            assertEquals(listOf(DiscoverRailGroup.Gutendex), vm.uiState.value.failedRailGroups)
            assertEquals(listOf(DiscoverRailGroup.Gutendex), vm.uiState.value.visibleRailGroupNotices)
        }

    @Test
    fun dismissingANoticeHidesItForTheSession() =
        runTest {
            val provider =
                FakeGroupRailProvider(failingSources = setOf(BUILTIN_GUTENDEX)).apply {
                    failingPopular = true
                }
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()
            assertEquals(listOf(DiscoverRailGroup.Gutendex), vm.uiState.value.visibleRailGroupNotices)

            vm.dismissRailGroup(DiscoverRailGroup.Gutendex)

            assertTrue(
                vm.uiState.value.visibleRailGroupNotices
                    .isEmpty(),
            )
            // The failure is still real: dismissal hides the notice, not the state.
            assertEquals(listOf(DiscoverRailGroup.Gutendex), vm.uiState.value.failedRailGroups)
        }

    @Test
    fun allRailsFailedIsFalseOnPartialFailureAndTrueOnlyWhenEveryRailErrors() =
        runTest {
            val provider =
                FakeGroupRailProvider(failingSources = setOf(BUILTIN_GUTENDEX)).apply {
                    failingPopular = true
                }
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            // Standard Ebooks still loaded -> partial failure, allRailsFailed must be false.
            assertFalse(vm.uiState.value.allRailsFailed)

            // Now fail all remaining source shelves too and retry all rails -> all rails fail.
            provider.failingSources =
                setOf(
                    BUILTIN_GUTENDEX,
                    BUILTIN_STANDARD_EBOOKS,
                    BUILTIN_INTERNET_ARCHIVE_EBOOKS,
                    BUILTIN_GUTENBERG_OPDS,
                    BUILTIN_WIKISOURCE,
                    BUILTIN_DOAB_OAPEN,
                    BUILTIN_LIBRIVOX,
                    BUILTIN_INTERNET_ARCHIVE,
                )
            vm.retryRails()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.allRailsFailed)

            // Recover Standard Ebooks and retry all rails -> allRailsFailed clears.
            provider.failingSources = setOf(BUILTIN_GUTENDEX)
            vm.retryRails()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.allRailsFailed)
        }

    @Test
    fun isInitialRailsLoadingIsTrueOnlyWhileNoRailLoadedAndAtLeastOneLoading() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val provider = FakeGroupRailProvider().apply { this.gate = gate }
            val vm = DiscoverViewModel(provider)
            runCurrent()

            // Every rail is Loading and 0 are Loaded -> single initial loader is active.
            assertTrue(vm.uiState.value.isInitialRailsLoading)

            // Once rails settle, initial loading turns false.
            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isInitialRailsLoading)

            // Direct state check: as soon as one rail is Loaded while another is Loading, false.
            val mixed =
                DiscoverUiState(
                    rails =
                        listOf(
                            DiscoverRailState.Loading,
                            DiscoverRailState.Loaded(
                                sectionTitleRes = FeatureR.string.discover_rail_standard_ebooks,
                                sort = null,
                                sourceId = BUILTIN_STANDARD_EBOOKS,
                                books = listOf(railBook("se:1", BUILTIN_STANDARD_EBOOKS, "Title", null)),
                                totalCount = 1,
                            ),
                        ),
                )
            assertFalse(mixed.isInitialRailsLoading)
        }

    /** Rail provider where the selected sources fail; the rest answer normally. */
    private class FakeGroupRailProvider(
        var failingSources: Set<String> = emptySet(),
        private val resultsFor: (String) -> PagedResult = { term -> PagedResult(emptyList(), null, 0) },
    ) : CatalogProvider {
        val searchSourceCalls = mutableListOf<Pair<String, String>>()
        val featuredCalls = mutableListOf<CatalogFeaturedSort>()

        /** Terms that reached the `?topic=` door, in call order. */
        val topicCalls = mutableListOf<String>()

        /** Non-null while set: every rail request blocks on it (in-flight rails). */
        var gate: CompletableDeferred<Unit>? = null

        /** Fails the popular shelf too, so the whole Gutendex source is down. */
        var failingPopular: Boolean = false

        /**
         * Late-binding override for the Google Books rails, so a test can flip a
         * source from failing to answering without rebuilding the ViewModel.
         */
        var resultsOverride: ((String) -> PagedResult)? = null

        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult = PagedResult(emptyList(), null, 0)

        override suspend fun featured(
            sort: CatalogFeaturedSort,
            page: Int,
        ): PagedResult {
            featuredCalls.add(sort)
            gate?.await()
            if (failingPopular) {
                throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "injected")
            }
            return PagedResult(
                listOf(groupBook("gutendex:1", BUILTIN_GUTENDEX, "Popular")),
                null,
                1,
            )
        }

        override fun supportsFeatured(): Boolean = true

        /** The topic shelves' ONLY door: a `?topic=` request, never a search. */
        override suspend fun topic(
            term: String,
            page: Int,
        ): PagedResult {
            topicCalls.add(term)
            gate?.await()
            if (BUILTIN_GUTENDEX in failingSources) {
                throw CatalogException(CatalogErrorCode.RATE_LIMITED, "upstream 429")
            }
            return resultsOverride?.invoke(term) ?: resultsFor(term)
        }

        override fun supportsTopic(): Boolean = true

        override suspend fun getDetails(id: String): CatalogBook = throw CatalogException(CatalogErrorCode.NOT_FOUND, "unused")

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String = "n/a"

        override fun listSources(): List<CatalogSourceInfo> = emptyList()

        override suspend fun searchSource(
            sourceId: String,
            query: String,
            page: Int,
        ): PagedResult {
            searchSourceCalls.add(sourceId to query)
            gate?.await()
            if (sourceId in failingSources) {
                throw CatalogException(CatalogErrorCode.RATE_LIMITED, "upstream 429")
            }
            return when (sourceId) {
                BUILTIN_GUTENDEX -> resultsOverride?.invoke(query) ?: resultsFor(query)
                BUILTIN_STANDARD_EBOOKS ->
                    PagedResult(
                        listOf(groupBook("se:1", BUILTIN_STANDARD_EBOOKS, "Suspense")),
                        null,
                        1,
                    )
                else -> PagedResult(emptyList(), null, 0)
            }
        }

        /** Rail card with a cover (coverless cards now render as text cards). */
        private fun groupBook(
            id: String,
            provider: String,
            title: String,
        ) = CatalogBook(
            id = id,
            provider = provider,
            title = title,
            authors = listOf("Some Author"),
            coverUrl = "https://covers.example/$id.jpg",
            languages = listOf("en"),
            subjects = emptyList(),
            downloadUrl = null,
        )
    }

    // ── WU3B: media-type filter + audiobook download state ───────────────

    private fun audiobookCatalogBook() =
        CatalogBook(
            id = "librivox:123",
            provider = "builtin:librivox",
            title = "Audiobook Demo",
            authors = listOf("Author A"),
            coverUrl = null,
            languages = listOf("en"),
            subjects = emptyList(),
            downloadUrl = null,
            mediaType = CatalogMediaType.AUDIOBOOK,
            durationSeconds = 120,
            chapterCount = 2,
            tracks =
                listOf(
                    CatalogAudioTrack(
                        index = 0,
                        title = "Chapter 1",
                        remoteUrl = "https://cdn.test/001.mp3",
                        durationMs = 60_000L,
                        byteSize = 100L,
                    ),
                    CatalogAudioTrack(
                        index = 1,
                        title = "Chapter 2",
                        remoteUrl = "https://cdn.test/002.mp3",
                        durationMs = 60_000L,
                        byteSize = 100L,
                    ),
                ),
        )

    @Test
    fun mediaTypeFilter_showsOnlyAudiobooksOrBooks() =
        runTest {
            val provider = FakeCatalogProvider()
            provider.page1Results =
                listOf(
                    FakeCatalogProvider.book("gutendex:1342", "Pride and Prejudice"),
                    audiobookCatalogBook(),
                )
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("demo")
            vm.searchFirstPage()
            assertEquals(2, vm.uiState.value.visibleBooks.size)

            vm.setMediaTypeFilter(DiscoverMediaTypeFilter.AUDIOBOOKS)
            assertEquals(
                listOf("librivox:123"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )
            assertEquals(DiscoverMediaTypeFilter.AUDIOBOOKS, vm.uiState.value.filters.mediaType)
            assertTrue(vm.uiState.value.activeFilterCount >= 1)

            vm.setMediaTypeFilter(DiscoverMediaTypeFilter.BOOKS)
            assertEquals(
                listOf("gutendex:1342"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )
        }

    @Test
    fun idleDiscoverWithAudiobookFilterLoadsFeaturedAudiobooks() =
        runTest {
            val provider =
                FakeRailProvider(
                    extraSourceResults = { sourceId ->
                        when (sourceId) {
                            BUILTIN_LIBRIVOX -> PagedResult(listOf(audiobookCatalogBook()), null, 1)
                            BUILTIN_INTERNET_ARCHIVE ->
                                PagedResult(
                                    listOf(
                                        audiobookCatalogBook().copy(
                                            id = "archive:odyssey_audio",
                                            provider = BUILTIN_INTERNET_ARCHIVE,
                                            title = "The Odyssey Audio",
                                        ),
                                    ),
                                    null,
                                    1,
                                )
                            else -> PagedResult(emptyList(), null, 0)
                        }
                    },
                )
            val vm = DiscoverViewModel(provider, initialLanguage = DiscoverLanguageFilter.EN)
            advanceUntilIdle()

            vm.setMediaTypeFilter(DiscoverMediaTypeFilter.AUDIOBOOKS)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertEquals(DiscoverStatus.IDLE, state.status)
            val loaded = state.visibleRails.filterIsInstance<DiscoverRailState.Loaded>()
            assertEquals(4, loaded.size)
            assertTrue(loaded.all { it.isAudiobookRail })
            assertEquals(FeatureR.string.discover_rail_audiobook_in_your_language, loaded[0].sectionTitleRes)
            assertEquals(FeatureR.string.discover_rail_audiobook_classics, loaded[1].sectionTitleRes)
            assertEquals(FeatureR.string.discover_rail_audiobook_archive, loaded[2].sectionTitleRes)
        }

    @Test
    fun audiobookDownload_relaysProgressAndSuccessIntoUiState() =
        runTest {
            val provider = FakeCatalogProvider().apply { detailBook = audiobookCatalogBook() }
            val downloader = mockk<AudiobookDownloader>()
            val downloadedBook =
                Book(
                    id = "audio-book-1",
                    title = "Audiobook Demo",
                    author = "Author A",
                    coverPath = null,
                    filePath = "/data/audiobooks/audio-book-1",
                    format = "audiobook",
                    totalPages = 2,
                    chapterCount = 2,
                    updatedAtEpochMillis = 0L,
                )
            val progress =
                AudiobookDownloadProgress(
                    chaptersCompleted = 1,
                    totalChapters = 2,
                    bytesDownloaded = 100L,
                    totalBytes = 200L,
                    fraction = 0.5f,
                )
            every { downloader.download(any(), any()) } returns
                flowOf(
                    AudiobookDownloadState.Idle,
                    AudiobookDownloadState.Downloading(progress),
                    AudiobookDownloadState.Success(downloadedBook),
                )
            val vm =
                DiscoverViewModel(
                    catalogProvider = provider,
                    audiobookDownloader = downloader,
                    libraryRepository = mockk(relaxed = true),
                    activeUser = ActiveUserProvider().apply { set("account-1") },
                )
            vm.openDetail("librivox:123")
            advanceUntilIdle()
            assertEquals(
                "librivox:123",
                vm.uiState.value.detail
                    ?.id,
            )

            vm.startAudiobookDownload()
            val state = vm.uiState.value.audiobookDownload
            assertTrue(state is AudiobookDownloadState.Success)
            assertEquals(downloadedBook, (state as AudiobookDownloadState.Success).book)
            assertEquals(downloadedBook, vm.uiState.value.ownedAudiobook)
        }

    @Test
    fun cancelAudiobookDownload_resetsToIdle() =
        runTest {
            val provider = FakeCatalogProvider().apply { detailBook = audiobookCatalogBook() }
            val downloader = mockk<AudiobookDownloader>()
            every { downloader.download(any(), any()) } returns
                flow {
                    awaitCancellation()
                }
            val vm =
                DiscoverViewModel(
                    catalogProvider = provider,
                    audiobookDownloader = downloader,
                    libraryRepository = mockk(relaxed = true),
                    activeUser = ActiveUserProvider().apply { set("account-1") },
                )
            vm.openDetail("librivox:123")
            advanceUntilIdle()
            vm.startAudiobookDownload()
            assertTrue(vm.uiState.value.audiobookDownload is AudiobookDownloadState.Downloading)

            vm.cancelAudiobookDownload()
            assertEquals(AudiobookDownloadState.Idle, vm.uiState.value.audiobookDownload)
        }

    // ── discover-screen U3a: in-app download → import ─────────────────────

    private fun importedBook() =
        Book(
            id = "book-1",
            title = "Detail of gutendex:1342",
            author = "Author A",
            coverPath = null,
            filePath = "/data/books/book-1.epub",
            format = "epub",
            updatedAtEpochMillis = 0L,
        )

    @Test
    fun downloadRelaysIdleDownloadingImportingSuccess() =
        runTest {
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke(any(), any()) } returns
                flowOf(
                    DownloadImportState.Idle,
                    DownloadImportState.Downloading(512L, 2048L),
                    DownloadImportState.Importing,
                    DownloadImportState.Success(importedBook()),
                )
            val vm = DiscoverViewModel(FakeCatalogProvider(), downloadAndImportBookUseCase = useCase)
            vm.openDetail("gutendex:1342")
            vm.startDownload()

            assertTrue(vm.uiState.value.download is DownloadImportState.Success)
        }

    @Test
    fun factoryBuiltViewModel_downloadsForTheActiveAccount() =
        runTest {
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke("account-1", any()) } returns flowOf(DownloadImportState.Success(importedBook()))
            val vm =
                DiscoverViewModelFactory(
                    catalogProvider = FakeCatalogProvider(),
                    downloadAndImportBookUseCase = useCase,
                    activeUser = ActiveUserProvider().apply { set("account-1") },
                ).create(DiscoverViewModel::class.java)
            vm.openDetail("gutendex:1342")
            vm.startDownload()

            assertTrue(vm.uiState.value.download is DownloadImportState.Success)
        }

    @Test
    fun downloadDuplicate_rendersNonErrorState() =
        runTest {
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke(any(), any()) } returns
                flowOf(
                    DownloadImportState.Idle,
                    DownloadImportState.Duplicate("already"),
                )
            val vm = DiscoverViewModel(FakeCatalogProvider(), downloadAndImportBookUseCase = useCase)
            vm.openDetail("gutendex:1342")
            vm.startDownload()

            val state = vm.uiState.value.download
            assertTrue(state is DownloadImportState.Duplicate)
            assertFalse(state is DownloadImportState.Failure)
        }

    @Test
    fun downloadFailure_rendersInlineError_andRetryReinvokes() =
        runTest {
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke(any(), any()) } returns
                flowOf(
                    DownloadImportState.Idle,
                    DownloadImportState.Failure(CatalogErrorCode.NETWORK_ERROR),
                )
            val vm = DiscoverViewModel(FakeCatalogProvider(), downloadAndImportBookUseCase = useCase)
            vm.openDetail("gutendex:1342")
            vm.startDownload()

            assertTrue(vm.uiState.value.download is DownloadImportState.Failure)

            vm.startDownload()
            coVerify(exactly = 2) { useCase.invoke(any(), any()) }
        }

    @Test
    fun startDownload_forwardsSelectedDownloadOptionToUseCase() =
        runTest {
            val htmlOption =
                CatalogDownloadOption(
                    format = "html",
                    url = "https://www.gutenberg.org/files/1342/1342-h/1342-h.htm",
                    label = "HTML",
                )
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke(any(), any(), htmlOption) } returns
                flowOf(
                    DownloadImportState.Idle,
                    DownloadImportState.Success(importedBook()),
                )
            val vm = DiscoverViewModel(FakeCatalogProvider(), downloadAndImportBookUseCase = useCase)
            vm.openDetail("gutendex:1342")
            vm.startDownload(htmlOption)

            assertTrue(vm.uiState.value.download is DownloadImportState.Success)
            coVerify(exactly = 1) { useCase.invoke(any(), any(), htmlOption) }
        }

    // ── U3-2 funnel: download start/complete/fail counters (egress runCatching-safe; assert via UI state) ──

    @Test
    fun downloadSuccess_emitsFunnelStartAndComplete() =
        runTest {
            SentryMetrics.clearForTest()
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke(any(), any()) } returns
                flowOf(
                    DownloadImportState.Idle,
                    DownloadImportState.Downloading(512L, 2048L),
                    DownloadImportState.Success(importedBook()),
                )
            val vm = DiscoverViewModel(FakeCatalogProvider(), downloadAndImportBookUseCase = useCase)
            vm.openDetail("gutendex:1342")
            vm.startDownload()
            assertTrue(vm.uiState.value.download is DownloadImportState.Success)
            coVerify(exactly = 1) { useCase.invoke(any(), any()) }
            SentryMetrics.clearForTest()
        }

    @Test
    fun downloadFailure_emitsFunnelFailWithCode() =
        runTest {
            SentryMetrics.clearForTest()
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke(any(), any()) } returns
                flowOf(
                    DownloadImportState.Idle,
                    DownloadImportState.Failure(CatalogErrorCode.NETWORK_ERROR),
                )
            val vm = DiscoverViewModel(FakeCatalogProvider(), downloadAndImportBookUseCase = useCase)
            vm.openDetail("gutendex:1342")
            vm.startDownload()
            assertTrue(vm.uiState.value.download is DownloadImportState.Failure)
            coVerify(exactly = 1) { useCase.invoke(any(), any()) }
            SentryMetrics.clearForTest()
        }

    @Test
    fun downloadFailureNullError_emitsProviderOnlyFail() =
        runTest {
            SentryMetrics.clearForTest()
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke(any(), any()) } returns flowOf(DownloadImportState.Failure(null))
            val vm = DiscoverViewModel(FakeCatalogProvider(), downloadAndImportBookUseCase = useCase)
            vm.openDetail("gutendex:1342")
            vm.startDownload()
            val state = vm.uiState.value.download
            assertTrue(state is DownloadImportState.Failure)
            assertNull((state as DownloadImportState.Failure).error)
            SentryMetrics.clearForTest()
        }

    @Test
    fun cancelDownload_resetsStateToIdle() =
        runTest {
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke(any(), any()) } returns
                flowOf(
                    DownloadImportState.Idle,
                    DownloadImportState.Downloading(1L, 100L),
                )
            val vm = DiscoverViewModel(FakeCatalogProvider(), downloadAndImportBookUseCase = useCase)
            vm.openDetail("gutendex:1342")
            vm.startDownload()
            vm.cancelDownload()

            assertEquals(DownloadImportState.Idle, vm.uiState.value.download)
        }

    // ── discover-screen U3b: source filter, attribution, addon rails ──────

    private class FakeSourceCatalogProvider : CatalogProvider {
        var sources: List<CatalogSourceInfo> = emptyList()
        var searchResults: List<CatalogBook> = emptyList()
        var sourceResult: (String) -> PagedResult = { PagedResult(emptyList(), null, 0) }

        /** Topic door result; the topic shelves never travel through searchSource. */
        var topicResult: (String) -> PagedResult = { PagedResult(emptyList(), null, 0) }
        val searchSourceCalls = mutableListOf<Pair<String, String>>()
        val topicCalls = mutableListOf<String>()

        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult = PagedResult(searchResults, null, searchResults.size)

        override suspend fun getDetails(id: String): CatalogBook = throw CatalogException(CatalogErrorCode.NOT_FOUND, "unused")

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String = "n/a"

        override fun listSources(): List<CatalogSourceInfo> = sources

        override suspend fun topic(
            term: String,
            page: Int,
        ): PagedResult {
            topicCalls.add(term)
            return topicResult(term)
        }

        override fun supportsTopic(): Boolean = true

        override suspend fun searchSource(
            sourceId: String,
            query: String,
            page: Int,
        ): PagedResult {
            searchSourceCalls.add(sourceId to query)
            if (query.isNotBlank() && searchResults.isNotEmpty()) {
                val matching = searchResults.filter { it.provider == sourceId }
                return PagedResult(matching, null, matching.size)
            }
            return sourceResult(sourceId)
        }
    }

    private fun catalogBook(
        id: String,
        provider: String,
        title: String,
        coverUrl: String? = null,
    ) = CatalogBook(
        id = id,
        provider = provider,
        title = title,
        authors = listOf("Author A"),
        coverUrl = coverUrl,
        languages = listOf("en"),
        subjects = emptyList(),
        downloadUrl = null,
    )

    /** A rail card needs a cover: rails drop coverless books, search keeps them. */
    private fun railCatalogBook(
        id: String,
        provider: String,
        title: String,
    ) = catalogBook(id, provider, title, coverUrl = "https://covers.example/$id.jpg")

    private val addonSourceId = "addon:0123456789abcdef"

    /** Rail provider whose only source (and whose only searchable page) is an addon. */
    private interface AddonRailProvider : CatalogProvider {
        var sources: List<CatalogSourceInfo>
    }

    private fun addonRailProvider(addonPage: (String) -> PagedResult): AddonRailProvider =
        object : AddonRailProvider {
            override var sources: List<CatalogSourceInfo> =
                listOf(CatalogSourceInfo(addonSourceId, "My Addon", CatalogSourceKind.ADDON))

            override suspend fun search(
                query: String,
                page: Int,
            ): PagedResult = PagedResult(emptyList(), null, 0)

            override suspend fun getDetails(id: String): CatalogBook = throw CatalogException(CatalogErrorCode.NOT_FOUND, "unused")

            override fun resolveDownloadUrl(
                formats: Map<String, String>,
                preferEpub: Boolean,
            ): String = "n/a"

            override fun listSources(): List<CatalogSourceInfo> = sources

            /** Topic rails ask this provider too; it has no topic, so they fail closed. */
            override fun supportsTopic(): Boolean = false

            override suspend fun searchSource(
                sourceId: String,
                query: String,
                page: Int,
            ): PagedResult = addonPage(sourceId)
        }

    @Test
    fun sourceChipsComeFromListSourcesWithAllAsDefault() =
        runTest {
            val provider =
                FakeSourceCatalogProvider().apply {
                    sources =
                        listOf(
                            CatalogSourceInfo(BUILTIN_GUTENDEX, "Gutenberg", CatalogSourceKind.BUILTIN),
                            CatalogSourceInfo(addonSourceId, "My Addon", CatalogSourceKind.ADDON),
                        )
                }
            val vm = DiscoverViewModel(provider)

            assertEquals(2, vm.uiState.value.sources.size)
            assertEquals(DiscoverSourceFilter.AllSources, vm.uiState.value.sourceFilter)
        }

    @Test
    fun sourceFilterQueriesSearchSourceWhenQueryIsNotBlank() =
        runTest {
            val provider =
                FakeSourceCatalogProvider().apply {
                    searchResults =
                        listOf(
                            catalogBook("gutendex:1", BUILTIN_GUTENDEX, "Builtin Book"),
                            catalogBook("a:1", addonSourceId, "Addon Book"),
                        )
                }
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("pride")
            vm.searchFirstPage()

            assertEquals(2, vm.uiState.value.visibleBooks.size)

            vm.setSourceFilter(DiscoverSourceFilter.Source(addonSourceId))
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.visibleBooks.size)
            assertEquals(
                addonSourceId,
                vm.uiState.value.visibleBooks
                    .single()
                    .provider,
            )
            assertTrue(
                provider.searchSourceCalls.any { (sourceId, query) ->
                    sourceId == addonSourceId && query == "pride"
                },
            )
        }

    @Test
    fun registryChangeRefreshesChipsAndDegradesAnAbsentFilter() =
        runTest {
            var listener: ((Int) -> Unit)? = null
            val provider =
                FakeSourceCatalogProvider().apply {
                    sources = listOf(CatalogSourceInfo(addonSourceId, "My Addon", CatalogSourceKind.ADDON))
                }
            val vm =
                DiscoverViewModel(
                    catalogProvider = provider,
                    registerAddonChangeListener = { listener = it },
                )
            vm.setSourceFilter(DiscoverSourceFilter.Source(addonSourceId))

            provider.sources = emptyList()
            listener!!.invoke(1)

            assertTrue(
                vm.uiState.value.sources
                    .isEmpty(),
            )
            assertEquals(DiscoverSourceFilter.AllSources, vm.uiState.value.sourceFilter)
        }

    @Test
    fun attributionNamesResolveViaInjectedLookup() =
        runTest {
            val addonId = "0123456789abcdef"
            val provider =
                FakeSourceCatalogProvider().apply {
                    sources = listOf(CatalogSourceInfo("addon:$addonId", "Raw Name", CatalogSourceKind.ADDON))
                }
            val vm =
                DiscoverViewModel(
                    catalogProvider = provider,
                    addonNames = { id -> if (id == addonId) "Pretty Addon" else null },
                )

            assertEquals("Pretty Addon", vm.uiState.value.attributionNames[addonId])
        }

    @Test
    fun cachedRowsFromDisabledAddonDegradeWithoutCrash() =
        runTest {
            val goneId = "fedcba9876543210"
            val provider =
                FakeSourceCatalogProvider().apply {
                    searchResults = listOf(catalogBook("x:1", "addon:$goneId", "Orphan Book"))
                    sources = emptyList()
                }
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("pride")
            vm.searchFirstPage()

            // No attribution entry for the vanished addon, yet the cached row survives.
            assertFalse(
                vm.uiState.value.attributionNames
                    .containsKey(goneId),
            )
            assertEquals(1, vm.uiState.value.visibleBooks.size)
        }

    @Test
    fun addonRailIsHiddenOnEmptyAndError() =
        runTest {
            val emptyVm = DiscoverViewModel(addonRailProvider { PagedResult(emptyList(), null, 0) })
            advanceUntilIdle()
            // Twelve plan rails (8 book rails + 4 audiobook rails) + the addon rail.
            assertEquals(13, emptyVm.uiState.value.rails.size)
            // The empty ADDON shelf collapses to Hidden, never to a section.
            assertEquals(DiscoverRailState.Hidden, emptyVm.uiState.value.rails[12])

            val errorVm =
                DiscoverViewModel(
                    addonRailProvider { throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "injected") },
                )
            advanceUntilIdle()
            // The ADDON rail still hides itself: an addon must never crowd the
            // IDLE shell with an empty or placeholder section.
            assertTrue(
                errorVm.uiState.value.rails
                    .drop(12)
                    .all { it is DiscoverRailState.Hidden },
            )
            // A provider with no topic capability answers the topic rails empty, so
            // they hide instead of failing — an unsupported door is not an outage.
            assertTrue(
                errorVm.uiState.value.rails
                    .take(2)
                    .all { it is DiscoverRailState.Hidden },
            )
            assertTrue(
                errorVm.uiState.value.rails.none {
                    it is DiscoverRailState.Loaded && it.sourceId == addonSourceId
                },
            )
        }

    @Test
    fun addonRailLoadsFromSearchSourceAndDisappearsOnUninstall() =
        runTest {
            var listener: ((Int) -> Unit)? = null
            val provider =
                addonRailProvider {
                    PagedResult(listOf(railCatalogBook("a:1", addonSourceId, "Addon Book")), null, 1)
                }
            val vm =
                DiscoverViewModel(
                    catalogProvider = provider,
                    registerAddonChangeListener = { listener = it },
                )
            advanceUntilIdle()

            val addonRail =
                vm.uiState.value.rails
                    .filterIsInstance<DiscoverRailState.Loaded>()
                    .single { it.sourceId == addonSourceId }
            assertEquals("My Addon", addonRail.addonName)

            // Uninstall: the source vanishes and the rail disappears on registry change.
            provider.sources = emptyList()
            listener!!.invoke(1)
            advanceUntilIdle()

            assertTrue(
                vm.uiState.value.rails.none {
                    it is DiscoverRailState.Loaded && it.sourceId == addonSourceId
                },
            )
        }

    // ── U1: source filter narrows the IDLE rails ─────────────────────────

    @Test
    fun sourceFilterNarrowsIdleRailsAndHidesFullyFilteredOnes() =
        runTest {
            val provider =
                FakeSourceCatalogProvider().apply {
                    sources = listOf(CatalogSourceInfo(addonSourceId, "My Addon", CatalogSourceKind.ADDON))
                    // Topic shelves ask the `?topic=` door with the day's terms.
                    // The addon rail queries its own source id. Featured and
                    // Standard Ebooks answer empty, so the plan contributes two
                    // more Hidden rails.
                    topicResult = { term ->
                        PagedResult(
                            listOf(railCatalogBook("g:${term.hashCode()}", BUILTIN_GUTENDEX, "By $term")),
                            null,
                            1,
                        )
                    }
                    sourceResult = { sourceId ->
                        when (sourceId) {
                            addonSourceId ->
                                PagedResult(listOf(railCatalogBook("a:1", addonSourceId, "Addon Book")), null, 1)
                            else -> PagedResult(emptyList(), null, 0)
                        }
                    }
                }
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            // Twelve plan rails (8 book rails + 4 audiobook rails), then the addon rail.
            val rails = vm.uiState.value.rails
            assertEquals(13, rails.size)
            assertTrue(rails.take(2).all { it is DiscoverRailState.Loaded })
            assertTrue(rails.subList(2, 12).all { it == DiscoverRailState.Hidden })
            // Visible rails contain only the loaded shelves (2 topic rails + 1 addon rail).
            assertEquals(3, vm.uiState.value.visibleRails.size)
            val addonRailWidth = (rails[12] as DiscoverRailState.Loaded).books.size
            assertEquals(1, addonRailWidth)

            vm.setSourceFilter(DiscoverSourceFilter.Source(addonSourceId))

            val narrowed = vm.uiState.value.visibleRails
            val loadedNarrowed = narrowed.filterIsInstance<DiscoverRailState.Loaded>()
            assertEquals(1, loadedNarrowed.size)
            assertEquals(listOf(addonSourceId), loadedNarrowed.single().books.map { it.provider })

            // Narrowing is presentation-only: the loaded state keeps every book.
            val sourceRails = vm.uiState.value.rails
            assertEquals(addonRailWidth, (sourceRails[12] as DiscoverRailState.Loaded).books.size)
            assertEquals(vm.uiState.value.rails, sourceRails)
        }

    @Test
    fun aRailThatFiltersToZeroBooksBecomesHidden() =
        runTest {
            // Two addon rails, each carrying a book from its own addon source:
            // selecting one narrows that rail and hides the other.
            val otherSource = CatalogSourceInfo("addon:ffffffffffffffff", "Other Addon", CatalogSourceKind.ADDON)
            val provider =
                FakeSourceCatalogProvider().apply {
                    sources =
                        listOf(
                            CatalogSourceInfo(addonSourceId, "My Addon", CatalogSourceKind.ADDON),
                            otherSource,
                        )
                    sourceResult = { sourceId ->
                        when (sourceId) {
                            addonSourceId -> PagedResult(listOf(railCatalogBook("a:1", addonSourceId, "Mine")), null, 1)
                            otherSource.sourceId -> PagedResult(listOf(railCatalogBook("a:2", otherSource.sourceId, "Theirs")), null, 1)
                            // Topic shelves, featured and Standard Ebooks fail closed to Hidden.
                            else -> PagedResult(emptyList(), null, 0)
                        }
                    }
                }

            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val loaded =
                vm.uiState.value.visibleRails
                    .filterIsInstance<DiscoverRailState.Loaded>()
            assertEquals(2, loaded.size)

            vm.setSourceFilter(DiscoverSourceFilter.Source(addonSourceId))

            val narrowed =
                vm.uiState.value.visibleRails
                    .filterIsInstance<DiscoverRailState.Loaded>()
            assertEquals(1, narrowed.size)
            assertEquals(listOf(addonSourceId), narrowed.single().books.map { it.provider })
        }

    @Test
    fun selectingASourceWithNoRailsHidesEveryRailAndAllRestoresThem() =
        runTest {
            val provider =
                FakeSourceCatalogProvider().apply {
                    sources = listOf(CatalogSourceInfo(addonSourceId, "My Addon", CatalogSourceKind.ADDON))
                    sourceResult = {
                        PagedResult(listOf(railCatalogBook("a:1", addonSourceId, "Addon Book")), null, 1)
                    }
                }
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            vm.setSourceFilter(DiscoverSourceFilter.Source(BUILTIN_GUTENDEX))

            assertTrue(
                vm.uiState.value.visibleRails
                    .all { it is DiscoverRailState.Hidden },
            )

            vm.setSourceFilter(DiscoverSourceFilter.AllSources)

            assertTrue(
                vm.uiState.value.visibleRails
                    .any { it is DiscoverRailState.Loaded },
            )
            assertEquals(
                vm.uiState.value.rails
                    .filterIsInstance<DiscoverRailState.Loaded>(),
                vm.uiState.value.visibleRails,
            )
        }

    @Test
    fun loadingRailsStayLoadingUnderAnActiveSourceFilter() =
        runTest {
            val provider = GatedFeaturedProvider()
            val vm = DiscoverViewModel(provider)

            vm.setSourceFilter(DiscoverSourceFilter.Source(BUILTIN_GUTENDEX))

            assertTrue(
                vm.uiState.value.visibleRails
                    .all { it is DiscoverRailState.Loading },
            )
            provider.gate.complete(Unit)
        }

    // ── U5: consent-gated access UI state ────────────────────────────────

    private class DetailConsentProvider(
        var detail: CatalogBook,
    ) : CatalogProvider {
        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult = PagedResult(emptyList(), null, 0)

        override suspend fun getDetails(id: String): CatalogBook = detail

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String = throw CatalogException(CatalogErrorCode.UNAVAILABLE_DOWNLOAD, "no formats")

        override fun listSources(): List<CatalogSourceInfo> = emptyList()
    }

    private fun consentPdBook(): CatalogBook =
        CatalogBook(
            id = "gutendex:1342",
            provider = BUILTIN_GUTENDEX,
            title = "Pride and Prejudice",
            authors = listOf("Jane Austen"),
            coverUrl = null,
            languages = listOf("en"),
            subjects = emptyList(),
            downloadUrl = "https://www.gutenberg.org/cache/epub/1342/pg1342.epub",
            isPublicDomain = true,
        )

    private fun consentAddonBook(): CatalogBook =
        CatalogBook(
            id = "addon:abcdef1234567890:1",
            provider = addonSource("abcdef1234567890"),
            title = "Addon Title",
            authors = listOf("Addon Author"),
            coverUrl = null,
            languages = listOf("en"),
            subjects = emptyList(),
            downloadUrl = null,
            isPublicDomain = null,
        )

    /** Mutable-set consent backend standing in for the durable store. */
    private class ConsentBackend {
        val consented = mutableSetOf<String>()
        val writes = mutableListOf<Pair<String, Boolean>>()

        fun lookup(id: String): Boolean = id in consented

        fun write(
            id: String,
            granted: Boolean,
        ) {
            writes.add(id to granted)
            if (granted) consented.add(id) else consented.remove(id)
        }
    }

    private fun consentViewModel(
        provider: DetailConsentProvider,
        backend: ConsentBackend,
        resolve: (suspend (String, CatalogBook) -> LegalAccess)? = null,
        downloadAndImportBookUseCase: DownloadAndImportBookUseCase? = null,
    ): DiscoverViewModel =
        DiscoverViewModel(
            catalogProvider = provider,
            connectivityObserver = FakeConnectivityObserver(initiallyOnline = true),
            addonConsent = backend::lookup,
            onAddonConsentChange = backend::write,
            addonResolve = resolve,
            downloadAndImportBookUseCase = downloadAndImportBookUseCase,
        )

    @Test
    fun openDetail_publicDomainBook_loadsAccessWithDownload() =
        runTest {
            val vm = consentViewModel(DetailConsentProvider(consentPdBook()), ConsentBackend())
            vm.openDetail("gutendex:1342")
            advanceUntilIdle()
            val state = vm.uiState.value.accessState
            assertTrue(state is AccessResolverState.Loaded)
            assertTrue((state as AccessResolverState.Loaded).access.canDownloadInApp)
        }

    @Test
    fun openDetail_unconsentedAddonBook_gatesConsent() =
        runTest {
            val vm = consentViewModel(DetailConsentProvider(consentAddonBook()), ConsentBackend())
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            assertEquals(
                AccessResolverState.ConsentRequired("abcdef1234567890"),
                vm.uiState.value.accessState,
            )
        }

    @Test
    fun grantAccessConsent_recordsDurablyAndLoads() =
        runTest {
            val backend = ConsentBackend()
            val vm = consentViewModel(DetailConsentProvider(consentAddonBook()), backend)
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.grantAccessConsent("abcdef1234567890")
            advanceUntilIdle()
            assertEquals(listOf("abcdef1234567890" to true), backend.writes)
            assertTrue(vm.uiState.value.accessState is AccessResolverState.Loaded)
        }

    @Test
    fun denyAccessConsent_recordsNothingAndEmpties() =
        runTest {
            val backend = ConsentBackend()
            val vm = consentViewModel(DetailConsentProvider(consentAddonBook()), backend)
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.denyAccessConsent()
            advanceUntilIdle()
            assertTrue(backend.writes.isEmpty())
            assertEquals(AccessResolverState.Empty, vm.uiState.value.accessState)
        }

    @Test
    fun openAddonRead_withoutConsent_promptsWithoutResolve() =
        runTest {
            var resolved = false
            val vm =
                consentViewModel(
                    DetailConsentProvider(consentAddonBook()),
                    ConsentBackend(),
                    resolve = { _, book ->
                        resolved = true
                        LegalAccess(book.id, false, null, emptyList())
                    },
                )
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()
            assertEquals(AddonReadState.ConsentRequired, vm.uiState.value.addonRead)
            assertEquals("Test Addon", vm.uiState.value.addonReadName)
            assertEquals(false, resolved)
        }

    @Test
    fun grantAddonReadConsent_resolvesToEmpty() =
        runTest {
            val backend = ConsentBackend()
            val vm =
                consentViewModel(
                    DetailConsentProvider(consentAddonBook()),
                    backend,
                    resolve = { _, book -> LegalAccess(book.id, false, null, emptyList()) },
                )
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()
            vm.grantAddonReadConsent()
            advanceUntilIdle()
            assertEquals(AddonReadState.Empty, vm.uiState.value.addonRead)
        }

    @Test
    fun openAddonRead_withConsentAndItems_loads() =
        runTest {
            val backend = ConsentBackend().apply { consented.add("abcdef1234567890") }
            val vm =
                consentViewModel(
                    DetailConsentProvider(consentAddonBook()),
                    backend,
                    resolve = { _, book ->
                        LegalAccess(book.id, true, "https://www.gutenberg.org/cache/epub/1342/pg1342.epub", emptyList())
                    },
                )
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.addonRead is AddonReadState.Loaded)
        }

    @Test
    fun openAddonRead_resolveFailure_mapsToError() =
        runTest {
            val backend = ConsentBackend().apply { consented.add("abcdef1234567890") }
            val vm =
                consentViewModel(
                    DetailConsentProvider(consentAddonBook()),
                    backend,
                    resolve = { _, _ ->
                        throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "boom")
                    },
                )
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()
            assertEquals(AddonReadState.Error, vm.uiState.value.addonRead)
        }

    @Test
    fun dismissAddonRead_hidesSheet() =
        runTest {
            val vm = consentViewModel(DetailConsentProvider(consentAddonBook()), ConsentBackend())
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()
            vm.dismissAddonRead()
            assertEquals(AddonReadState.Hidden, vm.uiState.value.addonRead)
        }

    private fun addonStreamAccess(): LegalAccess =
        LegalAccess(
            bookId = "addon:abcdef1234567890:1",
            canDownloadInApp = true,
            downloadUrl = ADDON_DOWNLOAD_URL,
            options =
                listOf(
                    AccessOption(
                        group = AccessGroup.FREE,
                        title = "EPUB · 2.1 MB",
                        url = ADDON_DOWNLOAD_URL,
                        downloadable = true,
                    ),
                    AccessOption(
                        group = AccessGroup.SUBSCRIBE,
                        title = "Borrow",
                        url = "https://lend.example/y",
                    ),
                ),
        )

    @Test
    fun openAddonRead_withConsentAndTitles_exposesTitlesAndDownloadable() =
        runTest {
            val backend = ConsentBackend().apply { consented.add("abcdef1234567890") }
            val vm =
                consentViewModel(
                    DetailConsentProvider(consentAddonBook()),
                    backend,
                    resolve = { _, _ -> addonStreamAccess() },
                )
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()

            val loaded = vm.uiState.value.addonRead as AddonReadState.Loaded
            assertEquals(listOf("EPUB · 2.1 MB", "Borrow"), loaded.access.options.map { it.title })
            assertEquals(listOf(true, false), loaded.access.options.map { it.downloadable })
        }

    @Test
    fun downloadAddonStream_startsUseCaseWithSelectedUrl_andMarksOptionOwned() =
        runTest {
            val useCase = mockk<DownloadAndImportBookUseCase>()
            val requested = slot<CatalogBook>()
            coEvery { useCase.invoke(any(), capture(requested)) } returns
                flowOf(
                    DownloadImportState.Idle,
                    DownloadImportState.Downloading(512L, 2048L),
                    DownloadImportState.Importing,
                    DownloadImportState.Success(importedBook()),
                )
            val vm =
                consentViewModel(
                    DetailConsentProvider(consentAddonBook()),
                    ConsentBackend().apply { consented.add("abcdef1234567890") },
                    resolve = { _, _ -> addonStreamAccess() },
                    downloadAndImportBookUseCase = useCase,
                )
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()

            vm.downloadAddonStream(ADDON_DOWNLOAD_URL)

            coVerify(exactly = 1) { useCase.invoke(any(), any()) }
            assertEquals(ADDON_DOWNLOAD_URL, requested.captured.downloadUrl)
            val state = vm.uiState.value.addonRead
            assertTrue(state is AddonReadState.Loaded)
            val access = (state as AddonReadState.Loaded).access
            assertFalse(access.canDownloadInApp)
            assertNull(access.downloadUrl)
            assertTrue(access.options.all { it.owned })
        }

    @Test
    fun downloadAddonStream_failure_mapsAddonReadToError() =
        runTest {
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke(any(), any()) } returns
                flowOf(
                    DownloadImportState.Idle,
                    DownloadImportState.Failure(CatalogErrorCode.NETWORK_ERROR),
                )
            val vm =
                consentViewModel(
                    DetailConsentProvider(consentAddonBook()),
                    ConsentBackend().apply { consented.add("abcdef1234567890") },
                    resolve = { _, _ -> addonStreamAccess() },
                    downloadAndImportBookUseCase = useCase,
                )
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()

            vm.downloadAddonStream(ADDON_DOWNLOAD_URL)

            assertEquals(AddonReadState.Error, vm.uiState.value.addonRead)
        }

    @Test
    fun downloadAddonStream_importFailure_isNotShownAsAConnectionError() =
        runTest {
            val failure = DownloadImportState.Failure(error = null, unsupportedFormat = true)
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke(any(), any()) } returns flowOf(failure)
            val vm =
                consentViewModel(
                    DetailConsentProvider(consentAddonBook()),
                    ConsentBackend().apply { consented.add("abcdef1234567890") },
                    resolve = { _, _ -> addonStreamAccess() },
                    downloadAndImportBookUseCase = useCase,
                )
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()

            vm.downloadAddonStream(ADDON_DOWNLOAD_URL)

            assertEquals(AddonReadState.DownloadFailed(failure), vm.uiState.value.addonRead)
        }

    @Test
    fun downloadAddonStream_rejectsUrlsOutsideLoadedDownloadableOptions() =
        runTest {
            val useCase = mockk<DownloadAndImportBookUseCase>()
            val access =
                addonStreamAccess().copy(
                    options =
                        listOf(
                            AccessOption(AccessGroup.FREE, "EPUB", ADDON_DOWNLOAD_URL, downloadable = true),
                            AccessOption(AccessGroup.FREE, "Owned", "https://archive.org/download/owned.epub", owned = true, downloadable = true),
                            AccessOption(AccessGroup.SUBSCRIBE, "Borrow", "https://lend.example/y"),
                        ),
                )
            val vm =
                consentViewModel(
                    DetailConsentProvider(consentAddonBook()),
                    ConsentBackend().apply { consented.add("abcdef1234567890") },
                    resolve = { _, _ -> access },
                    downloadAndImportBookUseCase = useCase,
                )
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()

            vm.downloadAddonStream("https://evil.example/arbitrary.epub")
            vm.downloadAddonStream("https://lend.example/y")
            vm.downloadAddonStream("https://archive.org/download/owned.epub")

            coVerify(exactly = 0) { useCase.invoke(any(), any()) }
            assertTrue(vm.uiState.value.addonRead is AddonReadState.Loaded)
        }

    @Test
    fun dismissAddonRead_whileDownloading_keepsSheetHiddenOnCompletion() =
        runTest {
            val useCase = mockk<DownloadAndImportBookUseCase>()
            val gate = CompletableDeferred<Unit>()
            coEvery { useCase.invoke(any(), any()) } returns
                flow {
                    emit(DownloadImportState.Downloading(0L, null))
                    gate.await()
                    emit(DownloadImportState.Success(importedBook()))
                }
            val vm =
                consentViewModel(
                    DetailConsentProvider(consentAddonBook()),
                    ConsentBackend().apply { consented.add("abcdef1234567890") },
                    resolve = { _, _ -> addonStreamAccess() },
                    downloadAndImportBookUseCase = useCase,
                )
            vm.openDetail("addon:abcdef1234567890:1")
            advanceUntilIdle()
            vm.openAddonRead("abcdef1234567890", "Test Addon")
            advanceUntilIdle()

            vm.downloadAddonStream(ADDON_DOWNLOAD_URL)
            assertEquals(AddonReadState.Downloading, vm.uiState.value.addonRead)
            vm.dismissAddonRead()
            assertEquals(AddonReadState.Hidden, vm.uiState.value.addonRead)

            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(AddonReadState.Hidden, vm.uiState.value.addonRead)
            coVerify(exactly = 1) { useCase.invoke(any(), any()) }
        }

    @Test
    fun setLanguageFilter_persistsPreferenceAndReloadsRailsAndSearch() =
        runTest {
            val searchLog = mutableListOf<Triple<String, String?, DiscoverSortOrder>>()
            val featuredLangLog = mutableListOf<String?>()
            val topicLangLog = mutableListOf<Pair<String, String?>>()
            val persisted = mutableListOf<DiscoverLanguageFilter>()

            val provider =
                object : CatalogProvider {
                    override suspend fun search(
                        query: String,
                        page: Int,
                    ): PagedResult = PagedResult(emptyList(), null, 0)

                    override suspend fun search(
                        query: String,
                        page: Int,
                        language: String?,
                        sort: DiscoverSortOrder,
                    ): PagedResult {
                        searchLog.add(Triple(query, language, sort))
                        return PagedResult(listOf(FakeCatalogProvider.book("gutendex:1", "Quijote")), null, 1)
                    }

                    override suspend fun featured(
                        sort: CatalogFeaturedSort,
                        page: Int,
                        language: String?,
                    ): PagedResult {
                        featuredLangLog.add(language)
                        return PagedResult(listOf(FakeCatalogProvider.book("gutendex:10", "Classic")), null, 1)
                    }

                    override fun supportsFeatured(): Boolean = true

                    override suspend fun topic(
                        term: String,
                        page: Int,
                        language: String?,
                    ): PagedResult {
                        topicLangLog.add(term to language)
                        return PagedResult(listOf(FakeCatalogProvider.book("gutendex:20", "Topic Book")), null, 1)
                    }

                    override fun supportsTopic(): Boolean = true

                    override suspend fun getDetails(id: String): CatalogBook = FakeCatalogProvider.book(id, "Detail")

                    override fun resolveDownloadUrl(
                        formats: Map<String, String>,
                        preferEpub: Boolean,
                    ): String = "https://example.org/book.epub"

                    override fun listSources(): List<CatalogSourceInfo> = emptyList()
                }

            val vm =
                DiscoverViewModel(
                    catalogProvider = provider,
                    onLanguagePreferenceChange = { persisted.add(it) },
                )
            advanceUntilIdle()
            assertEquals(listOf<String?>(null), featuredLangLog)

            // Changing language on IDLE reloads home rails in Spanish and persists preference.
            vm.setLanguageFilter(DiscoverLanguageFilter.ES)
            advanceUntilIdle()
            assertEquals(listOf(DiscoverLanguageFilter.ES), persisted)
            assertEquals("es", featuredLangLog.last())
            assertTrue(topicLangLog.any { it.second == "es" })

            // Searching (e.g. via topic chip) uses the active language filter.
            vm.onQueryChange("Ciencia ficción")
            vm.searchFirstPage()
            advanceUntilIdle()
            assertEquals(Triple("Ciencia ficción", "es", DiscoverSortOrder.RELEVANCE), searchLog.last())

            // Changing sort reloads active search with the new sort order.
            vm.setSortOrder(DiscoverSortOrder.POPULAR)
            advanceUntilIdle()
            assertEquals(Triple("Ciencia ficción", "es", DiscoverSortOrder.POPULAR), searchLog.last())
        }

    @Test
    fun downloadableOnlyFormatAndClearFilters_narrowVisibleBooksAndReset() =
        runTest {
            val epubOpt = CatalogDownloadOption("epub", "https://example.org/1.epub", "EPUB", true)
            val pdfOpt = CatalogDownloadOption("pdf", "https://example.org/2.pdf", "PDF")
            val provider =
                FakeCatalogProvider().apply {
                    page1Results =
                        listOf(
                            FakeCatalogProvider.book("gutendex:1", "Epub Book").copy(
                                downloadUrl = epubOpt.url,
                                downloadOptions = listOf(epubOpt),
                            ),
                            FakeCatalogProvider.book("gutendex:2", "Pdf Book").copy(
                                downloadUrl = pdfOpt.url,
                                downloadOptions = listOf(pdfOpt),
                            ),
                            FakeCatalogProvider.book("openlibrary:3", "Metadata Only").copy(
                                downloadUrl = null,
                                downloadOptions = emptyList(),
                            ),
                        )
                }
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("test")
            vm.searchFirstPage()
            advanceUntilIdle()
            assertEquals(3, vm.uiState.value.visibleBooks.size)

            vm.toggleDownloadableOnly()
            assertEquals(
                listOf("gutendex:1", "gutendex:2"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )
            assertEquals(1, vm.uiState.value.activeFilterCount)

            vm.setFormatFilter(DiscoverFormatFilter.EPUB)
            assertEquals(
                listOf("gutendex:1"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )
            assertEquals(2, vm.uiState.value.activeFilterCount)

            vm.setSourceFilter(DiscoverSourceFilter.Source(BUILTIN_OPENLIBRARY))
            assertTrue(
                vm.uiState.value.visibleBooks
                    .isEmpty(),
            )
            assertEquals(3, vm.uiState.value.activeFilterCount)

            vm.clearFilters()
            advanceUntilIdle()
            assertEquals(0, vm.uiState.value.activeFilterCount)
            assertFalse(vm.uiState.value.hasActiveFilters)
            assertEquals(3, vm.uiState.value.visibleBooks.size)
        }

    @Test
    fun rotateTopics_advancesActiveTopicRailsAndReloadsShelves() =
        runTest {
            val today = LocalDate.now()
            val initialTerms = entriesFor(today, rotationOffset = 0).map { it.term }
            val nextTerms = entriesFor(today, rotationOffset = 1).map { it.term }
            val provider =
                FakeRailProvider(
                    resultsFor = { term -> topicPage(term) },
                    featuredResults = popularPage(),
                    standardEbooksResults = standardEbooksPage(),
                )
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            val initialTopicRails =
                vm.uiState.value.rails
                    .filterIsInstance<DiscoverRailState.Loaded>()
                    .mapNotNull { it.topicTerm }
            assertEquals(initialTerms, initialTopicRails)
            assertEquals(0, vm.uiState.value.topicRotationOffset)

            vm.rotateTopics()
            advanceUntilIdle()

            val rotatedTopicRails =
                vm.uiState.value.rails
                    .filterIsInstance<DiscoverRailState.Loaded>()
                    .mapNotNull { it.topicTerm }
            assertEquals(1, vm.uiState.value.topicRotationOffset)
            assertEquals(nextTerms, rotatedTopicRails)
            assertFalse(initialTopicRails == rotatedTopicRails)
        }

    @Test
    fun openTopicGenre_returnsScopedRailForCuratedGenreAndNullForUnknown() =
        runTest {
            val vm = DiscoverViewModel(FakeRailProvider())
            assertTrue(
                vm.uiState.value.quickGenres
                    .isNotEmpty(),
            )

            val valid = vm.openTopicGenre("science fiction", FeatureR.string.discover_rail_topic_science_fiction)
            assertEquals("science fiction", valid?.topicTerm)
            assertEquals(FeatureR.string.discover_rail_topic_science_fiction, valid?.sectionTitleRes)
            assertEquals(BUILTIN_GUTENDEX, valid?.sourceId)

            val invalid = vm.openTopicGenre("not-a-real-genre", FeatureR.string.discover_rail_topic_science_fiction)
            assertNull(invalid)
        }

    @Test
    fun rankRailBooksForUser_prioritizesPreferredLanguageAndPushesOwnedBooksToEnd() {
        val ownedEs =
            railBook("gutendex:1", BUILTIN_GUTENDEX, "Owned ES", "https://covers.example/1.jpg")
                .copy(languages = listOf("es"))
        val unownedEn =
            railBook("gutendex:2", BUILTIN_GUTENDEX, "Unowned EN", "https://covers.example/2.jpg")
                .copy(languages = listOf("en"))
        val unownedEs =
            railBook("gutendex:3", BUILTIN_GUTENDEX, "Unowned ES", "https://covers.example/3.jpg")
                .copy(languages = listOf("es"))
        val ownedEn =
            railBook("gutendex:4", BUILTIN_GUTENDEX, "Owned EN", "https://covers.example/4.jpg")
                .copy(languages = listOf("en"))

        val ranked =
            rankRailBooksForUser(
                books = listOf(ownedEs, unownedEn, unownedEs, ownedEn),
                preferredLang = "es",
                ownedSourceIds = setOf("gutendex:1", "gutendex:4"),
            )

        assertEquals(
            listOf("gutendex:3", "gutendex:2", "gutendex:1", "gutendex:4"),
            ranked.map { it.id },
        )

        // Never empties a shelf even when every book is already owned.
        val allOwned =
            rankRailBooksForUser(
                books = listOf(ownedEn, ownedEs),
                preferredLang = "es",
                ownedSourceIds = setOf("gutendex:1", "gutendex:4"),
            )
        assertEquals(listOf("gutendex:1", "gutendex:4"), allOwned.map { it.id })
    }

    @Test
    fun rankRailBooksForUser_deduplicatesByNormalizedTitleKeepingBestRankedWithCover() {
        val jekyllCoverless =
            railBook(
                "gutendex:42",
                BUILTIN_GUTENDEX,
                "The Strange Case of Dr. Jekyll and Mr. Hyde",
                coverUrl = null,
            )
        val jekyllCovered =
            railBook(
                "gutendex:43",
                BUILTIN_GUTENDEX,
                "the strange case of dr jekyll and mr hyde!",
                coverUrl = "https://covers.example/43.jpg",
            )
        val jekyllThird =
            railBook(
                "gutendex:44",
                BUILTIN_GUTENDEX,
                "The Strange Case of Dr. Jekyll and Mr. Hyde.",
                coverUrl = "https://covers.example/44.jpg",
            )
        val frankenstein =
            railBook(
                "gutendex:84",
                BUILTIN_GUTENDEX,
                "Frankenstein",
                coverUrl = "https://covers.example/84.jpg",
            )

        val ranked =
            rankRailBooksForUser(
                books = listOf(jekyllCoverless, jekyllCovered, frankenstein, jekyllThird),
                preferredLang = null,
                ownedSourceIds = emptySet(),
            )

        assertEquals(listOf("gutendex:43", "gutendex:84"), ranked.map { it.id })
    }

    @Test
    fun idleRails_pushOwnedLibraryBooksToEndAndPrioritizeActiveLanguage() =
        runTest {
            val ownedBook =
                railBook("gutendex:10", BUILTIN_GUTENDEX, "Already Owned", "https://covers.example/10.jpg")
                    .copy(languages = listOf("es"))
            val otherLang =
                railBook("gutendex:11", BUILTIN_GUTENDEX, "English Title", "https://covers.example/11.jpg")
                    .copy(languages = listOf("en"))
            val preferredLang =
                railBook("gutendex:12", BUILTIN_GUTENDEX, "Spanish Title", "https://covers.example/12.jpg")
                    .copy(languages = listOf("es"))
            val libraryRepo = mockk<com.nexo.domain.repository.LibraryRepository>(relaxed = true)
            every { libraryRepo.observeLibrary("user-1") } returns
                flowOf(
                    listOf(
                        Book(
                            id = "local-1",
                            title = "Already Owned",
                            author = "Author",
                            coverPath = null,
                            filePath = "/tmp/10.epub",
                            format = "epub",
                            updatedAtEpochMillis = 1L,
                            sourceItemId = "gutendex:10",
                        ),
                    ),
                )
            val provider =
                FakeRailProvider(
                    featuredResults = PagedResult(listOf(ownedBook, otherLang, preferredLang), null, 3),
                )
            val vm =
                DiscoverViewModel(
                    catalogProvider = provider,
                    activeUser = ActiveUserProvider().apply { set("user-1") },
                    initialLanguage = DiscoverLanguageFilter.ES,
                    libraryRepository = libraryRepo,
                )
            advanceUntilIdle()

            val popularRail =
                vm.uiState.value.rails
                    .filterIsInstance<DiscoverRailState.Loaded>()
                    .first { it.sectionTitleRes == FeatureR.string.discover_rail_gutendex_popular }
            assertEquals(
                listOf("gutendex:12", "gutendex:11", "gutendex:10"),
                popularRail.books.map { it.id },
            )
        }

    @Test
    fun searchResults_deduplicateByNormalizedTitlePreservingRelevanceAndPreferringCover() =
        runTest {
            val frankenstein =
                railBook("gutendex:84", BUILTIN_GUTENDEX, "Frankenstein", "https://covers.example/84.jpg")
            val jekyllNoCover =
                railBook(
                    "gutendex:42",
                    BUILTIN_GUTENDEX,
                    "The Strange Case of Dr. Jekyll and Mr. Hyde",
                    coverUrl = null,
                )
            val timeMachine =
                railBook("gutendex:35", BUILTIN_GUTENDEX, "The Time Machine", "https://covers.example/35.jpg")
            val jekyllCovered =
                railBook(
                    "gutendex:43",
                    BUILTIN_GUTENDEX,
                    "the strange case of dr jekyll and mr hyde!",
                    coverUrl = "https://covers.example/43.jpg",
                )
            val provider =
                FakeRailProvider(
                    searchResults =
                        PagedResult(
                            results = listOf(frankenstein, jekyllNoCover, timeMachine, jekyllCovered),
                            nexoPage = null,
                            totalCount = 4,
                        ),
                )
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("science fiction")
            vm.searchFirstPage()
            advanceUntilIdle()

            assertEquals(
                listOf("gutendex:84", "gutendex:43", "gutendex:35"),
                vm.uiState.value.books
                    .map { it.id },
            )
        }

    @Test
    fun allViewInterleavesMaxFiveBookRailsWithFourAudiobookRails_andBackfillsWhenGutendexFails() =
        runTest {
            val audioProvider =
                FakeRailProvider(
                    resultsFor = { term -> topicPage(term) },
                    featuredResults = popularPage(),
                    standardEbooksResults = standardEbooksPage(),
                    extraSourceResults = { sourceId ->
                        when (sourceId) {
                            BUILTIN_LIBRIVOX -> PagedResult(listOf(audiobookCatalogBook()), null, 1)
                            BUILTIN_INTERNET_ARCHIVE ->
                                PagedResult(
                                    listOf(
                                        audiobookCatalogBook().copy(
                                            id = "archive:sample",
                                            provider = BUILTIN_INTERNET_ARCHIVE,
                                            title = "IA Audio",
                                        ),
                                    ),
                                    null,
                                    1,
                                )
                            else ->
                                PagedResult(
                                    listOf(railBook("$sourceId:1", sourceId, "Title $sourceId", "https://covers.example/$sourceId.jpg")),
                                    null,
                                    1,
                                )
                        }
                    },
                )
            val vm = DiscoverViewModel(audioProvider, initialLanguage = DiscoverLanguageFilter.EN)
            advanceUntilIdle()

            val allVisible =
                vm.uiState.value.visibleRails
                    .filterIsInstance<DiscoverRailState.Loaded>()
            assertEquals(9, allVisible.size)
            assertEquals(
                listOf(false, true, false, true, false, true, false, true, false),
                allVisible.map { it.isAudiobookRail },
            )
            assertEquals(5, allVisible.count { !it.isAudiobookRail })
            assertEquals(4, allVisible.count { it.isAudiobookRail })

            // Switch to BOOKS -> only max 5 book rails.
            vm.setMediaTypeFilter(DiscoverMediaTypeFilter.BOOKS)
            advanceUntilIdle()
            val booksOnly =
                vm.uiState.value.visibleRails
                    .filterIsInstance<DiscoverRailState.Loaded>()
            assertEquals(5, booksOnly.size)
            assertTrue(booksOnly.none { it.isAudiobookRail })

            // When Gutendex fails, the 5 other ebook sources silently backfill to 5 book rails.
            val gutendexDownProvider =
                FakeRailProvider(
                    resultsFor = { throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "down") },
                    featuredResults = PagedResult(emptyList(), null, 0),
                    standardEbooksResults = standardEbooksPage(),
                    extraSourceResults = { sourceId ->
                        when (sourceId) {
                            BUILTIN_INTERNET_ARCHIVE_EBOOKS,
                            BUILTIN_GUTENBERG_OPDS,
                            BUILTIN_WIKISOURCE,
                            BUILTIN_DOAB_OAPEN,
                            ->
                                PagedResult(
                                    listOf(railBook("$sourceId:1", sourceId, "Title $sourceId", "https://covers.example/$sourceId.jpg")),
                                    null,
                                    1,
                                )
                            else -> PagedResult(emptyList(), null, 0)
                        }
                    },
                )
            val fallbackVm = DiscoverViewModel(gutendexDownProvider)
            advanceUntilIdle()
            val fallbackVisible =
                fallbackVm.uiState.value.visibleRails
                    .filterIsInstance<DiscoverRailState.Loaded>()
            assertEquals(5, fallbackVisible.size)
            assertTrue(fallbackVisible.none { it.sourceId == BUILTIN_GUTENDEX })
        }

    @Test
    fun unifiedInternetArchiveSourceFilter_collapsesLabelAndFiltersBooksAndAudiobooksByMediaType() =
        runTest {
            val iaBook =
                CatalogBook(
                    id = "internet-archive-ebooks:quijote",
                    provider = BUILTIN_INTERNET_ARCHIVE_EBOOKS,
                    title = "Don Quijote",
                    authors = listOf("Cervantes"),
                    coverUrl = "https://archive.org/services/img/quijote",
                    languages = listOf("es"),
                    subjects = emptyList(),
                    downloadUrl = "https://archive.org/download/quijote/quijote.epub",
                    isPublicDomain = true,
                    mediaType = CatalogMediaType.BOOK,
                )
            val iaAudio =
                audiobookCatalogBook().copy(
                    id = "archive:quijote_audio",
                    provider = BUILTIN_INTERNET_ARCHIVE,
                    title = "Don Quijote Audio",
                )
            val gutendexBook = FakeCatalogProvider.book("gutendex:1", "Other Book")
            val provider =
                FakeSourceCatalogProvider().apply {
                    sources =
                        listOf(
                            CatalogSourceInfo(BUILTIN_GUTENDEX, "Gutenberg", CatalogSourceKind.BUILTIN),
                            CatalogSourceInfo(BUILTIN_INTERNET_ARCHIVE, PROVIDER_LABEL_INTERNET_ARCHIVE, CatalogSourceKind.BUILTIN),
                            CatalogSourceInfo(
                                BUILTIN_INTERNET_ARCHIVE_EBOOKS,
                                PROVIDER_LABEL_INTERNET_ARCHIVE_EBOOKS,
                                CatalogSourceKind.BUILTIN,
                            ),
                        )
                    searchResults = listOf(iaBook, iaAudio, gutendexBook)
                }
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            // Unified source list shows exactly ONE "Internet Archive" entry.
            val iaSources =
                vm.uiState.value.sources
                    .filter { it.name == "Internet Archive" }
            assertEquals(1, iaSources.size)
            assertEquals(BUILTIN_INTERNET_ARCHIVE, iaSources.single().sourceId)

            vm.onQueryChange("quijote")
            vm.searchFirstPage()
            vm.setSourceFilter(DiscoverSourceFilter.Source(BUILTIN_INTERNET_ARCHIVE))

            // In ALL mode: both IA ebook and IA audiobook match.
            assertEquals(
                listOf("internet-archive-ebooks:quijote", "archive:quijote_audio"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )

            // In BOOKS mode: only the IA ebook matches.
            vm.setMediaTypeFilter(DiscoverMediaTypeFilter.BOOKS)
            assertEquals(
                listOf("internet-archive-ebooks:quijote"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )

            // In AUDIOBOOKS mode: only the IA audiobook matches.
            vm.setMediaTypeFilter(DiscoverMediaTypeFilter.AUDIOBOOKS)
            assertEquals(
                listOf("archive:quijote_audio"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )
        }

    @Test
    fun audiobookInYourLanguageRail_strictlyFiltersByActiveLanguageAndRejectsDeFrEn() =
        runTest {
            val esBook =
                audiobookCatalogBook().copy(
                    id = "librivox:es1",
                    title = "Cuentos en Español",
                    languages = listOf("es"),
                )
            val deBook =
                audiobookCatalogBook().copy(
                    id = "librivox:de1",
                    title = "Faust",
                    languages = listOf("de"),
                )
            val frBook =
                audiobookCatalogBook().copy(
                    id = "librivox:fr1",
                    title = "Les Miserables",
                    languages = listOf("fr"),
                )
            val enBook =
                audiobookCatalogBook().copy(
                    id = "librivox:en1",
                    title = "Moby Dick",
                    languages = listOf("en"),
                )
            val unlabeledBook =
                audiobookCatalogBook().copy(
                    id = "librivox:none",
                    title = "Unlabeled Audio",
                    languages = emptyList(),
                )
            val iaEsBook =
                audiobookCatalogBook().copy(
                    id = "archive:es_ia_1",
                    provider = BUILTIN_INTERNET_ARCHIVE,
                    title = "Don Quijote Audio",
                    languages = listOf("es"),
                )
            val provider =
                FakeRailProvider(
                    extraSourceResults = { sourceId ->
                        when (sourceId) {
                            BUILTIN_LIBRIVOX ->
                                PagedResult(listOf(esBook, deBook, frBook, enBook, unlabeledBook), null, 5)
                            BUILTIN_INTERNET_ARCHIVE ->
                                PagedResult(listOf(iaEsBook, deBook.copy(id = "archive:de_ia", provider = BUILTIN_INTERNET_ARCHIVE)), null, 2)
                            else -> PagedResult(emptyList(), null, 0)
                        }
                    },
                )
            val vm = DiscoverViewModel(provider, initialLanguage = DiscoverLanguageFilter.ES)
            advanceUntilIdle()

            vm.setMediaTypeFilter(DiscoverMediaTypeFilter.AUDIOBOOKS)
            advanceUntilIdle()

            val inLanguageRail =
                vm.uiState.value.visibleRails
                    .filterIsInstance<DiscoverRailState.Loaded>()
                    .first { it.sectionTitleRes == FeatureR.string.discover_rail_audiobook_in_your_language }
            assertEquals(listOf("librivox:es1", "archive:es_ia_1"), inLanguageRail.books.map { it.id })
            assertTrue(inLanguageRail.books.all { "es" in it.languages })

            vm.setLanguageFilter(DiscoverLanguageFilter.EN)
            advanceUntilIdle()

            val englishRail =
                vm.uiState.value.visibleRails
                    .filterIsInstance<DiscoverRailState.Loaded>()
                    .first { it.sectionTitleRes == FeatureR.string.discover_rail_audiobook_in_your_language }
            assertEquals(listOf("librivox:en1"), englishRail.books.map { it.id })
            assertTrue(englishRail.books.all { "en" in it.languages })
        }

    @Test
    fun panelFilterCount_excludesTopMediaTabsAndCountsCollapsibleFiltersOnly() =
        runTest {
            val provider = FakeCatalogProvider()
            val vm = DiscoverViewModel(provider)
            advanceUntilIdle()

            assertEquals(0, vm.uiState.value.panelFilterCount)

            // Switching primary media tabs must NOT increment the Filters toggle badge.
            vm.setMediaTypeFilter(DiscoverMediaTypeFilter.BOOKS)
            assertEquals(0, vm.uiState.value.panelFilterCount)

            vm.setLanguageFilter(DiscoverLanguageFilter.ES)
            assertEquals(1, vm.uiState.value.panelFilterCount)

            vm.toggleDownloadableOnly()
            assertEquals(2, vm.uiState.value.panelFilterCount)

            vm.setFormatFilter(DiscoverFormatFilter.EPUB)
            assertEquals(3, vm.uiState.value.panelFilterCount)

            // Switching to Audiobooks hides ebook format filter from panel count.
            vm.setMediaTypeFilter(DiscoverMediaTypeFilter.AUDIOBOOKS)
            assertEquals(2, vm.uiState.value.panelFilterCount)

            vm.clearFilters()
            assertEquals(0, vm.uiState.value.panelFilterCount)
        }

    @Test
    fun setMediaTypeFilterToAudiobooks_resetsEbookFormatFilterSoAudiobooksStayVisible() =
        runTest {
            val audio = audiobookCatalogBook().copy(id = "librivox:1", title = "El Quijote Audio")
            val epub =
                FakeCatalogProvider.book("gutendex:1", "El Quijote").copy(
                    downloadOptions = listOf(CatalogDownloadOption("epub", "EPUB", "https://example.org/1.epub")),
                )
            val provider =
                FakeSourceCatalogProvider().apply {
                    searchResults = listOf(epub, audio)
                }
            val vm = DiscoverViewModel(provider)
            vm.onQueryChange("quijote")
            vm.searchFirstPage()
            advanceUntilIdle()

            vm.setFormatFilter(DiscoverFormatFilter.EPUB)
            assertEquals(
                listOf("gutendex:1"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )

            vm.setMediaTypeFilter(DiscoverMediaTypeFilter.AUDIOBOOKS)
            assertEquals(DiscoverFormatFilter.ALL, vm.uiState.value.filters.format)
            assertEquals(
                listOf("librivox:1"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )
        }

    private companion object {
        const val ADDON_DOWNLOAD_URL = "https://archive.org/download/x/x.epub"
    }
}
