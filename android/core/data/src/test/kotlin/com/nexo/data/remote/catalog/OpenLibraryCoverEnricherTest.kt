package com.nexo.data.remote.catalog

import com.nexo.data.epub.SimpleBookFormat
import com.nexo.data.epub.SimpleFormatCoverGenerator
import com.nexo.data.storage.CoverStorage
import com.nexo.domain.cover.FindBookCoverResult
import com.nexo.domain.cover.hasRealBookCover
import com.nexo.domain.model.Book
import com.nexo.domain.repository.LibraryRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenLibraryCoverEnricherTest {
    private val sampleBook =
        Book(
            id = "book-42",
            title = "Dune",
            author = "Frank Herbert",
            coverPath = null,
            filePath = "/books/dune.epub",
            format = "epub",
            isbn13 = "9780441172719",
            updatedAtEpochMillis = 100L,
        )

    @Test
    fun `hasRealBookCover rejects null blank svg and generated png placeholders`() {
        assertFalse(hasRealBookCover(null))
        assertFalse(hasRealBookCover(""))
        assertFalse(hasRealBookCover("   "))
        assertFalse(hasRealBookCover("/covers/book-1.svg"))
        assertFalse(hasRealBookCover("/covers/book-1.SVG?v=2"))
        assertFalse(hasRealBookCover("/covers/u1/book-1.generated.png"))
        assertFalse(hasRealBookCover("/covers/u1/book-1.GENERATED.PNG?v=1"))
        assertTrue(hasRealBookCover("/covers/book-1.jpg"))
        assertTrue(hasRealBookCover("https://covers.openlibrary.org/b/id/123-L.jpg"))
    }

    @Test
    fun `CoverImageValidator enforces https host allowlist magic bytes and non-1x1 size`() {
        assertTrue(CoverImageValidator.isAllowedCoverUrl("https://covers.openlibrary.org/b/id/123-L.jpg?default=false"))
        assertTrue(CoverImageValidator.isAllowedCoverUrl("https://ia800100.us.archive.org/book/cover.jpg"))
        assertFalse(CoverImageValidator.isAllowedCoverUrl("http://covers.openlibrary.org/b/id/123-L.jpg"))
        assertFalse(CoverImageValidator.isAllowedCoverUrl("https://evil.example.com/cover.jpg"))

        val validPng = SimpleFormatCoverGenerator.generatePngCover("Dune", "Frank Herbert", SimpleBookFormat.MOBI)
        assertTrue(CoverImageValidator.isValidCoverImageBytes(validPng))

        // Tiny 43-byte 1x1 GIF placeholder (like Open Library default missing cover)
        val tinyGif = ByteArray(43).apply { "GIF89a".toByteArray().copyInto(this) }
        assertFalse(CoverImageValidator.isValidCoverImageBytes(tinyGif))

        // Padded 1x1 GIF must still be rejected via dimension check
        val padded1x1Gif =
            ByteArray(300).apply {
                "GIF89a".toByteArray().copyInto(this)
                this[6] = 1
                this[7] = 0
                this[8] = 1
                this[9] = 0
            }
        assertFalse(CoverImageValidator.isValidCoverImageBytes(padded1x1Gif))

        // HTML error page bytes must be rejected
        assertFalse(CoverImageValidator.isValidCoverImageBytes("<html><body>Not found</body></html>".repeat(20).toByteArray()))
    }

    @Test
    fun `searchCoverCandidates prioritizes isbn and ranks exact title author matches`() =
        runTest {
            val urlsCalled = mutableListOf<String>()
            val transport =
                object : CatalogHttpTransport {
                    override suspend fun get(
                        url: String,
                        extraHeaders: Map<String, String>,
                    ): CatalogHttpResponse {
                        urlsCalled.add(url)
                        return CatalogHttpResponse(
                            status = 200,
                            body =
                                """
                                {
                                  "docs": [
                                    {"key": "/works/OL2W", "title": "Dune Companion", "author_name": ["Someone Else"], "cover_i": 111},
                                    {"key": "/works/OL1W", "title": "Dune", "author_name": ["Frank Herbert"], "cover_i": 999}
                                  ]
                                }
                                """.trimIndent(),
                        )
                    }
                }
            val dataSource = OpenLibraryDataSource(transport = transport, limiter = RateLimiter(0L))

            val candidates =
                dataSource.searchCoverCandidates(
                    OpenLibraryCoverSearchQuery(
                        title = "Dune",
                        author = "Frank Herbert",
                        isbn13 = "978-0-441-17271-9",
                    ),
                )

            assertEquals(1, urlsCalled.size)
            assertEquals("https://covers.openlibrary.org/b/isbn/9780441172719-L.jpg?default=false", candidates[0])
            assertEquals("https://covers.openlibrary.org/b/isbn/9780441172719-M.jpg?default=false", candidates[1])
            assertEquals("https://covers.openlibrary.org/b/id/999-L.jpg?default=false", candidates[2])
            assertEquals("https://covers.openlibrary.org/b/id/999-M.jpg?default=false", candidates[3])
        }

    @Test
    fun `findAndSaveCover falls back to next candidate persists cover and updates book row`() =
        runTest {
            val validPng = SimpleFormatCoverGenerator.generatePngCover("Dune", "Frank Herbert", SimpleBookFormat.FB2)
            val transport =
                object : CatalogHttpTransport {
                    override suspend fun get(
                        url: String,
                        extraHeaders: Map<String, String>,
                    ): CatalogHttpResponse =
                        CatalogHttpResponse(
                            status = 200,
                            body = """{"docs":[{"key":"/works/OL1W","title":"Dune","author_name":["Frank Herbert"],"cover_i":555}]}""",
                        )
                }
            val attempted = mutableListOf<String>()
            val downloader =
                object : RemoteCoverDownloader {
                    override suspend fun download(url: String): ByteArray? {
                        attempted.add(url)
                        return if (url.contains("/b/id/555-L")) validPng else null
                    }
                }
            val coverStorage = mockk<CoverStorage>()
            val libraryRepository = mockk<LibraryRepository>()
            coEvery { coverStorage.saveCover("book-42", validPng) } returns Result.success("/covers/u1/book-42.jpg")
            coEvery { libraryRepository.getBookById("book-42", "u1") } returns sampleBook
            coEvery {
                libraryRepository.updateBookMetadata(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } returns Result.success(Unit)

            val enricher =
                OpenLibraryCoverEnricher(
                    openLibraryDataSource = OpenLibraryDataSource(transport = transport, limiter = RateLimiter(0L)),
                    downloader = downloader,
                    coverStorage = coverStorage,
                    libraryRepository = libraryRepository,
                )

            val outcome =
                enricher
                    .findAndSaveCover(
                        bookId = "book-42",
                        userId = "u1",
                        title = "Dune",
                        author = "Frank Herbert",
                        isbn13 = "9780441172719",
                    ).getOrThrow()

            assertEquals(FindBookCoverResult.Updated("/covers/u1/book-42.jpg"), outcome)
            assertEquals(3, attempted.size)
            coVerify {
                libraryRepository.updateBookMetadata(
                    bookId = "book-42",
                    userId = "u1",
                    title = "Dune",
                    author = "Frank Herbert",
                    description = null,
                    coverPath = "/covers/u1/book-42.jpg",
                    genre = null,
                    language = null,
                    publisher = null,
                    tags = null,
                    publishedDate = null,
                )
            }
        }

    @Test
    fun `findAndSaveCover returns NotFound when no candidate yields a valid image`() =
        runTest {
            val transport =
                object : CatalogHttpTransport {
                    override suspend fun get(
                        url: String,
                        extraHeaders: Map<String, String>,
                    ): CatalogHttpResponse = CatalogHttpResponse(status = 200, body = """{"docs":[]}""")
                }
            val downloader =
                object : RemoteCoverDownloader {
                    override suspend fun download(url: String): ByteArray? = null
                }
            val enricher =
                OpenLibraryCoverEnricher(
                    openLibraryDataSource = OpenLibraryDataSource(transport = transport, limiter = RateLimiter(0L)),
                    downloader = downloader,
                    coverStorage = mockk(relaxed = true),
                    libraryRepository = mockk(relaxed = true),
                )

            val outcome =
                enricher
                    .findAndSaveCover(
                        bookId = "book-42",
                        userId = "u1",
                        title = "Unknown Book",
                        author = null,
                        isbn13 = null,
                    ).getOrThrow()

            assertEquals(FindBookCoverResult.NotFound, outcome)
        }
}
