package com.nexo.data.local.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexo.data.local.AppDatabase
import com.nexo.data.local.entity.SyncOutboxEntity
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
class SyncOutboxDaoPendingCountTest {
    private lateinit var db: AppDatabase
    private lateinit var dao: SyncOutboxDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        dao = db.syncOutboxDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun row(
        id: String,
        type: String,
        operation: String,
        userId: String = USER,
    ) = SyncOutboxEntity(
        id = id,
        entityType = type,
        entityId = id,
        operation = operation,
        payloadJson = "{}",
        createdAtEpochMillis = 0L,
        userId = userId,
    )

    @Test
    fun bookFileUploadsAreNotCountedAsPendingChanges() =
        runBlocking {
            repeat(8) { dao.insert(row("book$it", "BOOK", "CREATE")) }
            dao.insert(row("hl", "HIGHLIGHT", "UPSERT"))

            assertEquals(1, dao.observePendingDataChangeCount(USER).first())
            assertEquals(8, dao.observePendingBookUploadCount(USER).first())
            assertEquals(9, dao.observePendingCount(USER).first())
        }

    @Test
    fun bookMetadataChangesStillCountAsPendingChanges() =
        runBlocking {
            dao.insert(row("upd", "BOOK", "UPDATE"))
            dao.insert(row("del", "BOOK", "DELETE"))
            dao.insert(row("prog", "READING_PROGRESS", "UPSERT"))
            dao.insert(row("bm", "BOOKMARK", "UPSERT"))

            assertEquals(4, dao.observePendingDataChangeCount(USER).first())
            assertEquals(0, dao.observePendingBookUploadCount(USER).first())
        }

    @Test
    fun bookStateAndCollectionChangesCountAsPendingChanges() =
        runBlocking {
            dao.insert(row("rating", "BOOK_STATE", "UPDATE"))
            dao.insert(row("col", "COLLECTION", "UPSERT"))
            dao.insert(row("member", "COLLECTION_BOOK", "UPSERT"))

            assertEquals(3, dao.observePendingDataChangeCount(USER).first())
            assertEquals(0, dao.observePendingBookUploadCount(USER).first())
        }

    @Test
    fun countsAreScopedToTheAccount() =
        runBlocking {
            dao.insert(row("mine", "BOOK", "CREATE"))
            dao.insert(row("theirs", "BOOK", "CREATE", userId = OTHER_USER))
            dao.insert(row("theirHl", "HIGHLIGHT", "UPSERT", userId = OTHER_USER))

            assertEquals(1, dao.observePendingBookUploadCount(USER).first())
            assertEquals(0, dao.observePendingDataChangeCount(USER).first())
        }

    private companion object {
        const val USER = "user-a"
        const val OTHER_USER = "user-b"
    }
}
