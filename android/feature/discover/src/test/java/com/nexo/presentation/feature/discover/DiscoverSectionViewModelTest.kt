package com.nexo.presentation.feature.discover

import com.nexo.data.audiobook.AudiobookDownloadProgress
import com.nexo.data.audiobook.AudiobookDownloadState
import com.nexo.data.audiobook.AudiobookDownloader
import com.nexo.data.remote.catalog.BUILTIN_GUTENDEX
import com.nexo.data.remote.catalog.BUILTIN_LIBRIVOX
import com.nexo.data.remote.catalog.CatalogFeaturedSort
import com.nexo.data.remote.catalog.CatalogProvider
import com.nexo.data.remote.catalog.CatalogSourceInfo
import com.nexo.data.remote.catalog.PagedResult
import com.nexo.domain.discover.DiscoverDetailStatus
import com.nexo.domain.discover.DiscoverFormatFilter
import com.nexo.domain.discover.DiscoverLanguageFilter
import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.discover.DiscoverStatus
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.CatalogAudioTrack
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogDownloadOption
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.CatalogMediaType
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.usecase.DownloadAndImportBookUseCase
import com.nexo.domain.usecase.DownloadImportState
import com.nexo.testutil.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Section-list paging: exactly one selector is honoured, and the list stops
 * fetching once the provider reports `nextPage == null`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverSectionViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class FakeSectionProvider(
        private val firstPage: PagedResult = PagedResult(emptyList(), null, 0),
        private val secondPage: PagedResult = PagedResult(emptyList(), null, 0),
    ) : CatalogProvider {
        val featuredCalls = mutableListOf<Pair<CatalogFeaturedSort, Int>>()
        val featuredLangCalls = mutableListOf<Triple<CatalogFeaturedSort, Int, String?>>()
        val searchSourceCalls = mutableListOf<Triple<String, String, Int>>()
        val topicCalls = mutableListOf<Pair<String, Int>>()
        val topicLangCalls = mutableListOf<Triple<String, Int, String?>>()
        val topicSortCalls = mutableListOf<Pair<String, DiscoverSortOrder>>()

        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult = PagedResult(emptyList(), null, 0)

        override suspend fun topic(
            term: String,
            page: Int,
        ): PagedResult {
            topicCalls.add(term to page)
            return if (page == 1) firstPage else secondPage
        }

        override suspend fun topic(
            term: String,
            page: Int,
            language: String?,
        ): PagedResult {
            topicLangCalls.add(Triple(term, page, language))
            return topic(term, page)
        }

        override suspend fun topic(
            term: String,
            page: Int,
            language: String?,
            sort: DiscoverSortOrder,
        ): PagedResult {
            topicSortCalls.add(term to sort)
            return topic(term, page, language)
        }

        override fun supportsTopic(): Boolean = true

        override suspend fun getDetails(id: String): CatalogBook = throw CatalogException(CatalogErrorCode.NOT_FOUND, "unused")

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String = "n/a"

        override fun listSources(): List<CatalogSourceInfo> = emptyList()

        override suspend fun featured(
            sort: CatalogFeaturedSort,
            page: Int,
        ): PagedResult {
            featuredCalls.add(sort to page)
            return if (page == 1) firstPage else secondPage
        }

        override suspend fun featured(
            sort: CatalogFeaturedSort,
            page: Int,
            language: String?,
        ): PagedResult {
            featuredLangCalls.add(Triple(sort, page, language))
            return featured(sort, page)
        }

        override fun supportsFeatured(): Boolean = true

        override suspend fun searchSource(
            sourceId: String,
            query: String,
            page: Int,
        ): PagedResult {
            searchSourceCalls.add(Triple(sourceId, query, page))
            return if (page == 1) firstPage else secondPage
        }
    }

    private fun book(
        id: String,
        title: String,
    ) = CatalogBook(
        id = id,
        provider = "builtin:gutendex",
        title = title,
        authors = listOf("Author"),
        coverUrl = null,
        languages = listOf("en"),
        subjects = emptyList(),
        downloadUrl = null,
    )

    @Test
    fun featuredSectionPagesUntilExhaustedThenStopsFetching() =
        runTest {
            val provider =
                FakeSectionProvider(
                    firstPage =
                        PagedResult(
                            listOf(book("gutendex:1", "One"), book("gutendex:2", "Two")),
                            nexoPage = 2,
                            totalCount = 3,
                        ),
                    secondPage = PagedResult(listOf(book("gutendex:3", "Three")), nexoPage = null, totalCount = 3),
                )
            val vm =
                DiscoverSectionViewModel(
                    catalogProvider = provider,
                    sectionTitle = "Recién agregados al catálogo",
                    sort = CatalogFeaturedSort.NEWEST,
                    sourceId = null,
                )

            assertEquals(DiscoverStatus.LOADED, vm.uiState.value.status)
            assertEquals(2, vm.uiState.value.books.size)
            assertEquals(2, vm.uiState.value.nextPage)

            vm.loadNextPage()

            assertEquals(3, vm.uiState.value.books.size)
            assertNull(vm.uiState.value.nextPage)
            assertEquals(2, provider.featuredCalls.size)

            // Exhausted list: no further fetch may be scheduled.
            vm.loadNextPage()
            vm.loadNextPage()
            assertEquals(2, provider.featuredCalls.size)
        }

    @Test
    fun failedDetailOfAListedBook_showsTheCardData_andAnUnknownIdStaysNotFound() =
        runTest {
            val card = book("openlibrary:/works/OL11W", "Middlemarch")
            val vm =
                DiscoverSectionViewModel(
                    catalogProvider = FakeSectionProvider(firstPage = PagedResult(listOf(card), null, 1)),
                    sectionTitle = "Open Library",
                    sort = null,
                    sourceId = "builtin:openlibrary",
                )

            vm.openDetail(card.id)
            assertEquals(DiscoverDetailStatus.LOADED, vm.uiState.value.detailStatus)
            assertEquals(card, vm.uiState.value.detail)

            vm.openDetail("openlibrary:/works/OL99W")
            assertEquals(DiscoverDetailStatus.NOT_FOUND, vm.uiState.value.detailStatus)
            assertNull(vm.uiState.value.detail)
        }

    @Test
    fun factoryBuiltViewModel_downloadsForTheActiveAccount() =
        runTest {
            val card = book("gutendex:1", "One").copy(downloadUrl = "https://www.gutenberg.org/ebooks/1.epub3.images")
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke("account-1", card) } returns flowOf(DownloadImportState.Importing)
            val vm =
                DiscoverSectionViewModelFactory(
                    catalogProvider = FakeSectionProvider(firstPage = PagedResult(listOf(card), null, 1)),
                    sectionTitle = "Gutendex",
                    sort = null,
                    sourceId = "builtin:gutendex",
                    downloadAndImportBookUseCase = useCase,
                    activeUser = ActiveUserProvider().apply { set("account-1") },
                ).create(DiscoverSectionViewModel::class.java)

            vm.openDetail(card.id)
            vm.startDownload()

            assertEquals(DownloadImportState.Importing, vm.uiState.value.download)
        }

    @Test
    fun startDownload_forwardsSelectedDownloadOptionToUseCase() =
        runTest {
            val txtOption =
                CatalogDownloadOption(
                    format = "txt",
                    url = "https://www.gutenberg.org/ebooks/1.txt.utf-8",
                    label = "TXT",
                )
            val card =
                book("gutendex:1", "One").copy(
                    downloadUrl = "https://www.gutenberg.org/ebooks/1.epub3.images",
                    downloadOptions = listOf(txtOption),
                )
            val useCase = mockk<DownloadAndImportBookUseCase>()
            coEvery { useCase.invoke("account-1", card, txtOption) } returns flowOf(DownloadImportState.Importing)
            val vm =
                DiscoverSectionViewModelFactory(
                    catalogProvider = FakeSectionProvider(firstPage = PagedResult(listOf(card), null, 1)),
                    sectionTitle = "Gutendex",
                    sort = null,
                    sourceId = "builtin:gutendex",
                    downloadAndImportBookUseCase = useCase,
                    activeUser = ActiveUserProvider().apply { set("account-1") },
                ).create(DiscoverSectionViewModel::class.java)

            vm.openDetail(card.id)
            vm.startDownload(txtOption)

            assertEquals(DownloadImportState.Importing, vm.uiState.value.download)
        }

    @Test
    fun sourceSelectorRoutesToSearchSource() =
        runTest {
            val provider =
                FakeSectionProvider(
                    firstPage = PagedResult(listOf(book("gutendex:1", "One")), null, 1),
                )
            val vm =
                DiscoverSectionViewModel(
                    catalogProvider = provider,
                    sectionTitle = "Gutendex",
                    sort = null,
                    sourceId = "builtin:gutendex",
                    term = "pride",
                )

            assertEquals(DiscoverStatus.LOADED, vm.uiState.value.status)
            assertEquals(listOf(Triple("builtin:gutendex", "pride", 1)), provider.searchSourceCalls)
            assertTrue(provider.featuredCalls.isEmpty())
        }

    @Test
    fun topicSelectorRoutesToItsOwnSourceWithTheTopicTerm() =
        runTest {
            val provider =
                FakeSectionProvider(
                    firstPage = PagedResult(listOf(book("gutendex:1", "One")), null, 1),
                )
            val vm =
                DiscoverSectionViewModel(
                    catalogProvider = provider,
                    sectionTitle = "Science fiction",
                    sort = null,
                    sourceId = BUILTIN_GUTENDEX,
                    term = "science fiction",
                )

            assertEquals(DiscoverStatus.LOADED, vm.uiState.value.status)
            assertEquals(
                listOf(Triple(BUILTIN_GUTENDEX, "science fiction", 1)),
                provider.searchSourceCalls,
            )
            assertTrue(provider.featuredCalls.isEmpty())
        }

    @Test
    fun topicSelectorPaginatesAndStopsAtTheEnd() =
        runTest {
            val provider =
                FakeSectionProvider(
                    firstPage = PagedResult(listOf(book("gutendex:1", "One")), nexoPage = 2, totalCount = 2),
                    secondPage = PagedResult(listOf(book("gutendex:2", "Two")), nexoPage = null, totalCount = 2),
                )
            val vm =
                DiscoverSectionViewModel(
                    catalogProvider = provider,
                    sectionTitle = "Science fiction",
                    sort = null,
                    sourceId = BUILTIN_GUTENDEX,
                    term = "science fiction",
                )

            assertEquals(2, vm.uiState.value.nextPage)
            vm.loadNextPage()

            assertEquals(2, vm.uiState.value.books.size)
            assertNull(vm.uiState.value.nextPage)
            assertEquals(listOf(1, 2), provider.searchSourceCalls.map { it.third })
        }

    @Test
    fun missingOrAmbiguousSelectorFailsClosedWithoutFetching() =
        runTest {
            val provider = FakeSectionProvider()

            val neither = DiscoverSectionViewModel(provider, "Empty", sort = null, sourceId = null)
            assertEquals(DiscoverStatus.EMPTY, neither.uiState.value.status)
            assertNull(neither.uiState.value.nextPage)

            // Sort plus a source selector is malformed and must not pick a seam.
            val both =
                DiscoverSectionViewModel(
                    provider,
                    "Ambiguous",
                    sort = CatalogFeaturedSort.POPULAR,
                    sourceId = "builtin:gutendex",
                )
            assertEquals(DiscoverStatus.EMPTY, both.uiState.value.status)

            assertTrue(provider.featuredCalls.isEmpty())
            assertTrue(provider.searchSourceCalls.isEmpty())
            assertTrue(provider.topicCalls.isEmpty())
        }

    /**
     * "Ver todo" on a topic shelf must page the SAME `?topic=` selector the rail
     * used. Handing the term to `searchSource` would answer 6 books for a shelf
     * whose topic query answers 3 530 — the rail bug, one screen deeper.
     */
    @Test
    fun topicSectionPagesTheTopicDoorNeverTheFreeTextSearch() =
        runTest {
            val provider =
                FakeSectionProvider(
                    firstPage = PagedResult(listOf(book("gutendex:1", "Dune")), 2, 3_530),
                    secondPage = PagedResult(listOf(book("gutendex:2", "Solaris")), null, 3_530),
                )
            val vm =
                DiscoverSectionViewModel(
                    provider,
                    "Ciencia ficción",
                    sort = null,
                    sourceId = null,
                    topicTerm = "science fiction",
                )
            assertEquals(DiscoverStatus.LOADED, vm.uiState.value.status)
            assertEquals(1, vm.uiState.value.books.size)
            vm.loadNextPage()

            assertEquals(listOf("science fiction" to 1, "science fiction" to 2), provider.topicCalls)
            assertTrue(provider.searchSourceCalls.isEmpty())
            assertTrue(provider.featuredCalls.isEmpty())
            assertEquals(3_530, vm.uiState.value.totalCount)
        }

    @Test
    fun emptyFirstPageIsEmptyAndExhausted() =
        runTest {
            val provider = FakeSectionProvider(firstPage = PagedResult(emptyList(), null, 0))
            val vm =
                DiscoverSectionViewModel(
                    provider,
                    "Recién agregados al catálogo",
                    sort = CatalogFeaturedSort.NEWEST,
                    sourceId = null,
                )
            assertEquals(DiscoverStatus.EMPTY, vm.uiState.value.status)
            assertNull(vm.uiState.value.nextPage)
            vm.loadNextPage()
            assertEquals(1, provider.featuredCalls.size)
        }

    @Test
    fun filters_reloadSectionOnLanguageAndSortAndFilterVisibleBooks() =
        runTest {
            val epubOpt = CatalogDownloadOption("epub", "https://example.org/1.epub", "EPUB", true)
            val pdfOpt = CatalogDownloadOption("pdf", "https://example.org/2.pdf", "PDF")
            val b1 = book("gutendex:1", "One").copy(downloadUrl = epubOpt.url, downloadOptions = listOf(epubOpt))
            val b2 = book("gutendex:2", "Two").copy(downloadUrl = pdfOpt.url, downloadOptions = listOf(pdfOpt))
            val b3 = book("gutendex:3", "Three")
            val provider = FakeSectionProvider(firstPage = PagedResult(listOf(b1, b2, b3), null, 3))
            val vm =
                DiscoverSectionViewModel(
                    catalogProvider = provider,
                    sectionTitle = "Populares",
                    sort = CatalogFeaturedSort.POPULAR,
                    sourceId = null,
                )

            assertEquals(3, vm.uiState.value.visibleBooks.size)

            vm.toggleDownloadableOnly()
            assertEquals(
                listOf("gutendex:1", "gutendex:2"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )

            vm.setFormatFilter(DiscoverFormatFilter.EPUB)
            assertEquals(
                listOf("gutendex:1"),
                vm.uiState.value.visibleBooks
                    .map { it.id },
            )

            vm.setLanguageFilter(DiscoverLanguageFilter.ES)
            assertEquals("es", provider.featuredLangCalls.last().third)

            vm.setSortOrder(DiscoverSortOrder.NEWEST)
            assertEquals(CatalogFeaturedSort.NEWEST, provider.featuredLangCalls.last().first)

            vm.clearFilters()
            assertEquals(DiscoverLanguageFilter.ALL, vm.uiState.value.filters.language)
            assertEquals(DiscoverFormatFilter.ALL, vm.uiState.value.filters.format)
            assertEquals(DiscoverSortOrder.RELEVANCE, vm.uiState.value.filters.sort)
            assertEquals(3, vm.uiState.value.visibleBooks.size)
        }

    @Test
    fun topicSection_deduplicatesNormalizedTitlesWithinAndAcrossPagesPreferringCover() =
        runTest {
            val frankenstein = book("gutendex:84", "Frankenstein").copy(coverUrl = "https://covers.example/84.jpg")
            val jekyllNoCover = book("gutendex:42", "The Strange Case of Dr. Jekyll and Mr. Hyde").copy(coverUrl = null)
            val timeMachine = book("gutendex:35", "The Time Machine").copy(coverUrl = "https://covers.example/35.jpg")
            val jekyllCovered =
                book("gutendex:43", "the strange case of dr jekyll and mr hyde!")
                    .copy(coverUrl = "https://covers.example/43.jpg")
            val jekyllPage2 =
                book("gutendex:44", "The Strange Case of Dr. Jekyll and Mr. Hyde.")
                    .copy(coverUrl = "https://covers.example/44.jpg")
            val dune = book("gutendex:99", "Dune").copy(coverUrl = "https://covers.example/99.jpg")
            val provider =
                FakeSectionProvider(
                    firstPage =
                        PagedResult(
                            listOf(frankenstein, jekyllNoCover, timeMachine, jekyllCovered),
                            nexoPage = 2,
                            totalCount = 6,
                        ),
                    secondPage = PagedResult(listOf(jekyllPage2, dune), nexoPage = null, totalCount = 6),
                )
            val vm =
                DiscoverSectionViewModel(
                    catalogProvider = provider,
                    sectionTitle = "Ciencia ficción",
                    sort = null,
                    sourceId = null,
                    topicTerm = "science fiction",
                )

            assertEquals(
                listOf("gutendex:84", "gutendex:43", "gutendex:35"),
                vm.uiState.value.books
                    .map { it.id },
            )

            vm.loadNextPage()
            assertEquals(
                listOf("gutendex:84", "gutendex:43", "gutendex:35", "gutendex:99"),
                vm.uiState.value.books
                    .map { it.id },
            )
        }

    @Test
    fun sectionViewModel_supportsInAppAudiobookDownloadAndListenNow() =
        runTest {
            val track =
                CatalogAudioTrack(
                    index = 0,
                    title = "Chapter 1",
                    remoteUrl = "https://archive.org/download/lv1/ch1.mp3",
                    durationMs = 120_000L,
                    byteSize = 1_024L,
                )
            val audiobook =
                CatalogBook(
                    id = "librivox:10",
                    provider = BUILTIN_LIBRIVOX,
                    title = "Don Quijote Audio",
                    authors = listOf("Cervantes"),
                    coverUrl = "https://archive.org/services/img/lv1",
                    languages = listOf("es"),
                    subjects = emptyList(),
                    downloadUrl = null,
                    mediaType = CatalogMediaType.AUDIOBOOK,
                    durationSeconds = 120,
                    tracks = listOf(track),
                )
            val localBook =
                Book(
                    id = "local-audio-1",
                    title = audiobook.title,
                    author = "Cervantes",
                    coverPath = null,
                    filePath = "/tmp/lv1",
                    format = BookFormat.AUDIOBOOK.id,
                    updatedAtEpochMillis = 0L,
                )
            val downloader = mockk<AudiobookDownloader>()
            coEvery { downloader.saveForStreaming("account-1", audiobook) } returns localBook
            coEvery { downloader.download("account-1", audiobook) } returns
                flowOf(
                    AudiobookDownloadState.Downloading(
                        AudiobookDownloadProgress(1, 1, 1_024L, 1_024L, 1f),
                    ),
                    AudiobookDownloadState.Success(localBook),
                )
            val vm =
                DiscoverSectionViewModelFactory(
                    catalogProvider = FakeSectionProvider(firstPage = PagedResult(listOf(audiobook), null, 1)),
                    sectionTitle = "Clásicos narrados",
                    sort = null,
                    sourceId = BUILTIN_LIBRIVOX,
                    activeUser = ActiveUserProvider().apply { set("account-1") },
                    audiobookDownloader = downloader,
                ).create(DiscoverSectionViewModel::class.java)

            vm.openDetail(audiobook.id)
            var openedId: String? = null
            vm.listenNow { openedId = it }
            assertEquals("local-audio-1", openedId)

            vm.startAudiobookDownload()
            assertTrue(vm.uiState.value.audiobookDownload is AudiobookDownloadState.Success)
            assertEquals(localBook, vm.uiState.value.ownedAudiobook)
        }

    @Test
    fun topicSectionPropagatesSortOrderToCatalogProvider() =
        runTest {
            val provider =
                FakeSectionProvider(
                    firstPage =
                        PagedResult(
                            results =
                                listOf(
                                    CatalogBook(
                                        id = "gutendex:1",
                                        provider = BUILTIN_GUTENDEX,
                                        title = "Aventura",
                                        authors = listOf("Autor"),
                                        coverUrl = null,
                                        languages = listOf("es"),
                                        subjects = listOf("Adventure"),
                                        downloadUrl = "https://example.org/1.epub",
                                    ),
                                ),
                            nexoPage = null,
                            totalCount = 1,
                        ),
                )
            val vm =
                DiscoverSectionViewModel(
                    catalogProvider = provider,
                    sectionTitle = "Aventura",
                    sort = null,
                    sourceId = null,
                    topicTerm = "adventure",
                    initialLanguage = DiscoverLanguageFilter.ES,
                )

            assertEquals(listOf("adventure" to DiscoverSortOrder.RELEVANCE), provider.topicSortCalls)

            vm.setSortOrder(DiscoverSortOrder.NEWEST)

            assertEquals(
                listOf(
                    "adventure" to DiscoverSortOrder.RELEVANCE,
                    "adventure" to DiscoverSortOrder.NEWEST,
                ),
                provider.topicSortCalls,
            )
        }
}
