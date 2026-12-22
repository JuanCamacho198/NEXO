package com.nexo.data.repository

import com.nexo.data.epub.EpubMetadata
import com.nexo.data.epub.EpubParserService
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.BookEntity
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.pdf.PdfMetadata
import com.nexo.data.pdf.PdfParserService
import com.nexo.data.remote.addons.LibraryMetaSource
import com.nexo.data.storage.CoverStorage
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookImportRequest
import com.nexo.testutil.FakeBookDao
import com.nexo.testutil.FakeReadingProgressDao
import com.nexo.testutil.FakeReadingStatsDao
import com.nexo.testutil.TEST_USER_ID
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Library-side metadata enrichment: the import path enriches the row it just
 * wrote, and the explicit per-book refresh re-asks with the cache bypassed.
 */
class LibraryRepositoryLibraryMetaTest {
    private fun repository(
        dao: FakeBookDao,
        outboxDao: SyncOutboxDao,
        libraryMeta: LibraryMetaSource? = null,
    ): LibraryRepositoryImpl =
        LibraryRepositoryImpl(
            appContext = mockk(),
            bookDao = dao,
            readingProgressDao = FakeReadingProgressDao(),
            readingStatsDao = FakeReadingStatsDao(),
            epubParserService = FakeEpubParserService(Result.success(EpubMetadata(title = "Pride and Prejudice", author = "Jane Austen", coverImageBytes = null))),
            pdfParserService = FakePdfParserService(Result.success(PdfMetadata("PDF Book", null, 10, 100))),
            coverStorage = FakeCoverStorage(),
            outboxDao = outboxDao,
            libraryMeta = { libraryMeta },
        )

    @Test
    fun importBookFromEpub_writesTheMergedFieldsOntoTheRow() =
        runBlocking {
            val dao = FakeBookDao()
            val outboxDao = mockk<SyncOutboxDao>(relaxed = true)
            val meta = FakeLibraryMetaSource { book, _ -> book.copy(description = "A novel", publisher = "Penguin") }

            val result =
                repository(dao, outboxDao, meta).importBookFromEpub(
                    userId = TEST_USER_ID,
                    request = BookImportRequest(sourcePath = "content://books/1342.epub", sourceItemId = "gutenberg:1342"),
                    inputStreamProvider = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
                )

            assertTrue(result.isSuccess)
            assertEquals("A novel", result.getOrNull()?.description)
            val stored = dao.books.values.singleOrNull()
            assertEquals("A novel", stored?.description)
            assertEquals("Penguin", stored?.publisher)
            // The enrichment happens before the single CREATE the import queues.
            coVerify(exactly = 1) { outboxDao.insert(any()) }
        }

    @Test
    fun importBookFromEpub_survivesAnEnrichmentThatThrows() =
        runBlocking {
            val dao = FakeBookDao()
            val outboxDao = mockk<SyncOutboxDao>(relaxed = true)
            val meta = FakeLibraryMetaSource { _, _ -> throw IllegalStateException("addon exploded") }

            val result =
                repository(dao, outboxDao, meta).importBookFromEpub(
                    userId = TEST_USER_ID,
                    request = BookImportRequest(sourcePath = "content://books/1342.epub", sourceItemId = "gutenberg:1342"),
                    inputStreamProvider = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
                )

            assertTrue(result.isSuccess)
            assertNull(result.getOrNull()?.description)
            coVerify(exactly = 1) { outboxDao.insert(any()) }
        }

    @Test
    fun importBookFromEpub_doesNothingWhenNoMetadataSourceIsWired() =
        runBlocking {
            val dao = FakeBookDao()

            val result =
                repository(dao, mockk<SyncOutboxDao>(relaxed = true)).importBookFromEpub(
                    userId = TEST_USER_ID,
                    request = BookImportRequest(sourcePath = "content://books/1342.epub", sourceItemId = "gutenberg:1342"),
                    inputStreamProvider = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
                )

            assertTrue(result.isSuccess)
            assertNull(
                dao.books.values
                    .singleOrNull()
                    ?.description,
            )
        }

