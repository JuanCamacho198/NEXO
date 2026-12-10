package com.nexo.data.local.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.BookEntity
import com.nexo.data.local.entity.CollectionBookEntity
import com.nexo.data.local.entity.CollectionEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CollectionDaoTest {
    private lateinit var db: AppDatabase
    private lateinit var dao: CollectionDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        dao = db.collectionDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun book(
        id: String,
        owner: String = USER,
        deletedAt: Long? = null,
    ) = BookEntity(
        id = id,
        title = id,
        author = null,
        coverPath = null,
        filePath = "/$id.epub",
        format = "epub",
        updatedAtEpochMillis = 1L,
        deletedAtEpochMillis = deletedAt,
        userId = owner,
    )

    private fun collection(
        id: String,
        name: String,
        owner: String = USER,
        deletedAt: Long? = null,
    ) = CollectionEntity(id, owner, name, null, 1L, 1L, deletedAt)

    private fun member(
        collectionId: String,
        bookId: String,
        addedAt: Long = 1L,
        deletedAt: Long? = null,
    ) = CollectionBookEntity(collectionId, bookId, USER, addedAt, addedAt, deletedAt)

    @Test
    fun countsOnlyLiveMembersOfLiveBooks() =
        runBlocking {
            db.bookDao().upsertAll(listOf(book("b1"), book("b2"), book("b3", deletedAt = 5L), book("b4")))
            dao.upsertCollection(collection("c1", "Clasicos"))
            dao.upsertMembership(member("c1", "b1"))
            dao.upsertMembership(member("c1", "b2"))
            dao.upsertMembership(member("c1", "b3"))
            dao.upsertMembership(member("c1", "b4", deletedAt = 9L))

            val rows = dao.observeWithCounts(USER).first()

            assertEquals(listOf("Clasicos" to 2), rows.map { it.name to it.bookCount })
        }

    @Test
    fun emptyCollectionIsListedWithZeroAndOrderedByNameIgnoringCase() =
        runBlocking {
            dao.upsertCollection(collection("c1", "verano"))
            dao.upsertCollection(collection("c2", "Clasicos"))

            val rows = dao.observeWithCounts(USER).first()

            assertEquals(listOf("Clasicos" to 0, "verano" to 0), rows.map { it.name to it.bookCount })
        }

    @Test
    fun deletedCollectionAndOtherUsersAreHidden() =
        runBlocking {
            dao.upsertCollection(collection("c1", "Gone", deletedAt = 3L))
            dao.upsertCollection(collection("c2", "Other", owner = "someone-else"))
            dao.upsertCollection(collection("c3", "Mine"))
            dao.upsertMembership(member("c1", "b1"))

            assertEquals(listOf("Mine"), dao.observeWithCounts(USER).first().map { it.name })
            assertEquals(emptyList<String>(), dao.observeCollectionIdsForBook("b1", USER).first())
            assertEquals(emptyList<String>(), dao.observeBookIds("c1", USER).first())
        }

    @Test
    fun bookCollectionsAndCollectionBooksFollowMembership() =
        runBlocking {
            dao.upsertCollection(collection("c1", "A"))
            dao.upsertCollection(collection("c2", "B"))
            dao.upsertMembership(member("c1", "b1", addedAt = 1L))
            dao.upsertMembership(member("c1", "b2", addedAt = 2L))
            dao.upsertMembership(member("c2", "b1", addedAt = 3L))
            dao.upsertMembership(member("c2", "b2", deletedAt = 4L))

            assertEquals(setOf("c1", "c2"), dao.observeCollectionIdsForBook("b1", USER).first().toSet())
            assertEquals(listOf("c1"), dao.observeCollectionIdsForBook("b2", USER).first())
            assertEquals(listOf("b2", "b1"), dao.observeBookIds("c1", USER).first())
        }

    private companion object {
        const val USER = "user-a"
    }
}
