package com.nexo.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.remote.supabase.collectionBookEntityId
import com.nexo.domain.sync.OutboxDrainScheduler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CollectionRepositoryImplTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: CollectionRepositoryImpl
    private var now = 1_000L
    private var drains = 0
    private var nextId = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo =
            CollectionRepositoryImpl(
                collectionDao = db.collectionDao(),
                outboxDao = db.syncOutboxDao(),
                drainScheduler =
                    object : OutboxDrainScheduler {
                        override suspend fun scheduleDrain() {
                            drains++
                        }
                    },
                clock = { now },
                newId = { "col-${nextId++}" },
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun outbox(
        type: SyncEntityType,
        entityId: String,
    ) = db.syncOutboxDao().getByTypeAndEntityId(type.name, entityId, USER)

    @Test
    fun createEnqueuesOneCollectionRowAndSchedulesDrain() =
        runBlocking {
            val id = repo.create("  Clasicos  ", null, USER)

            assertEquals("col-0", id)
            val payload = JSONObject(outbox(SyncEntityType.COLLECTION, "col-0")!!.payloadJson)
            assertEquals("Clasicos", payload.getString("name"))
            assertTrue(payload.isNull("deletedAt"))
            assertEquals("1970-01-01T00:00:01Z", payload.getString("updatedAt"))
            assertEquals(1, drains)
            assertEquals(listOf("Clasicos"), repo.observeCollections(USER).first().map { it.name })
        }

    @Test
    fun blankNameCreatesNothing() =
        runBlocking {
            assertNull(repo.create("   ", null, USER))
            assertEquals(0, db.syncOutboxDao().getPendingItems(USER).size)
        }

    @Test
    fun nameIsCappedAtEightyCharacters() =
        runBlocking {
            repo.create("x".repeat(120), null, USER)

            assertEquals(
                80,
                repo
                    .observeCollections(USER)
                    .first()
                    .single()
                    .name.length,
            )
        }

    @Test
    fun renameCoalescesIntoTheSamePendingRowWithANewerStamp() =
        runBlocking {
            val id = repo.create("Old", null, USER)!!
            now = 2_000L
            repo.rename(id, "New", USER)

            val pending = db.syncOutboxDao().getPendingItems(USER)
            assertEquals(1, pending.size)
            val payload = JSONObject(pending.single().payloadJson)
            assertEquals("New", payload.getString("name"))
            assertEquals("1970-01-01T00:00:02Z", payload.getString("updatedAt"))
        }

    @Test
    fun deleteIsASoftDeleteQueuedWithDeletedAt() =
        runBlocking {
            val id = repo.create("Gone", null, USER)!!
            now = 3_000L
            repo.delete(id, USER)

            assertTrue(repo.observeCollections(USER).first().isEmpty())
            val row = db.collectionDao().getCollection(id, USER)
            assertNotNull(row)
            assertEquals(3_000L, row!!.deletedAtEpochMillis)
            val payload = JSONObject(outbox(SyncEntityType.COLLECTION, id)!!.payloadJson)
            assertEquals("1970-01-01T00:00:03Z", payload.getString("deletedAt"))
        }

    @Test
    fun addAndRemoveBookQueueMembershipRowsAndAreIdempotent() =
        runBlocking {
            val id = repo.create("A", null, USER)!!
            now = 2_000L
            repo.addBook(id, "book-1", USER)
            repo.addBook(id, "book-1", USER)
            val entityId = collectionBookEntityId(id, "book-1")

            assertEquals(setOf(id), repo.observeCollectionIdsForBook("book-1", USER).first())
            assertTrue(JSONObject(outbox(SyncEntityType.COLLECTION_BOOK, entityId)!!.payloadJson).isNull("deletedAt"))

            now = 4_000L
            repo.removeBook(id, "book-1", USER)

            assertTrue(repo.observeCollectionIdsForBook("book-1", USER).first().isEmpty())
            val payload = JSONObject(outbox(SyncEntityType.COLLECTION_BOOK, entityId)!!.payloadJson)
            assertEquals("1970-01-01T00:00:04Z", payload.getString("deletedAt"))
            assertEquals(2, db.syncOutboxDao().getPendingItems(USER).size)
        }

    @Test
    fun readdingAfterRemovalRevivesTheMembershipWithANewerStamp() =
        runBlocking {
            val id = repo.create("A", null, USER)!!
            repo.addBook(id, "book-1", USER)
            now = 2_000L
            repo.removeBook(id, "book-1", USER)
            now = 3_000L
            repo.addBook(id, "book-1", USER)

            val row = db.collectionDao().getMembership(id, "book-1", USER)!!
            assertNull(row.deletedAtEpochMillis)
            assertEquals(3_000L, row.updatedAtEpochMillis)
        }

    @Test
    fun addToUnknownOrDeletedCollectionIsIgnored() =
        runBlocking {
            repo.addBook("missing", "book-1", USER)
            val id = repo.create("A", null, USER)!!
            repo.delete(id, USER)
            repo.addBook(id, "book-1", USER)

            assertFalse(repo.observeCollectionIdsForBook("book-1", USER).first().contains(id))
            assertNull(outbox(SyncEntityType.COLLECTION_BOOK, collectionBookEntityId(id, "book-1")))
        }

    @Test
    fun everyWriteCountsAsAPendingDataChangeNotADriveUpload() =
        runBlocking {
            val id = repo.create("A", null, USER)!!
            repo.addBook(id, "book-1", USER)

            assertEquals(2, db.syncOutboxDao().observePendingDataChangeCount(USER).first())
            assertEquals(0, db.syncOutboxDao().observePendingBookUploadCount(USER).first())
        }

    private companion object {
        const val USER = "user-a"
    }
}
