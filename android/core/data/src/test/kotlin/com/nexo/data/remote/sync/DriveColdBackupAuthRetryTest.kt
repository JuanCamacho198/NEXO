package com.nexo.data.remote.sync

import com.nexo.data.local.dao.BookDao
import com.nexo.data.local.dao.BookmarkDao
import com.nexo.data.local.dao.HighlightDao
import com.nexo.data.local.dao.ReadingProgressDao
import com.nexo.data.local.dao.ReadingSessionDao
import com.nexo.data.session.SessionManager
import com.nexo.domain.error.AppError
import com.nexo.domain.error.ErrorCategory
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveColdBackupAuthRetryTest {
    private val remote: StorageSyncRemoteDataSource = mockk(relaxed = true)
    private val sessionManager: SessionManager = mockk(relaxed = true)

    private fun authError() = AppError(ErrorCategory.AUTH, "AUTH_EXPIRED", "401 Invalid Credentials", "Drive")

    private val bookDao: BookDao = mockk(relaxed = true)
    private val highlightDao: HighlightDao = mockk(relaxed = true)
    private val bookmarkDao: BookmarkDao = mockk(relaxed = true)
    private val progressDao: ReadingProgressDao = mockk(relaxed = true)
    private val sessionDao: ReadingSessionDao = mockk(relaxed = true)

    private fun service(refresher: suspend () -> Result<String>): DriveColdBackupService {
        coEvery { bookDao.observeAllBooks("u1") } returns MutableStateFlow(emptyList())
        coEvery { highlightDao.observeAllHighlights("u1") } returns MutableStateFlow(emptyList())
        coEvery { bookmarkDao.observeAllBookmarks("u1") } returns MutableStateFlow(emptyList())
        coEvery { progressDao.getAll("u1") } returns emptyList()
        coEvery { sessionDao.getAll("u1") } returns emptyList()
        return DriveColdBackupService(
            remoteDataSource = remote,
            bookDao = bookDao,
            readingProgressDao = progressDao,
            highlightDao = highlightDao,
            bookmarkDao = bookmarkDao,
            readingSessionDao = sessionDao,
            bookCatalogDataSource = mockk(relaxed = true),
            progressDataSource = mockk(relaxed = true),
            sessionManager = sessionManager,
            tokenRefresher = refresher,
        )
    }

    @Test
    fun export_on401_refreshesAndRetriesOnce() =
        runBlocking {
            var calls = 0
            coEvery { remote.upload(any(), any()) } answers { if (calls++ == 0) throw authError() }
            var refreshes = 0
            val result =
                service {
                    refreshes++
                    Result.success("fresh")
                }.exportColdBackup("u1")
            assertTrue(result.isSuccess)
            assertEquals(1, refreshes)
            coVerify(exactly = 2) { remote.upload(any(), any()) }
        }

    @Test
    fun export_whenRefreshFails_asksToReconnect() =
        runBlocking {
            coEvery { remote.upload(any(), any()) } throws authError()
            val result = service { Result.failure(authError()) }.exportColdBackup("u1")
            val error = result.exceptionOrNull() as AppError
            assertEquals(DriveColdBackupService.DRIVE_RECONNECT_REQUIRED, error.code)
            coVerify(exactly = 1) { remote.upload(any(), any()) }
        }

    @Test
    fun export_whenStill401AfterRefresh_asksToReconnect() =
        runBlocking {
            coEvery { remote.upload(any(), any()) } throws authError()
            val result = service { Result.success("fresh") }.exportColdBackup("u1")
            assertEquals(DriveColdBackupService.DRIVE_RECONNECT_REQUIRED, (result.exceptionOrNull() as AppError).code)
            coVerify(exactly = 2) { remote.upload(any(), any()) }
        }
}
