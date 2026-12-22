package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogDownloadOption
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.catalogError
import com.nexo.domain.model.mapHttpStatusToCode
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Offline mirror of the desktop `catalog.test.ts` mapper suite (same fixtures). */
class CatalogMappersTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val gutendexRecords: List<GutendexRecord> by lazy {
        json.decodeFromString<GutendexSearchResponse>(fixture("gutendex-search.json")).results
    }

    private val olDocs: List<OpenLibraryDoc> by lazy {
        json.decodeFromString<OpenLibrarySearchResponse>(fixture("openlibrary-search.json")).docs
    }

    private fun fixture(name: String): String =
        javaClass.classLoader
            ?.getResourceAsStream("catalog/$name")
            ?.bufferedReader()
            ?.readText()
            ?: error("missing test fixture catalog/$name")

    // ── resolveDownloadUrl ──────────────────────────────────────────

    @Test fun resolveDownloadUrl_prefersEpubWhenRequested() {
        val formats =
            mapOf(
                "application/epub+zip" to "https://example.com/book.epub",
                "text/plain" to "https://example.com/book.txt",
            )
        assertEquals("https://example.com/book.epub", resolveDownloadUrl(formats, true))
    }

    @Test fun resolveDownloadUrl_fallsBackToTxtFirstWhenEpubNotPreferred() {
        val formats =
            mapOf(
                "application/epub+zip" to "https://example.com/book.epub",
                "text/plain" to "https://example.com/book.txt",
            )
        assertEquals("https://example.com/book.txt", resolveDownloadUrl(formats, false))
    }

    @Test fun resolveDownloadUrl_throwsUnavailableDownloadForEmptyFormats() {
        try {
            resolveDownloadUrl(emptyMap(), true)
            fail("expected CatalogException")
        } catch (err: CatalogException) {
            assertEquals(CatalogErrorCode.UNAVAILABLE_DOWNLOAD, err.code)
        }
    }

    @Test fun resolveDownloadUrl_rejectsNonHttpsUrls() {
        try {
            resolveDownloadUrl(mapOf("text/plain" to "http://example.com/book.txt"), false)
            fail("expected CatalogException")
        } catch (err: CatalogException) {
            assertEquals(CatalogErrorCode.UNAVAILABLE_DOWNLOAD, err.code)
        }
    }

    // ── PD predicates and mappers ───────────────────────────────────

    @Test fun gutendexMapper_excludesCopyrightedRecords() {
        assertFalse(isGutendexPublicDomain(gutendexRecords[1]))
        assertNull(mapGutendexBook(gutendexRecords[1]))
    }

    @Test fun gutendexMapper_mapsPublicDomainRecord() {
        val book = mapGutendexBook(gutendexRecords[0])
        assertEquals("gutendex:1342", book?.id)
        assertEquals("Pride and Prejudice", book?.title)
        assertEquals(listOf("Austen, Jane"), book?.authors)
    }

    @Test fun gutendexMapper_extractsSupportedDownloadOptionsWithCharsetVariantsAndOrdersEpubFirst() {
        val record =
            GutendexRecord(
                id = 1342,
                title = "Pride and Prejudice",
                authors = listOf(GutendexAuthor("Austen, Jane")),
                copyright = false,
                languages = listOf("en"),
                formats =
                    mapOf(
                        "application/x-mobipocket-ebook" to "https://www.gutenberg.org/ebooks/1342.kf8.images",
                        "application/rdf+xml" to "https://www.gutenberg.org/ebooks/1342.rdf",
                        "text/plain; charset=us-ascii" to "https://www.gutenberg.org/files/1342/1342.txt",
                        "text/plain; charset=utf-8" to "https://www.gutenberg.org/ebooks/1342.txt.utf-8",
                        "text/plain" to "https://www.gutenberg.org/files/1342/1342-0.zip",
                        "text/html" to "https://www.gutenberg.org/files/1342/1342-h.zip",
                        "text/html; charset=utf-8" to "https://www.gutenberg.org/files/1342/1342-h/1342-h.htm",
                        "application/pdf" to "https://www.gutenberg.org/ebooks/1342.pdf",
                        "text/markdown; charset=utf-8" to "https://example.org/1342.md",
                        "application/epub+zip" to "https://www.gutenberg.org/ebooks/1342.epub3.images",
                        "text/x-markdown" to "http://insecure.example.org/1342.md",
                    ),
            )

        val book = mapGutendexBook(record)

        assertEquals(
            listOf(
                CatalogDownloadOption(
                    format = "epub",
                    url = "https://www.gutenberg.org/ebooks/1342.epub3.images",
                    label = "EPUB",
                    isRecommended = true,
                ),
                CatalogDownloadOption(
                    format = "pdf",
                    url = "https://www.gutenberg.org/ebooks/1342.pdf",
                    label = "PDF",
                    isRecommended = false,
                ),
                CatalogDownloadOption(
                    format = "html",
                    url = "https://www.gutenberg.org/files/1342/1342-h/1342-h.htm",
                    label = "HTML",
                    isRecommended = false,
                ),
                CatalogDownloadOption(
                    format = "txt",
                    url = "https://www.gutenberg.org/ebooks/1342.txt.utf-8",
                    label = "TXT",
                    isRecommended = false,
                ),
                CatalogDownloadOption(
                    format = "md",
                    url = "https://example.org/1342.md",
                    label = "MD",
                    isRecommended = false,
                ),
            ),
            book?.downloadOptions,
        )
        assertEquals("https://www.gutenberg.org/ebooks/1342.epub3.images", book?.downloadUrl)
    }

    @Test fun gutendexMapper_fallsBackDownloadUrlToBestSupportedOptionWhenEpubAbsent() {
        val record =
            GutendexRecord(
                id = 42,
                title = "Plain Only",
                authors = listOf(GutendexAuthor("Author")),
                copyright = false,
                formats =
                    mapOf(
                        "application/x-mobipocket-ebook" to "https://www.gutenberg.org/ebooks/42.mobi",
                        "text/plain; charset=utf-8" to "https://www.gutenberg.org/ebooks/42.txt.utf-8",
                    ),
            )

        val book = mapGutendexBook(record)

        assertEquals(1, book?.downloadOptions?.size)
        assertEquals("txt", book?.downloadOptions?.first()?.format)
        assertFalse(book?.downloadOptions?.first()?.isRecommended ?: true)
        assertEquals("https://www.gutenberg.org/ebooks/42.txt.utf-8", book?.downloadUrl)
    }

    @Test fun openLibraryMapper_excludesBorrowableDocs() {
        assertFalse(isOpenLibraryPublic(olDocs[1]))
        assertNull(mapOpenLibraryDoc(olDocs[1]))
    }

    @Test fun openLibraryMapper_mapsPublicDocWithCoverUrl() {
        val book = mapOpenLibraryDoc(olDocs[0])
        assertEquals("https://covers.openlibrary.org/b/id/6794977-M.jpg", book?.coverUrl)
    }

    @Test fun openLibraryMapper_mapsPublicDocWithoutCoverToNull() {
        assertNull(mapOpenLibraryDoc(olDocs[2])?.coverUrl)
    }

    // ── merge and pagination ────────────────────────────────────────

    @Test fun mergeResults_gutendexWinsAndOlFillsCoverGap() {
        val gBooks = gutendexRecords.mapNotNull(::mapGutendexBook)
        val oBooks = olDocs.mapNotNull(::mapOpenLibraryDoc)
        val merged = mergeResults(gBooks, oBooks)
        val pride = merged.first { it.id == "gutendex:1342" }
        assertEquals(BUILTIN_GUTENDEX, pride.provider)
        // U2: Gutendex derives its own cover from the record id, so the
        // Gutenberg URL wins and OL no longer fills the gap for this book.
        assertEquals("https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg", pride.coverUrl)
        // Borrowable OL doc dropped by the mapper, so it never reaches the merge.
        assertFalse(merged.any { it.title == "Borrow Restricted Title" })
    }

    @Test fun pagination_resolvesTotalCountWithGutendexAuthority() {
        assertEquals(1200, resolveTotalCount(1200, 42))
        assertEquals(42, resolveTotalCount(null, 42))
        assertEquals(2, computeNextPage(1, 24, 1200))
        assertNull(computeNextPage(50, 24, 1200))
    }

    @Test fun normalizeMatchKey_treatsAuthorOrderAsEqual() {
        val a = normalizeMatchKey("Pride and Prejudice", listOf("Austen, Jane"))
        val b = normalizeMatchKey("Pride and Prejudice", listOf("Jane Austen"))
        assertEquals(a, b)
        assertTrue(a.isNotEmpty())
    }

    // ── error codes ─────────────────────────────────────────────────

    @Test fun catalogError_keepsStableCodesAndRetryableFlags() {
        assertEquals(CatalogErrorCode.RATE_LIMITED, mapHttpStatusToCode(429))
        assertEquals(CatalogErrorCode.NOT_FOUND, mapHttpStatusToCode(404))
        assertEquals(CatalogErrorCode.UPSTREAM_ERROR, mapHttpStatusToCode(503))
        assertTrue(catalogError(CatalogErrorCode.RATE_LIMITED).retryable)
        assertTrue(catalogError(CatalogErrorCode.NETWORK_ERROR).retryable)
        assertFalse(catalogError(CatalogErrorCode.NOT_FOUND).retryable)
    }
}