    @Test
    fun refreshLibraryMetadata_forcesTheAskAndQueuesAnUpdate() =
        runBlocking {
            val dao = FakeBookDao()
            dao.upsert(ownedEntity("book-1"))
            val outboxDao = mockk<SyncOutboxDao>(relaxed = true)
            val meta = FakeLibraryMetaSource { book, _ -> book.copy(description = "A novel") }

            val result = repository(dao, outboxDao, meta).refreshLibraryMetadata("book-1", TEST_USER_ID)

            assertTrue(result.getOrNull() == true)
            assertEquals(listOf("book-1" to true), meta.calls)
            assertEquals("A novel", dao.books["book-1"]?.description)
            coVerify { outboxDao.insert(match<SyncOutboxEntity> { it.operation == SyncOperation.UPDATE.name }) }
        }

    @Test
    fun refreshLibraryMetadata_reportsNoChangeWhenTheAddonsAddNothing() =
        runBlocking {
            val dao = FakeBookDao()
            dao.upsert(ownedEntity("book-1"))
            val meta = FakeLibraryMetaSource { _, _ -> null }

            val result = repository(dao, mockk<SyncOutboxDao>(relaxed = true), meta).refreshLibraryMetadata("book-1", TEST_USER_ID)

            assertFalse(result.getOrNull() ?: true)
            assertNull(dao.books["book-1"]?.description)
        }

    @Test
    fun refreshLibraryMetadata_isFalseForAnUnknownBook() =
        runBlocking {
            val meta = FakeLibraryMetaSource { book, _ -> book }

            val result = repository(FakeBookDao(), mockk<SyncOutboxDao>(relaxed = true), meta).refreshLibraryMetadata("missing", TEST_USER_ID)

            assertFalse(result.getOrNull() ?: true)
            assertTrue(meta.calls.isEmpty())
        }

    @Test
    fun importBookFromEpub_flowsExtractedIsbn13IntoEnrichmentAndUsesFilenameFallback() =
        runBlocking {
            val dao = FakeBookDao()
            val outboxDao = mockk<SyncOutboxDao>(relaxed = true)
            var capturedBook: Book? = null
            val meta =
                FakeLibraryMetaSource { book, _ ->
                    capturedBook = book
                    // Simulate policy: fill only blank fields, never overwrite existing title/author/language
                    book.copy(
                        description = book.description ?: "Enriched synopsis",
                        publisher = book.publisher ?: "Tor Books",
                    )
                }
            val repo =
                LibraryRepositoryImpl(
                    appContext = mockk(),
                    bookDao = dao,
                    readingProgressDao = FakeReadingProgressDao(),
                    readingStatsDao = FakeReadingStatsDao(),
                    epubParserService =
                        FakeEpubParserService(
                            Result.success(
                                EpubMetadata(
                                    title = "",
                                    author = null,
                                    language = "en",
                                    coverImageBytes = null,
                                    isbn13 = "9780765326355",
                                ),
                            ),
                        ),
                    pdfParserService = FakePdfParserService(Result.success(PdfMetadata("PDF Book", null, 10, 100))),
                    coverStorage = FakeCoverStorage(),
                    outboxDao = outboxDao,
                    libraryMeta = { meta },
                )

            val result =
                repo.importBookFromEpub(
                    userId = TEST_USER_ID,
                    request =
                        BookImportRequest(
                            sourcePath = "content://books/way.epub",
                            fallbackTitle = "[epublibre] Brandon Sanderson - The Way of Kings (2010) (z-lib.org).epub",
                        ),
                    inputStreamProvider = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
                )

            assertTrue(result.isSuccess)
            val book = result.getOrThrow()
            assertEquals("9780765326355", capturedBook?.isbn13)
            assertEquals("The Way of Kings", book.title)
            assertEquals("Brandon Sanderson", book.author)
            assertEquals("2010", book.publishedDate)
            assertEquals("en", book.language)
            assertEquals("Enriched synopsis", book.description)
            assertEquals("Tor Books", book.publisher)
            assertEquals("9780765326355", dao.books[book.id]?.isbn13)
        }

