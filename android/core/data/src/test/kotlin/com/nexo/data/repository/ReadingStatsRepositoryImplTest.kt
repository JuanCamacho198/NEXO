package com.nexo.data.repository

import com.nexo.data.local.dao.ReadingSessionDao
import com.nexo.data.local.dao.ReadingStatsDao
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.ReadingSessionEntity
import com.nexo.data.local.entity.ReadingStatsEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.local.model.DailyReadingMinutes
import com.nexo.data.local.model.SessionDayRow
import com.nexo.data.sync.SessionDay
import com.nexo.domain.model.DailyReadingActivity
import com.nexo.domain.repository.ReadingStatsData
import com.nexo.domain.sync.OutboxDrainScheduler
import com.nexo.testutil.TEST_USER_ID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * Tests for the refactored ReadingStatsRepository — verifies the suspend
 * `getDailyActivity()` path (R5) and the book_stats → ReadingStatsData mapping.
 */
class ReadingStatsRepositoryImplTest {
    @Test
    fun getDailyActivity_withTheCloud_sumsEveryDeviceOfTheAccount() =
        runBlocking {
            val day = 86_400_000L
            val dao = FakeReadingSessionDao().apply { sessionDaysResult = listOf(SessionDayRow("phone-1", day, 10)) }
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = FakeReadingStatsDao(),
                    readingSessionDao = dao,
                    zoneId = ZoneId.of("UTC"),
                    remoteSessionDays = { listOf(SessionDay("phone-1", day, 10), SessionDay("desktop-1", day, 15)) },
                )

