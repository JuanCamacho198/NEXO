package com.nexo.data.repository

import com.nexo.data.local.entity.BookEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.domain.model.ReadingStatus
import com.nexo.testutil.FakeBookDao
import com.nexo.testutil.FakeSyncOutboxDao
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookUserStateWriterTest {
    private val bookDao = FakeBookDao()
    private val outbox = FakeSyncOutboxDao()
    private var now = 1_800_000_000_000L
    private val writer = BookUserStateWriter(bookDao, outbox, null) { now }

    private fun seed(status: String? = null) {
        bookDao.books["b1"] =
            BookEntity(
                id = "b1",
                title = "T",
                author = null,
                coverPath = null,
                filePath = "/b.epub",
                format = "epub",
                readingStatus = status,
                updatedAtEpochMillis = 1L,
                userId = "u",
            )
    }

    private fun payloads() = outbox.items.associate { it.entityId to JSONObject(it.payloadJson) }

    @Test
    fun `setRating stamps locally and queues one BOOK_STATE item`() =
        runBlocking {
            seed()
            writer.setRating("b1", "u", 9)
            val book = bookDao.books.getValue("b1")
            assertEquals(9, book.userRating)
            assertEquals(now, book.ratingUpdatedAtEpochMillis)
            val item = outbox.items.single()
            assertEquals(SyncEntityType.BOOK_STATE.name, item.entityType)
            assertEquals("b1:rating", item.entityId)
            assertEquals("u", item.userId)
            val json = JSONObject(item.payloadJson)
            assertEquals("rating", json.getString("field"))
            assertEquals(4.5, json.getDouble("value"), 0.0)
            assertEquals("2027-01-15T08:00:00Z", json.getString("updatedAt"))
        }

    @Test
    fun `setRating rejects values outside 1 to 10 half-units`() =
        runBlocking {
            seed()
            for (bad in listOf(0, 11, -1)) {
                assertTrue(runCatching { writer.setRating("b1", "u", bad) }.exceptionOrNull() is IllegalArgumentException)
            }
            assertTrue(outbox.items.isEmpty())
        }

    @Test
    fun `setStatus and setFavorite queue their own items and leave other fields alone`() =
        runBlocking {
            seed()
            writer.setRating("b1", "u", 2)
            now += 1000
            writer.setStatus("b1", "u", ReadingStatus.COMPLETED)
            writer.setFavorite("b1", "u", true)
            val book = bookDao.books.getValue("b1")
            assertEquals(2, book.userRating)
            assertEquals("completed", book.readingStatus)
            assertTrue(book.isFavorite)
            val queued = payloads()
            assertEquals(setOf("b1:rating", "b1:readingStatus", "b1:favorite"), queued.keys)
            assertEquals("completed", queued.getValue("b1:readingStatus").getString("value"))
            assertEquals(true, queued.getValue("b1:favorite").getBoolean("value"))
        }

    @Test
    fun `clearing a field queues a null value and repeated edits coalesce`() =
        runBlocking {
            seed()
            writer.setRating("b1", "u", 5)
            now += 1000
            writer.setRating("b1", "u", null)
            val item = outbox.items.single()
            assertTrue(JSONObject(item.payloadJson).isNull("value"))
            assertNull(bookDao.books.getValue("b1").userRating)
        }

    @Test
    fun `stamps stay strictly increasing within the same millisecond`() =
        runBlocking {
            seed()
            writer.setFavorite("b1", "u", true)
            writer.setFavorite("b1", "u", false)
            assertEquals(now + 1, bookDao.books.getValue("b1").favoriteUpdatedAtEpochMillis)
        }

    @Test
    fun `progress increase releases a manual to_read and queues the clear`() =
        runBlocking {
            seed(status = "to_read")
            writer.onProgressIncreased("b1", "u", 0f, 2f)
            assertNull(bookDao.books.getValue("b1").readingStatus)
            assertTrue(JSONObject(outbox.items.single().payloadJson).isNull("value"))
        }

    @Test
    fun `progress increase keeps a manual completed and queues nothing`() =
        runBlocking {
            seed(status = "completed")
            writer.onProgressIncreased("b1", "u", 0f, 2f)
            assertEquals("completed", bookDao.books.getValue("b1").readingStatus)
            assertTrue(outbox.items.isEmpty())
        }

    @Test
    fun `unknown book is a no-op`() =
        runBlocking {
            writer.setRating("missing", "u", 3)
            assertTrue(outbox.items.isEmpty())
        }
}