    @Test
    fun importBookFromPdf_persistsExtractedMetadataAndIsbn13IntoEnrichment() =
        runBlocking {
            val dao = FakeBookDao()
            val outboxDao = mockk<SyncOutboxDao>(relaxed = true)
            var capturedBook: Book? = null
            val meta =
                FakeLibraryMetaSource { book, _ ->
                    capturedBook = book
                    book.copy(publisher = "O'Reilly")
                }
            val repo =
                LibraryRepositoryImpl(
                    appContext = mockk(),
                    bookDao = dao,
                    readingProgressDao = FakeReadingProgressDao(),
                    readingStatsDao = FakeReadingStatsDao(),
                    epubParserService = FakeEpubParserService(Result.failure(IllegalStateException("unused"))),
                    pdfParserService =
                        FakePdfParserService(
                            Result.success(
                                PdfMetadata(
                                    title = null,
                                    author = null,
                                    pageCount = 611,
                                    fileSizeBytes = 4096L,
                                    description = "Reliable systems",
                                    language = "en",
                                    tags = listOf("Databases", "Distributed Systems"),
                                    isbn13 = "9781449373320",
                                ),
                            ),
                        ),
                    coverStorage = FakeCoverStorage(),
                    outboxDao = outboxDao,
                    libraryMeta = { meta },
                )

            val result =
                repo.importBookFromPdf(
                    userId = TEST_USER_ID,
                    request =
                        BookImportRequest(
                            sourcePath = "content://books/ddia.pdf",
                            fallbackTitle = "Martin Kleppmann - Designing Data-Intensive Applications (2017) (libgen.li).pdf",
                        ),
                    file = java.io.File("ddia.pdf"),
                )

            assertTrue(result.isSuccess)
            val book = result.getOrThrow()
            assertEquals("9781449373320", capturedBook?.isbn13)
            assertEquals("Designing Data-Intensive Applications", book.title)
            assertEquals("Martin Kleppmann", book.author)
            assertEquals("Reliable systems", book.description)
            assertEquals("en", book.language)
            assertEquals("Databases, Distributed Systems", book.tags)
            assertEquals("2017", book.publishedDate)
            assertEquals("O'Reilly", book.publisher)
            assertEquals("9781449373320", dao.books[book.id]?.isbn13)
        }

    private fun ownedEntity(id: String) =
        BookEntity(
            id = id,
            title = "Pride and Prejudice",
            author = "Jane Austen",
            coverPath = null,
            filePath = "/books/$id.epub",
            format = "epub",
            totalPages = 432,
            updatedAtEpochMillis = 10L,
            sourceAddonId = "0123456789abcdef",
            sourceItemId = "gutenberg:1342",
            isbn13 = "9780141439518",
            userId = TEST_USER_ID,
        )

    private class FakeLibraryMetaSource(
        private val respond: (Book, Boolean) -> Book?,
    ) : LibraryMetaSource {
        val calls = mutableListOf<Pair<String, Boolean>>()

        override suspend fun enrich(
            book: Book,
            force: Boolean,
        ): Book? {
            calls += book.id to force
            return respond(book, force)
        }
    }

    private class FakeEpubParserService(
        private val result: Result<EpubMetadata>,
    ) : EpubParserService {
        override suspend fun extractMetadata(inputStream: java.io.InputStream): Result<EpubMetadata> = result
    }

    private class FakePdfParserService(
        private val result: Result<PdfMetadata>,
    ) : PdfParserService {
        override suspend fun extractMetadata(file: java.io.File): Result<PdfMetadata> = result

        override fun getPageCount(file: java.io.File): Int = 0
    }

    private class FakeCoverStorage : CoverStorage {
        override suspend fun saveCover(
            bookId: String,
            coverBytes: ByteArray,
        ): Result<String> = Result.success("/covers/$bookId.jpg")

        override suspend fun deleteCover(bookId: String): Result<Unit> = Result.success(Unit)
    }
}
