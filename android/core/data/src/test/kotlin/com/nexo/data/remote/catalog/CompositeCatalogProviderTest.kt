package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.catalogError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

/** Offline mirror of the desktop composite suite (same fixtures, fake sources). */
@OptIn(ExperimentalCoroutinesApi::class)
class CompositeCatalogProviderTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun fixture(name: String): String =
        javaClass.classLoader
            ?.getResourceAsStream("catalog/$name")
            ?.bufferedReader()
            ?.readText()
            ?: error("missing test fixture catalog/$name")

    private inner class FakeGutendex(
        var calls: Int = 0,
    ) : GutendexDataSource(
            FakeCatalogHttpTransport({ error("no I/O in composite test") }),
        ) {
        override suspend fun search(
            query: String,
            page: Int,
            pageSize: Int,
        ): CatalogSearchResult {
            calls += 1
            val data = json.decodeFromString<GutendexSearchResponse>(fixture("gutendex-search.json"))
            val books = data.results.mapNotNull(::mapGutendexBook)
            return CatalogSearchResult(books, data.count ?: books.size)
        }

        override suspend fun getById(numericId: Int): CatalogBook {
            calls += 1
            val data = json.decodeFromString<GutendexSearchResponse>(fixture("gutendex-search.json"))
            val record =
                data.results.firstOrNull { it.id == numericId }
                    ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $numericId")
            return mapGutendexBook(record)
                ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "gutendex book $numericId unavailable")
        }
    }

    private inner class FakeOpenLibrary(
        var calls: Int = 0,
    ) : OpenLibraryDataSource(
            FakeCatalogHttpTransport({ error("no I/O in composite test") }),
            RateLimiter(0L),
        ) {
        override suspend fun search(
            query: String,
            page: Int,
            pageSize: Int,
        ): CatalogSearchResult {
            calls += 1
            val data =
                json.decodeFromString<OpenLibrarySearchResponse>(fixture("openlibrary-search.json"))
            val books = data.docs.mapNotNull(::mapOpenLibraryDoc)
            return CatalogSearchResult(books, data.numFound ?: books.size)
        }
    }

    private fun provider(
        g: FakeGutendex,
        o: FakeOpenLibrary,
    ) = CompositeCatalogProvider(
        listOf(GutendexCatalogProvider(g), OpenLibraryCatalogProvider(o)),
    )

    @Test fun search_rejectsPageBelow1BeforeAnyIo() =
        runTest {
            val g = FakeGutendex()
            val o = FakeOpenLibrary()
            try {
                provider(g, o).search("x", 0)
                fail("expected CatalogException")
            } catch (err: CatalogException) {
                assertEquals(CatalogErrorCode.INVALID_PAGE, err.code)
            }
            assertEquals(0, g.calls)
            assertEquals(0, o.calls)
        }

    @Test fun search_mergesWithGutendexAuthorityAndOlCoverFallback() =
        runTest {
            val g = FakeGutendex()
            val o = FakeOpenLibrary()
            val page = provider(g, o).search("pride", 1)
            assertEquals(3, page.totalCount)
            assertEquals(2, page.results.size)
            val pride = page.results.first { it.id == "gutendex:1342" }
            // U2: Gutendex cover is derived from the record id (Gutenberg cache),
            // so it wins over the OL cover fallback for this book.
            assertEquals("https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg", pride.coverUrl)
            assertFalse(page.results.any { it.title == "Borrow Restricted Title" })
            // Debounced fan-out hit both sources exactly once.
            assertEquals(1, g.calls)
            assertEquals(1, o.calls)
        }

    @Test fun getDetails_resolvesGutendexIdsAnd404sUnknownPrefixes() =
        runTest {
            val g = FakeGutendex()
            val o = FakeOpenLibrary()
            val catalog = provider(g, o)
            assertEquals("gutendex:1342", catalog.getDetails("gutendex:1342").id)
            for (id in listOf("openlibrary:/works/OL11W", "gutendex:99991", "gutendex:abc")) {
                try {
                    catalog.getDetails(id)
                    fail("expected CatalogException for $id")
                } catch (err: CatalogException) {
                    assertEquals(CatalogErrorCode.NOT_FOUND, err.code)
                }
            }
        }

    @Test fun resolveDownloadUrl_delegatesToPurePriorityFunction() =
        runTest {
            val catalog = provider(FakeGutendex(), FakeOpenLibrary())
            assertEquals(
                "https://example.com/b.txt",
                catalog.resolveDownloadUrl(mapOf("text/plain" to "https://example.com/b.txt"), true),
            )
        }

    private class FakeTopicGutendex(
        private val onTopic: suspend (String, Int, String?) -> PagedResult,
    ) : CatalogProvider {
        var topicCalls: Int = 0

        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult = PagedResult(emptyList(), null, 0)

        override suspend fun topic(
            term: String,
            page: Int,
        ): PagedResult = topic(term, page, null)

        override suspend fun topic(
            term: String,
            page: Int,
            language: String?,
        ): PagedResult {
            topicCalls += 1
            return onTopic(term, page, language)
        }

        override fun supportsTopic(): Boolean = true

        override suspend fun getDetails(id: String): CatalogBook = throw catalogError(CatalogErrorCode.NOT_FOUND, "unused")

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String = "n/a"

        override fun listSources(): List<CatalogSourceInfo> = listOf(CatalogSourceInfo(BUILTIN_GUTENDEX, PROVIDER_LABEL_GUTENDEX, CatalogSourceKind.BUILTIN))
    }

    private class FakeInternetArchiveEbooks(
        private val onSearch: suspend (String, Int, String?) -> PagedResult,
    ) : CatalogProvider {
        val searchCalls = mutableListOf<Triple<String, Int, String?>>()

        override suspend fun search(
            query: String,
            page: Int,
        ): PagedResult = search(query, page, null, com.nexo.domain.discover.DiscoverSortOrder.RELEVANCE)

        override suspend fun search(
            query: String,
            page: Int,
            language: String?,
            sort: com.nexo.domain.discover.DiscoverSortOrder,
        ): PagedResult {
            searchCalls.add(Triple(query, page, language))
            return onSearch(query, page, language)
        }

        override suspend fun getDetails(id: String): CatalogBook = throw catalogError(CatalogErrorCode.NOT_FOUND, "unused")

        override fun resolveDownloadUrl(
            formats: Map<String, String>,
            preferEpub: Boolean,
        ): String = "n/a"

        override fun listSources(): List<CatalogSourceInfo> =
            listOf(
                CatalogSourceInfo(
                    BUILTIN_INTERNET_ARCHIVE_EBOOKS,
                    PROVIDER_LABEL_INTERNET_ARCHIVE_EBOOKS,
                    CatalogSourceKind.BUILTIN,
                ),
            )
    }

    private fun sampleBook(
        id: String,
        provider: String,
        title: String,
    ) = CatalogBook(
        id = id,
        provider = provider,
        title = title,
        authors = listOf("Author"),
        coverUrl = "https://covers.example/$id.jpg",
        languages = listOf("es"),
        subjects = listOf("science fiction"),
        downloadUrl = "https://example.org/$id.epub",
    )

    @Test fun topic_fallsBackToInternetArchiveEbooksWhenGutendexFails() =
        runTest {
            val gutendex =
                FakeTopicGutendex { _, _, _ ->
                    throw catalogError(CatalogErrorCode.UPSTREAM_ERROR, "gutendex down")
                }
            val iaBook = sampleBook("internet-archive-ebooks:sf-1", BUILTIN_INTERNET_ARCHIVE_EBOOKS, "IA Sci-Fi")
            val ia =
                FakeInternetArchiveEbooks { _, _, _ ->
                    PagedResult(listOf(iaBook), null, 1)
                }
            val composite = CompositeCatalogProvider(listOf(gutendex, ia), cache = InMemoryDiscoverCache())

            val result = composite.topic("science fiction", 1, "es")

            assertEquals(1, gutendex.topicCalls)
            assertEquals(listOf(Triple("science fiction", 1, "es")), ia.searchCalls)
            assertEquals(listOf(iaBook.id), result.results.map { it.id })
        }

    @Test fun topic_fallsBackToInternetArchiveEbooksWhenGutendexReturnsEmpty() =
        runTest {
            val gutendex = FakeTopicGutendex { _, _, _ -> PagedResult(emptyList(), null, 0) }
            val iaBook = sampleBook("internet-archive-ebooks:hist-1", BUILTIN_INTERNET_ARCHIVE_EBOOKS, "IA History")
            val ia = FakeInternetArchiveEbooks { _, _, _ -> PagedResult(listOf(iaBook), null, 1) }
            val composite = CompositeCatalogProvider(listOf(gutendex, ia), cache = InMemoryDiscoverCache())

            val result = composite.topic("history", 1, "es")

            assertEquals(1, gutendex.topicCalls)
            assertEquals(listOf(Triple("history", 1, "es")), ia.searchCalls)
            assertEquals(listOf(iaBook.id), result.results.map { it.id })
        }

    @Test fun topic_doesNotFallbackWhenGutendexReturnsResultsAndUsesTopicCache() =
        runTest {
            val gutendexBook = sampleBook("gutendex:42", BUILTIN_GUTENDEX, "Gutendex Sci-Fi")
            val gutendex = FakeTopicGutendex { _, _, _ -> PagedResult(listOf(gutendexBook), null, 1) }
            val ia = FakeInternetArchiveEbooks { _, _, _ -> error("IA fallback must not run when Gutendex succeeds") }
            val cache = InMemoryDiscoverCache()
            val composite = CompositeCatalogProvider(listOf(gutendex, ia), cache = cache)

            val first = composite.topic("science fiction", 1, "en")
            val second = composite.topic("science fiction", 1, "en")

            assertEquals(listOf("gutendex:42"), first.results.map { it.id })
            assertEquals(listOf("gutendex:42"), second.results.map { it.id })
            assertEquals(1, gutendex.topicCalls)
            assertEquals(0, ia.searchCalls.size)
        }

    @Test fun getDetails_routesArchiveAudiobookPrefixToInternetArchiveProvider() =
        runTest {
            val detailBody =
                """
                {
                  "metadata": {
                    "identifier": "odyssey_audio",
                    "title": "The Odyssey",
                    "creator": "Homer",
                    "language": "English"
                  },
                  "files": [
                    {"name": "01.mp3", "format": "VBR MP3", "title": "Chapter 1", "track": "1", "length": "5:00", "size": "1000"}
                  ]
                }
                """.trimIndent()
            val transport = FakeCatalogHttpTransport(handler = { CatalogHttpResponse(200, detailBody) })
            val iaAudio = InternetArchiveCatalogProvider(InternetArchiveDataSource(transport))
            val composite = CompositeCatalogProvider(listOf(iaAudio))

            val detail = composite.getDetails("archive:odyssey_audio")

            assertEquals("archive:odyssey_audio", detail.id)
            assertEquals(BUILTIN_INTERNET_ARCHIVE, detail.provider)
            assertEquals(1, detail.tracks.size)
        }
}
