package com.nexo.data.repository

import com.nexo.data.local.entity.BookEntity
import com.nexo.data.remote.supabase.ClockOffsetTracker
import com.nexo.data.remote.supabase.UserBookStateRow
import com.nexo.data.remote.supabase.mergeRemoteUserState
import com.nexo.testutil.FakeBookDao
import com.nexo.testutil.FakeBookmarkDao
import com.nexo.testutil.FakeHighlightDao
import com.nexo.testutil.FakeReadingProgressDao
import com.nexo.testutil.FakeSyncOutboxDao
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.time.Instant

class ClockSkewMergeTest {
    private val serverNow = 1_800_000_000_000L
    private val behind = 5 * 60_000L

    @Test
    fun `edit from a device 5 minutes behind still beats the other devices earlier edit`() =
        runBlocking {
            val header = "Fri, 15 Jan 2027 08:00:00 GMT"
            val serverAtSample = ClockOffsetTracker.parseHttpDate(header)!!
            var deviceClock = serverAtSample - behind
            val tracker = ClockOffsetTracker(deviceClock = { deviceClock })
            tracker.recordServerDate(header)
            deviceClock = serverAtSample - behind + 120_000L

            val bookDao = FakeBookDao()
            bookDao.books["b1"] = book()
            BookUserStateWriter(bookDao, FakeSyncOutboxDao(), null, tracker::serverNowMillis).setRating("b1", "u", 10)
            val local = bookDao.books.getValue("b1")
            assertEquals(serverAtSample + 120_000L, local.ratingUpdatedAtEpochMillis)

            val otherDeviceEditedEarlier = Instant.ofEpochMilli(serverAtSample + 60_000L).toString()
            val remote = UserBookStateRow("b1", otherDeviceEditedEarlier, 2.0, otherDeviceEditedEarlier, null, null, null, null)

            assertSame(local, local.mergeRemoteUserState(remote))
        }

    @Test
    fun `without the correction the same edit would lose`() {
        val staleLocalStamp = serverNow + 120_000L - behind
        val local = book().copy(userRating = 10, ratingUpdatedAtEpochMillis = staleLocalStamp)
        val remoteAt = Instant.ofEpochMilli(serverNow + 60_000L).toString()

        val merged = local.mergeRemoteUserState(UserBookStateRow("b1", remoteAt, 2.0, remoteAt, null, null, null, null))

        assertEquals(4, merged.userRating)
    }

    private fun book() =
        BookEntity(
            id = "b1",
            title = "T",
            author = null,
            coverPath = null,
            filePath = "/b.epub",
            format = "epub",
            updatedAtEpochMillis = 1L,
            userId = "u",
        )

    @Test
    fun `reader repository stamps edits with the server timeline when the device is behind`() {
        val header = "Fri, 15 Jan 2027 08:00:00 GMT"
        val serverAtSample = ClockOffsetTracker.parseHttpDate(header)!!
        var deviceClock = serverAtSample - behind
        val tracker = ClockOffsetTracker(deviceClock = { deviceClock })
        tracker.recordServerDate(header)
        deviceClock = serverAtSample - behind + 90_000L
        val repository =
            ReaderRepositoryImpl(
                readingProgressDao = FakeReadingProgressDao(),
                highlightDao = FakeHighlightDao(),
                bookmarkDao = FakeBookmarkDao(),
                bookDao = FakeBookDao(),
                stampClock = tracker::serverNowMillis,
            )

        assertEquals(serverAtSample + 90_000L, repository.stampNowMillis())
    }
}
