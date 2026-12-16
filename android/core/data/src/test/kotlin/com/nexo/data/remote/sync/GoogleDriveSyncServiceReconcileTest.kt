package com.nexo.data.remote.sync

import com.nexo.data.local.dao.BookDao
import com.nexo.data.local.dao.BookmarkDao
import com.nexo.data.local.dao.HighlightDao
import com.nexo.data.local.dao.SyncFileMappingDao
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.BookEntity
import com.nexo.data.session.SessionManager
import com.nexo.data.sync.DriveReconciler
import com.nexo.domain.model.AuthSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * The pull runs the FR-07 name reconciler once per account, on the listing it
 * already fetched, and a reconciler problem never costs the user their pull.
 */
class GoogleDriveSyncServiceReconcileTest {
    private lateinit var bookDao: BookDao
    private lateinit var mappingDao: SyncFileMappingDao
    private lateinit var sessionManager: SessionManager
    private lateinit var remote: StorageSyncRemoteDataSource
    private lateinit var localDir: File
    private val session = AuthSession(userId = "u1", email = "a@e.x")
    private val listed = listOf("books/u1/gutendex-2701.epub", "books/u1/other.pdf")
    private val book =
        BookEntity(
            id = "gutendex:2701",
            title = "Moby Dick",
            author = null,
            coverPath = null,
            filePath = "/books/u1/gutendex2701.epub",
            format = "epub",
            updatedAtEpochMillis = 1,
            deletedAtEpochMillis = null,
        )

    private data class Call(
        val prefix: String,
        val books: List<DriveReconciler.BookRef>,
        val remotePaths: List<String>,
    )

    private val calls = mutableListOf<Call>()
    private var failWith: Throwable? = null

    private val reconciler: suspend (String, List<DriveReconciler.BookRef>, List<String>) -> DriveReconciler.Outcome =
        { prefix, books, remotePaths ->
            calls += Call(prefix, books, remotePaths)
            failWith?.let { throw it }
            DriveReconciler.Outcome(actions = emptyList(), copied = emptyList(), failed = emptyList())
        }

    @Before fun setUp() {
        bookDao = mockk(relaxed = true)
        mappingDao = mockk(relaxed = true)
        sessionManager = mockk(relaxed = true)
        remote = mockk(relaxed = true)
        localDir = createTempDir()
        coEvery { sessionManager.ensureFreshSession() } returns Result.success(session)
        coEvery { mappingDao.getByDriveFileId(any()) } returns null
        coEvery { bookDao.getBookById(any(), any()) } returns null
        every { bookDao.observeAllBooks("u1") } returns flowOf(listOf(book))
        coEvery { remote.list(any()) } returns listed
    }

    @After fun tearDown() {
        localDir.deleteRecursively()
        unmockkAll()
    }

    private fun service(driveConnected: Boolean = true) =
        GoogleDriveSyncService(
            outboxDao = mockk<SyncOutboxDao>(relaxed = true),
            bookDao = bookDao,
            mappingDao = mappingDao,
            highlightDao = mockk<HighlightDao>(relaxed = true),
            bookmarkDao = mockk<BookmarkDao>(relaxed = true),
            sessionManager = sessionManager,
            remoteDataSource = remote,
            localBooksDir = localDir,
            isEnabled = { driveConnected },
            tokenRefresher = {
                if (driveConnected) Result.success("token") else Result.failure(IllegalStateException("no grant"))
            },
            reconcileDriveNames = reconciler,
        )

    @Test fun pull_reconcilesOnce_withTheFilesItAlreadyListed() =
        runBlocking {
            assertTrue(service().schedulePull().isSuccess)

            assertEquals(
                listOf(Call("books/u1/", listOf(DriveReconciler.BookRef("gutendex:2701", "epub")), listed)),
                calls,
            )
            coVerify(exactly = 1) { remote.list(any()) }
        }

    @Test fun secondPull_inTheSameSession_doesNotReconcileAgain() =
        runBlocking {
            val sync = service()

            assertTrue(sync.schedulePull().isSuccess)
            assertTrue(sync.schedulePull().isSuccess)

            assertEquals(1, calls.size)
        }

    @Test fun reconcilerError_doesNotFailThePull() =
        runBlocking {
            failWith = IllegalStateException("boom")
            val sync = service()

            assertTrue(sync.schedulePull().isSuccess)
            assertTrue(sync.schedulePull().isSuccess)

            assertEquals("a rejected run is not retried in the same session", 1, calls.size)
        }

    @Test fun offlineReconcile_doesNotFailThePull_andIsRetriedOnTheNextPull() =
        runBlocking {
            failWith = IOException("offline")
            val sync = service()

            assertTrue(sync.schedulePull().isSuccess)
            failWith = null
            assertTrue(sync.schedulePull().isSuccess)
            assertTrue(sync.schedulePull().isSuccess)

            assertEquals(2, calls.size)
        }

    @Test fun driveDisconnected_neverReconciles() =
        runBlocking {
            assertTrue(service(driveConnected = false).schedulePull().isFailure)

            assertTrue(calls.isEmpty())
        }
}
