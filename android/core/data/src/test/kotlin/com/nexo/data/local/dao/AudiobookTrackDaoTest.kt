package com.nexo.data.local.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.AudiobookTrackEntity
import com.nexo.data.local.entity.BookEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudiobookTrackDaoTest {
    private lateinit var db: AppDatabase
    private lateinit var dao: AudiobookTrackDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        dao = db.audiobookTrackDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun book(id: String) =
        BookEntity(
            id = id,
            title = id,
            author = null,
            coverPath = null,
            filePath = "/$id.m4b",
            format = "audiobook",
            updatedAtEpochMillis = 1L,
            userId = USER,
        )

    private fun track(
        id: String,
        bookId: String,
        index: Int,
        title: String = "Track $index",
    ) = AudiobookTrackEntity(
        id = id,
        bookId = bookId,
        trackIndex = index,
        title = title,
        localPath = null,
        remoteUrl = "https://example.test/$id.mp3",
        durationMs = 1000L * (index + 1),
        byteSize = 2000L * (index + 1),
    )

    @Test
    fun `getTracksForBook returns tracks ordered by track index`() =
        runBlocking {
            db.bookDao().upsert(book("b1"))
            dao.replaceTracksForBook(
                "b1",
                listOf(track("t2", "b1", 2), track("t0", "b1", 0), track("t1", "b1", 1)),
            )

            val ordered = dao.getTracksForBook("b1")

            assertEquals(listOf(0, 1, 2), ordered.map { it.trackIndex })
            assertEquals(listOf("t0", "t1", "t2"), ordered.map { it.id })
            assertEquals(ordered, dao.observeTracksForBook("b1").first())
        }

    @Test
    fun `replaceTracksForBook replaces the previous track list`() =
        runBlocking {
            db.bookDao().upsert(book("b1"))
            dao.replaceTracksForBook("b1", listOf(track("old-0", "b1", 0), track("old-1", "b1", 1)))

            dao.replaceTracksForBook("b1", listOf(track("new-0", "b1", 0, "New"), track("new-3", "b1", 3)))

            val rows = dao.getTracksForBook("b1")
            assertEquals(listOf("new-0", "new-3"), rows.map { it.id })
            assertEquals(listOf(0, 3), rows.map { it.trackIndex })
            assertEquals("New", rows.first().title)
        }

    @Test
    fun `deleteTracksForBook clears only that book`() =
        runBlocking {
            db.bookDao().upsertAll(listOf(book("b1"), book("b2")))
            dao.replaceTracksForBook("b1", listOf(track("t0", "b1", 0)))
            dao.replaceTracksForBook("b2", listOf(track("t1", "b2", 0)))

            dao.deleteTracksForBook("b1")

            assertTrue(dao.getTracksForBook("b1").isEmpty())
            assertEquals(listOf("t1"), dao.getTracksForBook("b2").map { it.id })
        }

    @Test
    fun `deleting a book cascades to its audiobook tracks`() =
        runBlocking {
            db.bookDao().upsertAll(listOf(book("b1"), book("b2")))
            dao.replaceTracksForBook("b1", listOf(track("t0", "b1", 0), track("t1", "b1", 1)))
            dao.replaceTracksForBook("b2", listOf(track("t2", "b2", 0)))

            db.bookDao().deleteById("b1", USER)

            assertTrue(dao.getTracksForBook("b1").isEmpty())
            assertEquals(listOf("t2"), dao.getTracksForBook("b2").map { it.id })
        }

    private companion object {
        const val USER = "user-a"
    }
}
