package com.nexo.data.remote.supabase

import com.nexo.data.local.entity.BookEntity
import com.nexo.data.local.entity.HighlightEntity
import com.nexo.data.session.SessionManager
import com.nexo.domain.model.AuthSession
import com.nexo.testutil.FakeBookDao
import com.nexo.testutil.FakeBookmarkDao
import com.nexo.testutil.FakeHighlightDao
import com.nexo.testutil.FakeReadingProgressDao
import com.nexo.testutil.FakeReadingSessionDao
import com.nexo.testutil.FakeSyncOutboxDao
import com.nexo.testutil.TEST_USER_ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchUpPullTest {
    private val now = 1_764_000_000_000L
    private val session = AuthSession(userId = TEST_USER_ID, email = "test@example.com")
    private val bookDao = FakeBookDao()
    private val progressDao = FakeReadingProgressDao()
    private val highlightDao = FakeHighlightDao()
    private val sessionDao = FakeReadingSessionDao()
    private val cursor = InMemoryCatchUpCursorStore()
    private val dataSource = mockk<SupabaseProgressDataSource>(relaxed = true)
    private val sessionManager = mockk<SessionManager>(relaxed = true)

    private val noChanges = SupabaseChangesSince(emptyList(), emptyList(), emptyList(), emptyList())

    init {
        coEvery { sessionManager.getCurrentSession() } returns Result.success(session)
        coEvery { sessionManager.ensureFreshSession() } returns Result.success(session)
        coEvery { dataSource.fetchChangesSince(any(), any()) } returns noChanges
    }

    private fun TestScope.newSync(addonSync: AddonSync? = null) =
        SupabaseProgressSync(
            outboxDao = FakeSyncOutboxDao(),
            bookDao = bookDao,
            readingProgressDao = progressDao,
            bookmarkDao = FakeBookmarkDao(),
            highlightDao = highlightDao,
            readingSessionDao = sessionDao,
            sessionManager = sessionManager,
            dataSource = dataSource,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            catchUpCursor = cursor,
            clock = { now },
            addonSync = addonSync,
        )

    @Test
    fun addonsReconcileOnceThenPullWithTheSharedUserStateMarker() =
        runTest {
            val addonSync = mockk<AddonSync>(relaxed = true)
            coEvery { addonSync.reconcileLocal(TEST_USER_ID) } returns 1
            coEvery { addonSync.pull(TEST_USER_ID, any()) } returns null
            cursor.setUserStateMarker(TEST_USER_ID, "2026-12-11T10:00:00.500Z")
            val sync = newSync(addonSync)

            assertTrue(sync.catchUp())
            assertTrue(sync.catchUp())

            coVerify(exactly = 1) { addonSync.reconcileLocal(TEST_USER_ID) }
            coVerify(exactly = 1) { addonSync.pull(TEST_USER_ID, null) }
            coVerify(exactly = 1) { addonSync.pull(TEST_USER_ID, "2026-12-11T09:59:55.500Z") }
            assertTrue(cursor.isAddonReconciled(TEST_USER_ID))
        }

    @Test
    fun asksForRowsTheServerWroteSinceTheMarkerMinusTheFiveSecondOverlap() =
        runTest {
            cursor.setReadingDataMarker(TEST_USER_ID, "2026-12-11T10:00:00.500Z")

            assertTrue(newSync().catchUp())

            coVerify(exactly = 1) { dataSource.fetchChangesSince(TEST_USER_ID, "2026-12-11T09:59:55.500Z") }
        }

    @Test
    fun theDeviceClockLastPullNoLongerDrivesTheReadingDataBound() =
        runTest {
            cursor.set(TEST_USER_ID, now - 60_000L)

            newSync().catchUp()

            coVerify(exactly = 1) { dataSource.fetchChangesSince(TEST_USER_ID, null) }
        }

    @Test
    fun readingDataMarkerIsTheLatestServerSyncedAtNotTheClientUpdatedAt() =
        runTest {
            bookDao.upsert(book("book-1"))
            coEvery { dataSource.fetchChangesSince(any(), any()) } returns
                noChanges.copy(
                    progress =
                        listOf(
                            ReadingProgressRow(
                                id = "p-1",
                                userId = TEST_USER_ID,
                                bookId = "book-1",
                                updatedAt = "2026-12-11T12:00:00Z",
                                syncedAt = "2026-12-11T10:00:00.250Z",
                            ),
                        ),
                    highlights =
                        listOf(
                            HighlightRow(
                                id = "hl-9",
                                userId = TEST_USER_ID,
                                bookId = "book-1",
                                updatedAt = "2020-01-01T00:00:00Z",
                                syncedAt = "2026-12-11T10:05:00.500Z",
                            ),
                        ),
                )

            newSync().catchUp()

            assertEquals("2026-12-11T10:05:00.500Z", cursor.getReadingDataMarker(TEST_USER_ID))
        }

    @Test
    fun aRowWithAnOldUpdatedAtButNewSyncedAtIsStillApplied() =
        runTest {
            bookDao.upsert(book("book-1"))
            coEvery { dataSource.fetchChangesSince(any(), any()) } returns
                noChanges.copy(
                    highlights =
                        listOf(
                            HighlightRow(
                                id = "hl-slow",
                                userId = TEST_USER_ID,
                                bookId = "book-1",
                                updatedAt = "2020-01-01T00:00:00.000Z",
                                syncedAt = "2026-12-11T10:00:00.000Z",
                            ),
                        ),
                )
            cursor.setReadingDataMarker(TEST_USER_ID, "2026-12-11T09:00:00Z")

            assertTrue(newSync().catchUp())

            assertNotNull(highlightDao.getHighlightById("hl-slow", TEST_USER_ID))
            assertEquals("2026-12-11T10:00:00.000Z", cursor.getReadingDataMarker(TEST_USER_ID))
        }

    @Test
    fun readingDataMarkerStaysPutWhenNothingChangedAndWhenThePullFails() =
        runTest {
            cursor.setReadingDataMarker(TEST_USER_ID, "2026-12-11T10:00:00Z")
            newSync().catchUp()
            assertEquals("2026-12-11T10:00:00Z", cursor.getReadingDataMarker(TEST_USER_ID))

            coEvery { dataSource.fetchChangesSince(any(), any()) } throws IllegalStateException("boom")
            assertFalse(newSync().catchUp())
            assertEquals("2026-12-11T10:00:00Z", cursor.getReadingDataMarker(TEST_USER_ID))
        }

    @Test
    fun pullsEverythingWhenNoLastPullIsStored() =
        runTest {
            newSync().catchUp()

            coVerify(exactly = 1) { dataSource.fetchChangesSince(TEST_USER_ID, null) }
        }

    @Test
    fun appliesPulledRowsThroughTheRealtimeApplyPath_softDeletesIncluded() =
        runTest {
            bookDao.upsert(book("book-1"))
            highlightDao.upsert(localHighlight("hl-1", updatedAt = 1_000L))
            coEvery { dataSource.fetchChangesSince(any(), any()) } returns
                SupabaseChangesSince(
                    progress =
                        listOf(
                            ReadingProgressRow(
                                id = "p-1",
                                userId = TEST_USER_ID,
                                bookId = "book-1",
                                percentage = 0.42,
                                updatedAt = "2026-12-04T10:00:00.000Z",
                            ),
                        ),
                    bookmarks = emptyList(),
                    highlights =
                        listOf(
                            HighlightRow(
                                id = "hl-1",
                                userId = TEST_USER_ID,
                                bookId = "book-1",
                                deletedAt = "2026-12-04T10:00:00.000Z",
                                updatedAt = "2026-12-04T10:00:00.000Z",
                            ),
                        ),
                    sessions =
                        listOf(
                            ReadingSessionRow(
                                id = "sess-1",
                                userId = TEST_USER_ID,
                                bookId = "book-1",
                                startedAt = "2026-12-04T09:00:00.000Z",
                                durationMinutes = 7,
                                date = "2026-12-04T00:00:00.000Z",
                                updatedAt = "2026-12-04T10:00:00.000Z",
                            ),
                        ),
                )

            assertTrue(newSync().catchUp())

            assertEquals(0.42f, progressDao.getProgressForBook("book-1", TEST_USER_ID)?.percentage)
            assertNotNull(highlightDao.getHighlightById("hl-1", TEST_USER_ID)?.deletedAtEpochMillis)
            assertEquals(7, sessionDao.getById("sess-1", TEST_USER_ID)?.durationMinutes)
        }

    @Test
    fun advancesLastPullToThePullStartWhenEveryTableSucceeded() =
        runTest {
            newSync().catchUp()

            assertEquals(now, cursor.get(TEST_USER_ID))
        }

    @Test
    fun keepsLastPullWhenTheFetchFails() =
        runTest {
            cursor.set(TEST_USER_ID, 5L)
            coEvery { dataSource.fetchChangesSince(any(), any()) } throws IllegalStateException("boom")

            assertFalse(newSync().catchUp())

            assertEquals(5L, cursor.get(TEST_USER_ID))
        }

    @Test
    fun rowsForBooksNotOnThisDeviceAreSkippedWithoutBlockingTheAdvance() =
        runTest {
            coEvery { dataSource.fetchChangesSince(any(), any()) } returns
                noChanges.copy(
                    highlights =
                        listOf(
                            HighlightRow(
                                id = "hl-x",
                                userId = TEST_USER_ID,
                                bookId = "missing-book",
                                updatedAt = "2026-12-04T10:00:00.000Z",
                            ),
                        ),
                )

            assertTrue(newSync().catchUp())

            assertNull(highlightDao.getHighlightById("hl-x", TEST_USER_ID))
            assertEquals(now, cursor.get(TEST_USER_ID))
        }

    @Test
    fun doesNotPullWithoutALiveSession() =
        runTest {
            coEvery { sessionManager.getCurrentSession() } returns Result.failure(IllegalStateException("signed out"))

            assertFalse(newSync().catchUp())

            coVerify(exactly = 0) { dataSource.fetchChangesSince(any(), any()) }
            assertNull(cursor.get(TEST_USER_ID))
        }

    @Test
    fun concurrentTriggersRunOnePull() =
        runTest {
            val release = CompletableDeferred<SupabaseChangesSince>()
            coEvery { dataSource.fetchChangesSince(any(), any()) } coAnswers { release.await() }
            val sync = newSync()

            val first = async { sync.catchUp() }
            val second = async { sync.catchUp() }
            sync.requestCatchUp()
            runCurrent()
            release.complete(noChanges)

            assertTrue(first.await())
            assertTrue(second.await())
            coVerify(exactly = 1) { dataSource.fetchChangesSince(any(), any()) }
        }

    private fun userBook(
        syncedAt: String,
        updatedAt: String = "2026-12-01T00:00:00Z",
    ) = UserBookStateRow(id = "book-1", updatedAt = updatedAt, syncedAt = syncedAt)

    @Test
    fun userStateFirstRunPullsEverythingByServerTime() =
        runTest {
            bookDao.upsert(book("book-1"))

            newSync().catchUp()

            coVerify(exactly = 1) { dataSource.fetchUserBookChanges(TEST_USER_ID, null) }
        }

    @Test
    fun userStateMarkerIsTheServerSyncedAtNotTheDeviceClockNorTheClientUpdatedAt() =
        runTest {
            bookDao.upsert(book("book-1"))
            coEvery { dataSource.fetchUserBookChanges(any(), any()) } returns
                listOf(
                    userBook(syncedAt = "2026-12-10T22:00:00.250Z", updatedAt = "2026-12-10T21:50:00Z"),
                    userBook(syncedAt = "2026-12-10T22:05:00.500Z", updatedAt = "2026-12-10T21:40:00Z"),
                )

            newSync().catchUp()

            assertEquals("2026-12-10T22:05:00.500Z", cursor.getUserStateMarker(TEST_USER_ID))
        }

    @Test
    fun userStateNextPullReReadsFiveSecondsBeforeTheMarker() =
        runTest {
            cursor.setUserStateMarker(TEST_USER_ID, "2026-12-10T22:05:00.500Z")

            newSync().catchUp()

            coVerify(exactly = 1) { dataSource.fetchUserBookChanges(TEST_USER_ID, "2026-12-10T22:04:55.500Z") }
        }

    @Test
    fun userStateMarkerStaysPutWhenNothingChangedAndWhenThePullFails() =
        runTest {
            cursor.setUserStateMarker(TEST_USER_ID, "2026-12-10T22:05:00Z")
            newSync().catchUp()
            assertEquals("2026-12-10T22:05:00Z", cursor.getUserStateMarker(TEST_USER_ID))

            coEvery { dataSource.fetchUserBookChanges(any(), any()) } throws IllegalStateException("boom")
            assertFalse(newSync().catchUp())
            assertEquals("2026-12-10T22:05:00Z", cursor.getUserStateMarker(TEST_USER_ID))
        }

    private fun book(id: String) =
        BookEntity(
            id = id,
            title = "Book $id",
            author = "Author $id",
            coverPath = null,
            filePath = "/$id.epub",
            format = "epub",
            totalPages = 100,
            updatedAtEpochMillis = 1000L,
            deletedAtEpochMillis = null,
            userId = TEST_USER_ID,
        )

    private fun localHighlight(
        id: String,
        updatedAt: Long,
    ) = HighlightEntity(
        id = id,
        bookId = "book-1",
        cfiRange = "",
        textContent = "",
        note = null,
        color = "yellow",
        updatedAtEpochMillis = updatedAt,
        deletedAtEpochMillis = null,
        userId = TEST_USER_ID,
    )
}
