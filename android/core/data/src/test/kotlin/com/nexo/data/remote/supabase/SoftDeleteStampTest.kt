package com.nexo.data.remote.supabase

import com.nexo.data.local.entity.BookmarkEntity
import com.nexo.data.local.entity.HighlightEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.session.SessionManager
import com.nexo.domain.model.AuthSession
import com.nexo.testutil.FakeBookDao
import com.nexo.testutil.FakeBookmarkDao
import com.nexo.testutil.FakeHighlightDao
import com.nexo.testutil.FakeReadingSessionDao
import com.nexo.testutil.FakeSyncOutboxDao
import com.nexo.testutil.TEST_USER_ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SoftDeleteStampTest {
    private val deletedAt = 1_764_000_000_123L
    private val deletedAtIso = "2025-11-24T16:00:00.123Z"

    @Test
    fun softDeletePatch_movesUpdatedAtToTheDeletionTime() {
        val patch = SupabaseProgressDataSource.softDeletePatch(deletedAt)

        assertEquals(mapOf("deleted_at" to deletedAtIso, "updated_at" to deletedAtIso), patch)
    }

    @Test
    fun highlightDelete_isStampedWithTheLocalTombstoneTime() =
        runTest {
            val highlightDao = FakeHighlightDao()
            highlightDao.upsert(
                HighlightEntity(
                    id = "hl-1",
                    bookId = "book-1",
                    cfiRange = "epubcfi(/6/2!/4/2,/1:0,/1:5)",
                    textContent = "hello",
                    note = null,
                    color = "yellow",
                    updatedAtEpochMillis = deletedAt,
                    deletedAtEpochMillis = deletedAt,
                    userId = TEST_USER_ID,
                ),
            )
            val dataSource = mockk<SupabaseProgressDataSource>(relaxed = true)
            val outbox = FakeSyncOutboxDao()
            outbox.insert(deleteItem(SyncEntityType.HIGHLIGHT, "hl-1"))

            val sync = newSync(outbox, dataSource, StandardTestDispatcher(testScheduler), highlightDao = highlightDao)
            sync.startProcessing()
            runCurrent()

            coVerify(exactly = 1) { dataSource.softDeleteHighlight("hl-1", TEST_USER_ID, deletedAt) }
            assertEquals(0, outbox.getPendingItems(TEST_USER_ID).size)
            sync.stop()
        }

    @Test
    fun bookmarkDelete_isStampedWithTheLocalTombstoneTime() =
        runTest {
            val bookmarkDao = FakeBookmarkDao()
            bookmarkDao.upsert(
                BookmarkEntity(
                    id = "bm-1",
                    bookId = "book-1",
                    cfiLocation = "epubcfi(/6/2)",
                    titleOrSnippet = "",
                    updatedAtEpochMillis = deletedAt,
                    deletedAtEpochMillis = deletedAt,
                    userId = TEST_USER_ID,
                ),
            )
            val dataSource = mockk<SupabaseProgressDataSource>(relaxed = true)
            val outbox = FakeSyncOutboxDao()
            outbox.insert(deleteItem(SyncEntityType.BOOKMARK, "bm-1"))

            val sync = newSync(outbox, dataSource, StandardTestDispatcher(testScheduler), bookmarkDao = bookmarkDao)
            sync.startProcessing()
            runCurrent()

            coVerify(exactly = 1) { dataSource.softDeleteBookmark("bm-1", TEST_USER_ID, deletedAt) }
            sync.stop()
        }

    private fun deleteItem(
        type: SyncEntityType,
        entityId: String,
    ) = SyncOutboxEntity(
        id = "outbox-$entityId",
        entityType = type.name,
        entityId = entityId,
        operation = SyncOperation.DELETE.name,
        payloadJson = "{}",
        createdAtEpochMillis = 1L,
        userId = TEST_USER_ID,
    )

    private fun newSync(
        outbox: FakeSyncOutboxDao,
        dataSource: SupabaseProgressDataSource,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        bookmarkDao: FakeBookmarkDao = FakeBookmarkDao(),
        highlightDao: FakeHighlightDao = FakeHighlightDao(),
    ): SupabaseProgressSync {
        val session = AuthSession(userId = TEST_USER_ID, email = "test@example.com")
        val sessionManager = mockk<SessionManager>(relaxed = true)
        coEvery { sessionManager.getCurrentSession() } returns Result.success(session)
        coEvery { sessionManager.ensureFreshSession() } returns Result.success(session)
        return SupabaseProgressSync(
            outboxDao = outbox,
            bookDao = FakeBookDao(),
            readingProgressDao = mockk(relaxed = true),
            bookmarkDao = bookmarkDao,
            highlightDao = highlightDao,
            readingSessionDao = FakeReadingSessionDao(),
            sessionManager = sessionManager,
            dataSource = dataSource,
            ioDispatcher = dispatcher,
        )
    }
}
