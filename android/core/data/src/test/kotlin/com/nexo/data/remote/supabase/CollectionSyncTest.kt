package com.nexo.data.remote.supabase

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.CollectionBookEntity
import com.nexo.data.local.entity.CollectionEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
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
class CollectionSyncTest {
    private lateinit var db: AppDatabase
    private lateinit var sync: CollectionSync

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        sync = CollectionSync(db.collectionDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun remoteCollection(
        id: String = "c1",
        name: String = "Remote",
        updatedAt: String,
        deletedAt: String? = null,
    ) = RemoteCollectionRow(id = id, name = name, updatedAt = updatedAt, deletedAt = deletedAt)

    private fun remoteMember(
        updatedAt: String,
        deletedAt: String? = null,
    ) = RemoteCollectionBookRow("c1", "b1", updatedAt, deletedAt)

    private suspend fun seedLocal(updatedAt: Long = 2_000L) {
        db.collectionDao().upsertCollection(CollectionEntity("c1", USER, "Local", null, 1_000L, updatedAt))
    }

    @Test
    fun skipRuleSkipsWhenServerRowIsEqualOrNewer() {
        val pushed = "2026-12-10T10:00:00.000Z"
        assertTrue(shouldSkipCollectionPush(remoteStampMillis("2026-12-10T10:00:00.000+00:00"), pushed))
        assertTrue(shouldSkipCollectionPush(remoteStampMillis("2026-12-10T10:00:01+00:00"), pushed))
        assertFalse(shouldSkipCollectionPush(remoteStampMillis("2026-12-10T09:59:59+00:00"), pushed))
        assertFalse(shouldSkipCollectionPush(null, pushed))
    }

    @Test
    fun payloadsRoundTripAndBadPayloadsParseToNull() {
        val push = CollectionPush("c1", "Name", "#fff", "2026-12-10T10:00:00Z", "2026-12-10T11:00:00Z", null)
        assertEquals(push, parseCollectionPush(push.toPayload()))
        val member = CollectionBookPush("c1", "b1", "2026-12-10T11:00:00Z", "2026-12-10T11:00:00Z")
        assertEquals(member, parseCollectionBookPush(member.toPayload()))
        assertNull(parseCollectionPush("{}"))
    }

    @Test
    fun wireRowCarriesOwnerAndExplicitNulls() {
        val row = CollectionPush("c1", "N", null, "2026-12-10T10:00:00Z", "2026-12-10T10:00:00Z", null).toRow("u1")
        assertEquals("u1", row.getValue("user_id").toString().trim('"'))
        assertEquals("null", row.getValue("deleted_at").toString())
        assertEquals("null", row.getValue("color").toString())
        val member = CollectionBookPush("c1", "b1", "2026-12-10T10:00:00Z", null).toRow("u1")
        assertEquals("b1", member.getValue("user_book_id").toString().trim('"'))
    }

    @Test
    fun compositeCursorSplitsOnTheFirstSeparator() {
        assertEquals("c1" to "b|1", splitCompositeCursorId(compositeCursorId("c1", "b|1")))
    }

    @Test
    fun newerRemoteCollectionOverwritesLocalAndOlderIsIgnored() =
        runBlocking {
            seedLocal(updatedAt = 2_000L)

            sync.apply(USER, CollectionChanges(listOf(remoteCollection(name = "Older", updatedAt = "1970-01-01T00:00:01Z")), emptyList()))
            assertEquals("Local", db.collectionDao().getCollection("c1", USER)!!.name)

            sync.apply(USER, CollectionChanges(listOf(remoteCollection(name = "Newer", updatedAt = "1970-01-01T00:00:05Z")), emptyList()))
            assertEquals("Newer", db.collectionDao().getCollection("c1", USER)!!.name)
        }

    @Test
    fun unknownRemoteCollectionIsCreatedLocally() =
        runBlocking {
            sync.apply(USER, CollectionChanges(listOf(remoteCollection(updatedAt = "1970-01-01T00:00:05Z")), emptyList()))

            assertEquals("Remote", db.collectionDao().getCollection("c1", USER)!!.name)
        }

    @Test
    fun remoteSoftDeleteRemovesCollectionAndItsMembershipsLocally() =
        runBlocking {
            seedLocal()
            db.collectionDao().upsertMembership(CollectionBookEntity("c1", "b1", USER, 1L, 1L))

            sync.apply(
                USER,
                CollectionChanges(listOf(remoteCollection(updatedAt = "1970-01-01T00:00:09Z", deletedAt = "1970-01-01T00:00:09Z")), emptyList()),
            )

            assertNull(db.collectionDao().getCollection("c1", USER))
            assertNull(db.collectionDao().getMembership("c1", "b1", USER))
        }

    @Test
    fun remoteMembershipIsAddedThenRemovedLocally() =
        runBlocking {
            seedLocal()

            sync.apply(USER, CollectionChanges(emptyList(), listOf(remoteMember("1970-01-01T00:00:03Z"))))
            assertNotNull(db.collectionDao().getMembership("c1", "b1", USER))

            sync.apply(
                USER,
                CollectionChanges(emptyList(), listOf(remoteMember("1970-01-01T00:00:08Z", deletedAt = "1970-01-01T00:00:08Z"))),
            )
            assertNull(db.collectionDao().getMembership("c1", "b1", USER))
        }

    @Test
    fun staleRemoteRemovalDoesNotUndoANewerLocalAdd() =
        runBlocking {
            seedLocal()
            db.collectionDao().upsertMembership(CollectionBookEntity("c1", "b1", USER, 9_000L, 9_000L))

            sync.apply(
                USER,
                CollectionChanges(emptyList(), listOf(remoteMember("1970-01-01T00:00:03Z", deletedAt = "1970-01-01T00:00:03Z"))),
            )

            assertNotNull(db.collectionDao().getMembership("c1", "b1", USER))
        }

    @Test
    fun membershipOfUnknownCollectionIsIgnored() =
        runBlocking {
            sync.apply(USER, CollectionChanges(emptyList(), listOf(remoteMember("1970-01-01T00:00:03Z"))))

            assertNull(db.collectionDao().getMembership("c1", "b1", USER))
        }

    @Test
    fun pullReturnsTheLatestServerSyncedAtAndReReadingTheSameRowsIsIdempotent() =
        runBlocking {
            val dataSource = mockk<SupabaseCollectionDataSource>()
            val changes =
                CollectionChanges(
                    listOf(remoteCollection(updatedAt = "1970-01-01T00:00:05Z").copy(syncedAt = "2026-12-10T22:00:00.100Z")),
                    listOf(remoteMember("1970-01-01T00:00:03Z").copy(syncedAt = "2026-12-10T22:00:00.900Z")),
                )
            coEvery { dataSource.fetchChangesSince(USER, any()) } returns changes
            val pulling = CollectionSync(db.collectionDao(), dataSource)

            assertEquals("2026-12-10T22:00:00.900Z", pulling.pull(USER, null))
            val first = db.collectionDao().getMembership("c1", "b1", USER)
            assertEquals("2026-12-10T22:00:00.900Z", pulling.pull(USER, "2026-12-10T21:59:55.900Z"))

            assertEquals(first, db.collectionDao().getMembership("c1", "b1", USER))
            assertEquals("Remote", db.collectionDao().getCollection("c1", USER)!!.name)
            coVerify { dataSource.fetchChangesSince(USER, "2026-12-10T21:59:55.900Z") }
        }

    private companion object {
        const val USER = "user-a"
    }
}
