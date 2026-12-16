package com.nexo.data.remote.sync

import com.nexo.data.local.dao.BookDao
import com.nexo.data.local.dao.BookmarkDao
import com.nexo.data.local.dao.HighlightDao
import com.nexo.data.local.dao.SyncFileMappingDao
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.session.SessionManager
import com.nexo.domain.model.AuthSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleDriveSyncServicePushKeepsSupabaseRowsTest {
    private val outboxDao = mockk<SyncOutboxDao>(relaxed = true)
    private val sessionManager = mockk<SessionManager>(relaxed = true)

    @After fun tearDown() = unmockkAll()

    @Test fun schedulePush_leavesSupabaseOwnedRowsInTheOutbox() =
        runBlocking {
            coEvery { sessionManager.ensureFreshSession() } returns Result.success(AuthSession(userId = "u1", email = "a@e.x"))
            val owned =
                listOf(SyncEntityType.BOOK_STATE, SyncEntityType.COLLECTION, SyncEntityType.COLLECTION_BOOK).mapIndexed { i, type ->
                    SyncOutboxEntity(
                        id = "o$i",
                        entityType = type.name,
                        entityId = "e$i",
                        operation = SyncOperation.UPDATE.name,
                        payloadJson = "{}",
                        createdAtEpochMillis = 1,
                        userId = "u1",
                    )
                }
            coEvery { outboxDao.getPendingItems("u1") } returns owned
            val service =
                GoogleDriveSyncService(
                    outboxDao = outboxDao,
                    bookDao = mockk<BookDao>(relaxed = true),
                    mappingDao = mockk<SyncFileMappingDao>(relaxed = true),
                    highlightDao = mockk<HighlightDao>(relaxed = true),
                    bookmarkDao = mockk<BookmarkDao>(relaxed = true),
                    sessionManager = sessionManager,
                    remoteDataSource = mockk(relaxed = true),
                    localBooksDir = createTempDir(),
                    isEnabled = { true },
                    tokenRefresher = { Result.success("a") },
                )

            assertTrue(service.schedulePush().isSuccess)

            coVerify(exactly = 0) { outboxDao.deleteById(any(), any()) }
        }
}