            assertEquals(listOf(DailyReadingActivity(dateEpochMillis = day, minutesRead = 25)), repository.getDailyActivity(TEST_USER_ID))
            assertEquals(TEST_USER_ID, dao.lastUserId)
        }

    @Test
    fun getDailyActivity_aggregatesSessionsByDateFromSuspendDao() =
        runBlocking {
            val fakeSessionDao =
                FakeReadingSessionDao().apply {
                    getDailyMinutesForUserResult =
                        listOf(
                            DailyReadingMinutes(dateEpochMillis = 20240101L, totalMinutes = 25),
                            DailyReadingMinutes(dateEpochMillis = 20240102L, totalMinutes = 10),
                        )
                }
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = FakeReadingStatsDao(),
                    readingSessionDao = fakeSessionDao,
                    zoneId = ZoneId.of("UTC"),
                )

            val result: List<DailyReadingActivity> = repository.getDailyActivity()

            assertEquals(2, result.size)
            assertEquals(DailyReadingActivity(dateEpochMillis = 20240101L, minutesRead = 25), result[0])
            assertEquals(DailyReadingActivity(dateEpochMillis = 20240102L, minutesRead = 10), result[1])
        }

    @Test
    fun getDailyActivity_isSuspendNotFlow_doesNotEmitOnSessionInsert() =
        runBlocking {
            val fakeSessionDao =
                FakeReadingSessionDao().apply {
                    getDailyMinutesForUserResult =
                        listOf(
                            DailyReadingMinutes(dateEpochMillis = 20240101L, totalMinutes = 5),
                        )
                }
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = FakeReadingStatsDao(),
                    readingSessionDao = fakeSessionDao,
                    zoneId = ZoneId.of("UTC"),
                )

            val first = repository.getDailyActivity()
            assertEquals(1, first.size)
            assertEquals(5, first.first().minutesRead)

            // Mutate the underlying "table" — since getDailyActivity is a suspend
            // function (not a Flow), observers of the old call site do not receive
            // automatic updates. A fresh suspend call re-reads the data.
            fakeSessionDao.getDailyMinutesForUserResult =
                listOf(
                    DailyReadingMinutes(dateEpochMillis = 20240101L, totalMinutes = 99),
                )

            val second = repository.getDailyActivity()
            assertEquals(99, second.first().minutesRead)
            // First snapshot is unchanged — no auto re-emission.
            assertEquals(5, first.first().minutesRead)
        }

    @Test
    fun getDailyActivity_returnsEmptyListWhenNoSessions() =
        runBlocking {
            val fakeSessionDao =
                FakeReadingSessionDao().apply {
                    getDailyMinutesForUserResult = emptyList()
                }
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = FakeReadingStatsDao(),
                    readingSessionDao = fakeSessionDao,
                    zoneId = ZoneId.of("UTC"),
                )

            val result = repository.getDailyActivity()
            assertTrue(result.isEmpty())
        }

    @Test
    fun getDailyActivity_passesUserIdThroughToScopedDao() =
        runBlocking {
            val fakeSessionDao =
                FakeReadingSessionDao().apply {
                    getDailyMinutesForUserResult =
                        listOf(
                            DailyReadingMinutes(dateEpochMillis = 20240101L, totalMinutes = 25),
                        )
                }
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = FakeReadingStatsDao(),
                    readingSessionDao = fakeSessionDao,
                    zoneId = ZoneId.of("UTC"),
                )

            val result = repository.getDailyActivity(userId = "user-42")

            assertEquals(1, result.size)
            assertEquals(DailyReadingActivity(dateEpochMillis = 20240101L, minutesRead = 25), result[0])
            assertEquals("user-42", fakeSessionDao.lastUserId)
        }

    @Test
    fun recordReadingSession_insertsSessionAndEnqueuesReadingSessionOutbox() =
        runBlocking {
            val fakeSessionDao = FakeReadingSessionDao()
            val fakeOutboxDao = FakeSyncOutboxDao()
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = FakeReadingStatsDao(),
                    readingSessionDao = fakeSessionDao,
                    outboxDao = fakeOutboxDao,
                    zoneId = ZoneId.of("UTC"),
                )

            repository.recordReadingSession(
                bookId = "book-1",
                startTimeEpochMillis = 1000L,
                durationMinutes = 5,
                userId = "user-42",
            )

            val inserted = fakeSessionDao.insertedSessions.single()
            assertEquals("book-1", inserted.bookId)
            assertEquals(1000L, inserted.startTimeEpochMillis)
            assertEquals(5, inserted.durationMinutes)
            assertEquals("user-42", inserted.userId)
            assertTrue("id should be deterministic sess_", inserted.id.startsWith("sess_"))
            assertTrue("updatedAtEpochMillis should be the LWW clock", inserted.updatedAtEpochMillis > 0L)

            val outbox = fakeOutboxDao.items.single()
            assertEquals(SyncEntityType.READING_SESSION.name, outbox.entityType)
            assertEquals(inserted.id, outbox.entityId)
            assertTrue(outbox.payloadJson.contains("\"id\":\"${inserted.id}\""))
            assertTrue(outbox.payloadJson.contains("\"userId\":\"user-42\""))
            assertTrue(outbox.payloadJson.contains("\"updatedAtEpochMillis\""))
        }

    @Test
    fun recordReadingSession_stampsUpdatedAtWithTheServerCorrectedClock() =
        runBlocking {
            val fakeSessionDao = FakeReadingSessionDao()
            val serverNow = 1_800_000_000_000L
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = FakeReadingStatsDao(),
                    readingSessionDao = fakeSessionDao,
                    zoneId = ZoneId.of("UTC"),
                    stampClock = { serverNow },
                )

            repository.recordReadingSession(bookId = "book-1", startTimeEpochMillis = 1000L, durationMinutes = 5, userId = "user-42")

            assertEquals(serverNow, fakeSessionDao.insertedSessions.single().updatedAtEpochMillis)
        }

    @Test
    fun recordReadingSession_nullOutboxDao_recordsLocallyOnly() =
        runBlocking {
            val fakeSessionDao = FakeReadingSessionDao()
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = FakeReadingStatsDao(),
                    readingSessionDao = fakeSessionDao,
                    outboxDao = null,
                    zoneId = ZoneId.of("UTC"),
                )

            repository.recordReadingSession(
                bookId = "book-1",
                startTimeEpochMillis = 2000L,
                durationMinutes = 3,
                userId = "",
            )

            assertEquals(1, fakeSessionDao.insertedSessions.size)
            assertEquals("", fakeSessionDao.insertedSessions.single().userId)
        }

    @Test
    fun recordReadingSession_schedulesDrainAfterSuccessfulEnqueue() =
        runBlocking {
            val scheduler = RecordingDrainScheduler()
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = FakeReadingStatsDao(),
                    readingSessionDao = FakeReadingSessionDao(),
                    outboxDao = FakeSyncOutboxDao(),
                    drainScheduler = scheduler,
                    zoneId = ZoneId.of("UTC"),
                )

            repository.recordReadingSession(
                bookId = "book-1",
                startTimeEpochMillis = 3000L,
                durationMinutes = 7,
                userId = "user-42",
            )

            assertEquals(1, scheduler.scheduleCount)
        }

    @Test
    fun recordReadingSession_nullOutboxDao_doesNotScheduleDrain() =
        runBlocking {
            val scheduler = RecordingDrainScheduler()
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = FakeReadingStatsDao(),
                    readingSessionDao = FakeReadingSessionDao(),
                    outboxDao = null,
                    drainScheduler = scheduler,
                    zoneId = ZoneId.of("UTC"),
                )

            repository.recordReadingSession(
                bookId = "book-1",
                startTimeEpochMillis = 4000L,
                durationMinutes = 2,
                userId = "user-42",
            )

            assertEquals(0, scheduler.scheduleCount)
        }

    @Test
    fun observeBookStats_mapsReadingStatsEntityToDomain() =
        runBlocking {
            val fakeStatsDao =
                FakeReadingStatsDao().apply {
                    allStatsState.value =
                        listOf(
                            ReadingStatsEntity(
                                bookId = "book-1",
                                totalMinutesRead = 60,
                                lastReadDateEpochMillis = 1000L,
                                sessionsCount = 4,
                                userId = TEST_USER_ID,
                            ),
                            ReadingStatsEntity(
                                bookId = "book-2",
                                totalMinutesRead = 30,
                                lastReadDateEpochMillis = 2000L,
                                sessionsCount = 2,
                                userId = TEST_USER_ID,
                            ),
                        )
                }
            val repository =
                ReadingStatsRepositoryImpl(
                    readingStatsDao = fakeStatsDao,
                    readingSessionDao = FakeReadingSessionDao(),
                    zoneId = ZoneId.of("UTC"),
                )

            val result: List<ReadingStatsData> = repository.observeBookStats(TEST_USER_ID).first()

            assertEquals(2, result.size)
            assertEquals("book-1", result[0].bookId)
            assertEquals(60L, result[0].totalMinutesRead)
            assertEquals(4, result[0].sessionsCount)
            assertEquals("book-2", result[1].bookId)
            assertEquals(30L, result[1].totalMinutesRead)
        }

    // ── Fakes ───────────────────────────────────────────────────────

    private class RecordingDrainScheduler : OutboxDrainScheduler {
        var scheduleCount: Int = 0

        override suspend fun scheduleDrain() {
            scheduleCount++
        }
    }

    private class FakeReadingSessionDao : ReadingSessionDao {
        var getDailyMinutesResult: List<DailyReadingMinutes> = emptyList()
        var getDailyMinutesFromDateResult: List<DailyReadingMinutes> = emptyList()
        var getDailyMinutesForUserResult: List<DailyReadingMinutes> = emptyList()
        var lastUserId: String? = null
        val insertedSessions = mutableListOf<ReadingSessionEntity>()

        override suspend fun insert(session: ReadingSessionEntity) {
            insertedSessions.add(session)
        }

        override fun getTotalMinutesForDateAndUser(
            date: Long,
            userId: String,
        ): Flow<Int> = MutableStateFlow(0)

        override fun getTotalMinutes(userId: String): Flow<Int> = MutableStateFlow(0)

        override fun getSessionCount(userId: String): Flow<Int> = MutableStateFlow(0)

        override fun getSessionCountForDateAndUser(
            date: Long,
            userId: String,
        ): Flow<Int> = MutableStateFlow(0)

        override fun observeSessionsForBook(
            bookId: String,
            userId: String,
        ): Flow<List<ReadingSessionEntity>> = MutableStateFlow(emptyList())

        override suspend fun deleteSessionsForBook(
            bookId: String,
            userId: String,
        ) = Unit

        override suspend fun count(userId: String): Int = insertedSessions.count { it.userId == userId }

        override suspend fun getAll(userId: String): List<ReadingSessionEntity> = insertedSessions.filter { it.userId == userId }

        override suspend fun getDailyMinutes(userId: String): List<DailyReadingMinutes> = getDailyMinutesResult

        override suspend fun getDailyMinutesFromDate(
            startDate: Long,
            userId: String,
        ): List<DailyReadingMinutes> = getDailyMinutesFromDateResult

        override suspend fun getById(
            id: String,
            userId: String,
        ): ReadingSessionEntity? = insertedSessions.firstOrNull { it.id == id && it.userId == userId }

        override suspend fun getDailyMinutesForUser(userId: String): List<DailyReadingMinutes> {
            lastUserId = userId
            return getDailyMinutesForUserResult
        }

        var sessionDaysResult: List<SessionDayRow> = emptyList()

        override suspend fun getSessionDaysForUser(userId: String): List<SessionDayRow> {
            lastUserId = userId
            return sessionDaysResult
        }
    }

    private class FakeReadingStatsDao : ReadingStatsDao {
        val allStatsState = MutableStateFlow<List<ReadingStatsEntity>>(emptyList())
        val totalMinutesState = MutableStateFlow<Long?>(0L)
        val statsForBook = MutableStateFlow<ReadingStatsEntity?>(null)

        override fun observeStatsForBook(
            bookId: String,
            userId: String,
        ): Flow<ReadingStatsEntity?> = statsForBook

        override fun observeAllStats(userId: String): Flow<List<ReadingStatsEntity>> = allStatsState

        override suspend fun upsert(stats: ReadingStatsEntity) {
            allStatsState.value =
                allStatsState.value
                    .filterNot { it.bookId == stats.bookId }
                    .plus(stats)
        }

        override fun observeTotalMinutesReadForUser(userId: String): Flow<Long?> = totalMinutesState

        override suspend fun deleteForBook(
            bookId: String,
            userId: String,
        ) {
            allStatsState.value = allStatsState.value.filterNot { it.bookId == bookId }
        }
    }

    private class FakeSyncOutboxDao : SyncOutboxDao {
        val items = mutableListOf<SyncOutboxEntity>()

        override suspend fun getPendingItems(userId: String): List<SyncOutboxEntity> = items.filter { it.userId == userId }

        override suspend fun insert(item: SyncOutboxEntity) {
            items.add(item)
        }

        override suspend fun deleteById(
            id: String,
            userId: String,
        ) {
            items.removeAll { it.id == id && it.userId == userId }
        }

        override suspend fun incrementRetryCount(
            id: String,
            userId: String,
            error: String,
        ) = Unit

        override suspend fun pruneFailedItems(
            userId: String,
            maxRetries: Int,
        ) = Unit

        override fun observePendingCount(userId: String): Flow<Int> = MutableStateFlow(items.count { it.userId == userId })

        override fun observePendingDataChangeCount(userId: String): Flow<Int> = observePendingCount(userId)

        override fun observePendingBookUploadCount(userId: String): Flow<Int> = MutableStateFlow(0)

        override suspend fun getByTypeAndEntityId(
            type: String,
            entityId: String,
            userId: String,
        ): SyncOutboxEntity? = items.firstOrNull { it.userId == userId && it.entityType == type && it.entityId == entityId }

        override suspend fun updatePayload(
            id: String,
            userId: String,
            payloadJson: String,
        ) {
            val idx = items.indexOfFirst { it.id == id && it.userId == userId }
            if (idx >= 0) items[idx] = items[idx].copy(payloadJson = payloadJson)
        }

        override suspend fun upsertCoalesced(item: SyncOutboxEntity) {
            val existing = item.entityId?.let { getByTypeAndEntityId(item.entityType, it, item.userId) }
            if (existing != null) updatePayload(existing.id, item.userId, item.payloadJson) else items.add(item)
        }
    }
}
