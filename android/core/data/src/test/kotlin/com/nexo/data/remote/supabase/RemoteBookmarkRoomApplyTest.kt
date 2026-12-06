package com.nexo.data.remote.supabase

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.BookEntity
import com.nexo.data.local.entity.BookmarkEntity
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
 * Runs bookmarks created on another device through a real Room database, so a
 * unique local index would show up as a lost or misapplied row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteBookmarkRoomApplyTest {
    private val userId = "user-1"
    private val bookId = "book-1"
    private val remoteTime = 1_764_000_000_000L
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
    fun catchUp_bookmarkFromAnotherDevice_isStoredUnderItsOwnId() =
        runBlocking {
            db.bookmarkDao().upsert(local(id = "local-bookmark", spot = "pdfpage:1"))

            pull(remote(id = FOREIGN_ID, spot = "pdfpage:4"))

            val rows = db.bookmarkDao().getBookmarksForBook(bookId, userId).associateBy { it.id }
            assertEquals(setOf("local-bookmark", FOREIGN_ID), rows.keys)
            assertEquals("pdfpage:4", rows.getValue(FOREIGN_ID).cfiLocation)
        }

    @Test
    fun catchUp_bookmarkFromAnotherDeviceAtTheSameSpot_doesNotCollideLocally() =
        runBlocking {
            db.bookmarkDao().upsert(local(id = "local-bookmark", spot = "pdfpage:4"))

            pull(remote(id = FOREIGN_ID, spot = "pdfpage:4"))

            val remoteRow = db.bookmarkDao().getBookmarkById(FOREIGN_ID, userId)
            assertEquals("pdfpage:4", remoteRow?.cfiLocation)
            assertEquals(remoteTime, remoteRow?.updatedAtEpochMillis)
        }

    private suspend fun pull(row: BookmarkRow) {
        coEvery { dataSource.fetchChangesSince(any(), any()) } returns
            SupabaseChangesSince(emptyList(), listOf(row), emptyList(), emptyList())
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
        id: String,
        spot: String,
    ) = BookmarkEntity(
        id = id,
        bookId = bookId,
        cfiLocation = spot,
        titleOrSnippet = "Local",
        updatedAtEpochMillis = remoteTime - 60_000L,
        deletedAtEpochMillis = null,
        userId = userId,
    )

    private fun remote(
        id: String,
        spot: String,
    ) = BookmarkRow(
        id = id,
        userId = userId,
        bookId = bookId,
        cfiLocation = spot,
        titleSnippet = "Remote",
        updatedAt = Instant.ofEpochMilli(remoteTime).toString(),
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

    private companion object {
        const val FOREIGN_ID = "0b6f4c2e-7a51-4c1d-9e2a-5d8f3b7c1a90"
    }
}
