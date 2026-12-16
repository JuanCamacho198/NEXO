package com.nexo.data.repository

import com.nexo.data.epub.EpubMetadata
import com.nexo.data.epub.EpubParserService
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.BookEntity
import com.nexo.data.pdf.PdfMetadata
import com.nexo.data.pdf.PdfParserService
import com.nexo.data.storage.CoverStorage
import com.nexo.domain.model.BookImportRequest
import com.nexo.testutil.FakeBookDao
import com.nexo.testutil.FakeReadingProgressDao
import com.nexo.testutil.FakeReadingStatsDao
import com.nexo.testutil.TEST_USER_ID
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * Provenance contract for addon-sourced books: the row keeps the addon id, the
 * frozen protocol item id and the ISBN, and [LibraryRepositoryImpl.findOwned]
 * answers the pre-download ownership check from those columns.
 */
class BookProvenanceTest {
    private val addonId = "0123456789abcdef"
    private val sourceItemId = "gutenberg:1342"

    private fun repository(dao: FakeBookDao): LibraryRepositoryImpl =
        LibraryRepositoryImpl(
            appContext = mockk(),
            bookDao = dao,
            readingProgressDao = FakeReadingProgressDao(),
            readingStatsDao = FakeReadingStatsDao(),
            epubParserService = FakeEpubParserService(Result.success(EpubMetadata(title = "Pride and Prejudice", author = "Jane Austen", coverImageBytes = null))),
            pdfParserService = FakePdfParserService(Result.success(PdfMetadata("PDF Book", null, 10, 100))),
            coverStorage = FakeCoverStorage(),
            outboxDao = mockk<SyncOutboxDao>(relaxed = true),
        )

    @Test
    fun importBookFromEpub_writesProvenanceFromRequestOntoRow() =
        runBlocking {
            val dao = FakeBookDao()

            val result =
                repository(dao).importBookFromEpub(
                    userId = TEST_USER_ID,
                    request =
                        BookImportRequest(
                            sourcePath = "content://books/1342.epub",
                            fallbackTitle = "1342.epub",
                            sourceAddonId = addonId,
                            sourceItemId = sourceItemId,
                            isbn13 = "9780141439518",
                        ),
                    inputStreamProvider = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
                )

            assertTrue(result.isSuccess)
            val inserted = dao.books.values.singleOrNull()
            assertNotNull(inserted)
            assertEquals(addonId, inserted?.sourceAddonId)
            assertEquals(sourceItemId, inserted?.sourceItemId)
            assertEquals("9780141439518", inserted?.isbn13)
            assertEquals(sourceItemId, result.getOrNull()?.sourceItemId)
        }

    @Test
    fun importBookFromEpub_leavesProvenanceNullWhenCallerOmitsIt() =
        runBlocking {
            val dao = FakeBookDao()

            val result =
                repository(dao).importBookFromEpub(
                    userId = TEST_USER_ID,
                    request = BookImportRequest(sourcePath = "content://books/local.epub", fallbackTitle = "local.epub"),
                    inputStreamProvider = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
                )

            assertTrue(result.isSuccess)
            val inserted = dao.books.values.singleOrNull()
            assertNotNull(inserted)
            assertNull(inserted?.sourceAddonId)
            assertNull(inserted?.sourceItemId)
            assertNull(inserted?.isbn13)
        }

    @Test
    fun findOwned_returnsBookCarryingTheSourceItemId() =
        runBlocking {
            val dao = FakeBookDao()
            dao.upsert(ownedEntity(id = "owned-book", sourceItemId = sourceItemId))
            dao.upsert(ownedEntity(id = "other-book", sourceItemId = "gutenberg:84"))

            val owned = repository(dao).findOwned(sourceItemId)

            assertEquals("owned-book", owned?.id)
            assertEquals(sourceItemId, owned?.sourceItemId)
        }

    @Test
    fun findOwned_returnsNullWhenNoBookCarriesTheItemId() =
        runBlocking {
            val dao = FakeBookDao()
            dao.upsert(ownedEntity(id = "owned-book", sourceItemId = "gutenberg:84"))

            assertNull(repository(dao).findOwned(sourceItemId))
        }

    @Test
    fun findOwned_ignoresSoftDeletedBooks() =
        runBlocking {
            val dao = FakeBookDao()
            dao.upsert(ownedEntity(id = "deleted-book", sourceItemId = sourceItemId))
            dao.deleteBook("deleted-book", TEST_USER_ID, deletedAt = 99L)

            assertNull(repository(dao).findOwned(sourceItemId))
        }

    private fun ownedEntity(
        id: String,
        sourceItemId: String,
    ) = BookEntity(
        id = id,
        title = "Pride and Prejudice",
        author = "Jane Austen",
        coverPath = null,
        filePath = "/books/$id.epub",
        format = "epub",
        updatedAtEpochMillis = 10L,
        sourceAddonId = addonId,
        sourceItemId = sourceItemId,
        isbn13 = "9780141439518",
        userId = TEST_USER_ID,
    )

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
