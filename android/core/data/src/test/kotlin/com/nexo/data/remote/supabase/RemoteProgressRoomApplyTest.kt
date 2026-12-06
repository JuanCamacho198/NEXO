package com.nexo.data.remote.supabase

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.BookEntity
import com.nexo.data.local.entity.ReadingProgressEntity
import com.nexo.data.session.SessionManager
import com.nexo.domain.model.AuthSession
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * Runs remote progress through a real Room database: reading_progress has a
 * unique (user_id, book_id) index, and the server's row id differs from the
 * phone's `progress-<bookId>`, which a fake DAO cannot reproduce.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteProgressRoomApplyTest {
    private val userId = "user-1"
    private val bookId = "book-1"
    private val localTime = 1_764_000_000_000L
    private val session = AuthSession(userId = userId, email = "test@example.com")
    private val dataSource = mockk<SupabaseProgressDataSource>(relaxed = true)
    private val sessionManager = mockk<SessionManager>(relaxed = true)
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        coEvery { sessionManager.getCurrentSession() } returns Result.success(session)
        coEvery { sessionManager.ensureFreshSession() } returns Result.success(session)
        runBlocking { db.bookDao().upsert(book()) }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun newerRemoteProgressReplacesTheLocalRowForTheSameBook() =
        runBlocking {
            db.readingProgressDao().upsert(local(percentage = 5f, updatedAt = localTime))

            pull(remote(percentage = 7.0, updatedAt = localTime + 60_000L))

            val rows = db.readingProgressDao().getAll(userId)
            assertEquals(1, rows.size)
            assertEquals(7f, rows.single().percentage)
            assertEquals("cfi-7", rows.single().cfiLocation)
        }

    @Test
    fun olderRemoteProgressDoesNotOverwriteTheLocalRow() =
        runBlocking {
            db.readingProgressDao().upsert(local(percentage = 5f, updatedAt = localTime))

            pull(remote(percentage = 7.0, updatedAt = localTime - 60_000L))

            val rows = db.readingProgressDao().getAll(userId)
            assertEquals(1, rows.size)
            assertEquals(5f, rows.single().percentage)
        }

    @Test
    fun readerSaveReplacesProgressFirstPulledUnderTheServerId() =
        runBlocking {
            pull(remote(percentage = 7.0, updatedAt = localTime))

            db.readingProgressDao().upsert(local(percentage = 9f, updatedAt = localTime + 60_000L))

            val rows = db.readingProgressDao().getAll(userId)
            assertEquals(1, rows.size)
            assertEquals(9f, rows.single().percentage)
        }

    private suspend fun pull(row: ReadingProgressRow) {
        coEvery { dataSource.fetchChangesSince(any(), any()) } returns
            SupabaseChangesSince(listOf(row), emptyList(), emptyList(), emptyList())
        val sync =
            SupabaseProgressSync(
                outboxDao = db.syncOutboxDao(),
                bookDao = db.bookDao(),
                readingProgressDao = db.readingProgressDao(),
                bookmarkDao = db.bookmarkDao(),
                highlightDao = db.highlightDao(),
                readingSessionDao = db.readingSessionDao(),
                sessionManager = sessionManager,
                dataSource = dataSource,
                ioDispatcher = Dispatchers.Unconfined,
            )
        assertEquals(true, sync.catchUp())
    }

    private fun local(
        percentage: Float,
        updatedAt: Long,
    ) = ReadingProgressEntity(
        id = "progress-$bookId",
        bookId = bookId,
        cfiLocation = "cfi-${percentage.toInt()}",
        percentage = percentage,
        updatedAtEpochMillis = updatedAt,
        userId = userId,
    )

    private fun remote(
        percentage: Double,
        updatedAt: Long,
    ) = ReadingProgressRow(
        id = "7f1c2b9e-0d4a-4e55-9a51-3c2f7b1d8e60",
        userId = userId,
        bookId = bookId,
        cfiLocation = "cfi-${percentage.toInt()}",
        percentage = percentage,
        updatedAt = Instant.ofEpochMilli(updatedAt).toString(),
    )

    private fun book() =
        BookEntity(
            id = bookId,
            title = "Book",
            author = "Author",
            coverPath = null,
            filePath = "/$bookId.pdf",
            format = "pdf",
            totalPages = 100,
            updatedAtEpochMillis = 1000L,
            deletedAtEpochMillis = null,
            userId = userId,
        )
}
