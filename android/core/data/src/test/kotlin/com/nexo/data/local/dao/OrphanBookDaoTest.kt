package com.nexo.data.local.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.OrphanBookAdoption
import com.nexo.data.local.entity.BookEntity
import com.nexo.data.local.entity.HighlightEntity
import com.nexo.data.local.entity.ReadingProgressEntity
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.testutil.OTHER_USER_ID
import com.nexo.testutil.TEST_USER_ID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
class OrphanBookDaoTest {
    private lateinit var db: AppDatabase
    private lateinit var dao: OrphanBookDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        dao = db.orphanBookDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun adoptOrphans_makesOwnerlessBooksVisibleToTheActiveUser() =
        runBlocking {
            db.bookDao().upsert(book("orphan", owner = ""))
            db.readingProgressDao().upsert(progress("p-orphan", "orphan", owner = ""))
            db.highlightDao().upsert(highlight("h-orphan", "orphan", owner = ""))

            assertEquals(1, dao.adoptOrphans(TEST_USER_ID))

            assertEquals(
                listOf("orphan"),
                db
                    .bookDao()
                    .observeAllBooks(TEST_USER_ID)
                    .first()
                    .map { it.id },
            )
            assertEquals("p-orphan", db.readingProgressDao().getProgressForBook("orphan", TEST_USER_ID)?.id)
            assertEquals(
                listOf("h-orphan"),
                db
                    .highlightDao()
                    .observeAllHighlights(TEST_USER_ID)
                    .first()
                    .map { it.id },
            )
        }

    @Test
    fun adoptOrphans_leavesAnotherUsersRowsUntouched() =
        runBlocking {
            db.bookDao().upsert(book("orphan", owner = ""))
            db.bookDao().upsert(book("theirs", owner = OTHER_USER_ID))
            db.highlightDao().upsert(highlight("h-theirs", "theirs", owner = OTHER_USER_ID))

            dao.adoptOrphans(TEST_USER_ID)

            assertEquals(
                listOf("theirs"),
                db
                    .bookDao()
                    .observeAllBooks(OTHER_USER_ID)
                    .first()
                    .map { it.id },
            )
            assertEquals(
                listOf("orphan"),
                db
                    .bookDao()
                    .observeAllBooks(TEST_USER_ID)
                    .first()
                    .map { it.id },
            )
            assertEquals(
                listOf("h-theirs"),
                db
                    .highlightDao()
                    .observeAllHighlights(OTHER_USER_ID)
                    .first()
                    .map { it.id },
            )
        }

    @Test
    fun adoptOrphans_isIdempotentAndKeepsTheFirstAdopter() =
        runBlocking {
            db.bookDao().upsert(book("orphan", owner = ""))

            assertEquals(1, dao.adoptOrphans(TEST_USER_ID))
            assertEquals(0, dao.adoptOrphans(TEST_USER_ID))
            assertEquals(0, dao.adoptOrphans(OTHER_USER_ID))

            assertEquals(
                listOf("orphan"),
                db
                    .bookDao()
                    .observeAllBooks(TEST_USER_ID)
                    .first()
                    .map { it.id },
            )
            assertTrue(
                db
                    .bookDao()
                    .observeAllBooks(OTHER_USER_ID)
                    .first()
                    .isEmpty(),
            )
        }

    @Test
    fun adoptOrphans_withBlankUser_adoptsNothing() =
        runBlocking {
            db.bookDao().upsert(book("orphan", owner = ""))

            assertEquals(0, dao.adoptOrphans(""))
        }

    @Test
    fun adoption_runsWhenAnAccountBecomesActive() =
        runBlocking {
            db.bookDao().upsert(book("orphan", owner = ""))
            val activeUser = ActiveUserProvider()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                OrphanBookAdoption(dao, activeUser).install(scope)
                activeUser.set(TEST_USER_ID)

                val visible =
                    withTimeout(5_000) {
                        db.bookDao().observeAllBooks(TEST_USER_ID).first { it.isNotEmpty() }
                    }
                assertEquals(listOf("orphan"), visible.map { it.id })
            } finally {
                scope.cancel()
            }
        }

    private fun book(
        id: String,
        owner: String,
    ) = BookEntity(
        id = id,
        title = "Title $id",
        author = null,
        coverPath = null,
        filePath = "/books/$id.epub",
        format = "epub",
        updatedAtEpochMillis = 1L,
        userId = owner,
    )

    private fun progress(
        id: String,
        bookId: String,
        owner: String,
    ) = ReadingProgressEntity(
        id = id,
        bookId = bookId,
        cfiLocation = "",
        percentage = 0.5f,
        updatedAtEpochMillis = 1L,
        userId = owner,
    )

    private fun highlight(
        id: String,
        bookId: String,
        owner: String,
    ) = HighlightEntity(
        id = id,
        bookId = bookId,
        cfiRange = "",
        textContent = "text",
        note = null,
        color = "#FFFF00",
        updatedAtEpochMillis = 1L,
        deletedAtEpochMillis = null,
        userId = owner,
    )
}
