package com.nexo.data.remote.sync

import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.testutil.FakeSyncOutboxDao
import com.nexo.testutil.TEST_USER_ID
import io.github.jan.supabase.exceptions.RestException
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * Unit tests for [OutboxCommit]: ack, count, poison and the start-of-pass
 * filter, against a MockK [SyncOutboxDao] and a fixed clock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OutboxCommitTest {
    private lateinit var outboxDao: SyncOutboxDao
    private lateinit var outbox: OutboxCommit

    @Before
    fun setUp() {
        outboxDao = mockk(relaxed = true)
        outbox = OutboxCommit(outboxDao = outboxDao, clock = { NOW })
    }

    @After
    fun tearDown() {
        io.mockk.unmockkAll()
    }

    private fun item(
        id: String,
        retryCount: Int = 0,
        createdAt: Long = FRESH,
        type: SyncEntityType = SyncEntityType.READING_PROGRESS,
    ): SyncOutboxEntity =
        SyncOutboxEntity(
            id = id,
            entityType = type.name,
            entityId = "book-1",
            operation = SyncOperation.UPDATE.name,
            payloadJson = "{}",
            createdAtEpochMillis = createdAt,
            retryCount = retryCount,
            userId = TEST_USER_ID,
        )

    private fun rest(status: Int): RestException =
        mockk(relaxed = true) {
            every { statusCode } returns status
            every { message } returns "http $status"
        }

    // ─── Ok ─────────────────────────────────────────────────────────────

    @Test
    fun commit_applyOk_deletesItemAndReturnsAcked() =
        runTest {
            val outcome = outbox.commit(item("outbox-1")) { ApplyOutcome.Ok }

            assertEquals(CommitOutcome.Acked, outcome)
            coVerify(exactly = 1) { outboxDao.deleteById("outbox-1", TEST_USER_ID) }
            coVerify(exactly = 0) { outboxDao.incrementRetryCount(any(), any(), any()) }
        }

    // ─── Transient failures are never counted ───────────────────────────

    @Test
    fun commit_transientFailure_neverIncrementsNorPrunes_after20Attempts() =
        runTest {
            val dao = FakeSyncOutboxDao()
            val commit = OutboxCommit(dao, clock = { NOW })
            // Old enough to be pruned if it were ever counted.
            dao.insert(item("offline", retryCount = 0, createdAt = STALE))
            val failures = listOf(IOException("offline"), rest(503), rest(429))

            repeat(20) { attempt ->
                val row = commit.selectPushable(dao.getPendingItems(TEST_USER_ID)).single()
                val outcome = commit.commit(row) { ApplyOutcome.Retryable(failures[attempt % failures.size]) }
                assertTrue(outcome is CommitOutcome.Retryable)
            }

            val row = dao.getPendingItems(TEST_USER_ID).single()
            assertEquals(0, row.retryCount)
            assertEquals(0, dao.incrementCalls)
            assertEquals(0, dao.pruneCalls)
        }

    @Test
    fun commit_transientFailure_onAlreadyCountedStaleRow_doesNotPoison() =
        runTest {
            val outcome =
                outbox.commit(item("o", retryCount = 30, createdAt = STALE)) {
                    ApplyOutcome.Retryable(IOException("offline"))
                }

            assertTrue(outcome is CommitOutcome.Retryable)
            coVerify(exactly = 0) { outboxDao.incrementRetryCount(any(), any(), any()) }
            coVerify(exactly = 0) { outboxDao.deleteById(any(), any()) }
        }

    // ─── Rejections are counted ─────────────────────────────────────────

    @Test
    fun commit_badRequest_increments() =
        runTest {
            val cause = rest(400)
            val outcome = outbox.commit(item("outbox-2", retryCount = 1)) { ApplyOutcome.Retryable(cause) }

            assertEquals(CommitOutcome.Retryable(cause), outcome)
            coVerify(exactly = 1) { outboxDao.incrementRetryCount("outbox-2", TEST_USER_ID, "http 400") }
            coVerify(exactly = 0) { outboxDao.deleteById(any(), any()) }
        }

    @Test
    fun commit_authFailure_keepsCounting() =
        runTest {
            outbox.commit(item("auth")) { ApplyOutcome.Retryable(rest(401)) }

            coVerify(exactly = 1) { outboxDao.incrementRetryCount("auth", TEST_USER_ID, "http 401") }
        }

    @Test
    fun commit_threeRejections_noLongerPrune() =
        runTest {
            val outcome = outbox.commit(item("outbox-3", retryCount = 2)) { ApplyOutcome.Retryable(RuntimeException("rejected")) }

            assertTrue(outcome is CommitOutcome.Retryable)
            coVerify(exactly = 1) { outboxDao.incrementRetryCount("outbox-3", TEST_USER_ID, "rejected") }
            coVerify(exactly = 0) { outboxDao.deleteById(any(), any()) }
        }

    // ─── Poison only past BOTH thresholds ───────────────────────────────

    @Test
    fun commit_tenthRejectionOnStaleRow_poisons() =
        runTest {
            val cause = rest(422)
            val outcome = outbox.commit(item("old", retryCount = 9, createdAt = STALE)) { ApplyOutcome.Retryable(cause) }

            assertEquals(CommitOutcome.Poison(cause), outcome)
            coVerify(exactly = 1) { outboxDao.incrementRetryCount("old", TEST_USER_ID, "http 422") }
            coVerify(exactly = 1) { outboxDao.deleteById("old", TEST_USER_ID) }
        }

    @Test
    fun commit_manyRejectionsOnFreshRow_doesNotPoison() =
        runTest {
            val outcome = outbox.commit(item("young", retryCount = 30, createdAt = FRESH)) { ApplyOutcome.Retryable(rest(400)) }

            assertTrue(outcome is CommitOutcome.Retryable)
            coVerify(exactly = 0) { outboxDao.deleteById(any(), any()) }
        }

    @Test
    fun commit_ninthRejectionOnStaleRow_doesNotPoison() =
        runTest {
            val outcome = outbox.commit(item("old", retryCount = 8, createdAt = STALE)) { ApplyOutcome.Retryable(rest(400)) }

            assertTrue(outcome is CommitOutcome.Retryable)
            coVerify(exactly = 0) { outboxDao.deleteById(any(), any()) }
        }

    @Test
    fun isPoisoned_requiresBothThresholds_andNeverDropsSessions() {
        assertTrue(outbox.isPoisoned(item("a", retryCount = 10, createdAt = STALE)))
        assertTrue(!outbox.isPoisoned(item("b", retryCount = 9, createdAt = STALE)))
        assertTrue(!outbox.isPoisoned(item("c", retryCount = 10, createdAt = NOW - SEVEN_DAYS)))
        assertTrue(!outbox.isPoisoned(item("d", retryCount = 40, createdAt = FRESH)))
        assertTrue(
            !outbox.isPoisoned(
                item("e", retryCount = 40, createdAt = STALE, type = SyncEntityType.READING_SESSION),
            ),
        )
    }

    // ─── Explicit Poison ────────────────────────────────────────────────

    @Test
    fun commit_applyPoison_deletesItemAndReturnsPoison() =
        runTest {
            val cause = IllegalStateException("bad_payload")
            val outcome = outbox.commit(item("outbox-5")) { ApplyOutcome.Poison(cause) }

            assertEquals(CommitOutcome.Poison(cause), outcome)
            coVerify(exactly = 1) { outboxDao.deleteById("outbox-5", TEST_USER_ID) }
            coVerify(exactly = 0) { outboxDao.incrementRetryCount(any(), any(), any()) }
        }

    // ─── selectPushable ─────────────────────────────────────────────────

    @Test
    fun selectPushable_dropsPoisonedRows_andSkipsExhaustedOnes() =
        runTest {
            val keep = item("keep", retryCount = 3, createdAt = STALE)
            val exhaustedFresh = item("exhausted", retryCount = 50, createdAt = FRESH)
            val stale = item("stale", retryCount = 12, createdAt = STALE)
            val session = item("session", retryCount = 12, createdAt = STALE, type = SyncEntityType.READING_SESSION)

            val pushable = outbox.selectPushable(listOf(keep, exhaustedFresh, stale, session))

            assertEquals(listOf(keep, session), pushable)
            coVerify(exactly = 1) { outboxDao.deleteById("stale", TEST_USER_ID) }
            coVerify(exactly = 0) { outboxDao.deleteById("exhausted", any()) }
        }

    // ─── processOutboxStream ────────────────────────────────────────────

    @Test
    fun processOutboxStream_preservesOrdering() =
        runTest {
            val batch = listOf(item("A"), item("B"), item("C"))
            val events =
                outbox
                    .processOutboxStream(
                        items = flowOf(batch),
                        apply = { ApplyOutcome.Ok },
                    ).take(3)
                    .toList()

            assertEquals(
                listOf(
                    CommitEvent.Acked("A"),
                    CommitEvent.Acked("B"),
                    CommitEvent.Acked("C"),
                ),
                events,
            )
            coVerify(exactly = 1) { outboxDao.deleteById("A", TEST_USER_ID) }
            coVerify(exactly = 1) { outboxDao.deleteById("B", TEST_USER_ID) }
            coVerify(exactly = 1) { outboxDao.deleteById("C", TEST_USER_ID) }
        }

    @Test
    fun processOutboxStream_emitsMixedAckedRetriedPruned() =
        runTest {
            val batch =
                listOf(
                    item("A"),
                    item("B", retryCount = 1), // rejected → counted → Retried(2)
                    item("C", retryCount = 9, createdAt = STALE), // rejected → 10 + stale → Pruned
                    item("D", retryCount = 4), // offline → not counted → Retried(4)
                )
            val events =
                outbox
                    .processOutboxStream(
                        items = flowOf(batch),
                        apply = { item ->
                            when (item.id) {
                                "A" -> ApplyOutcome.Ok
                                "B" -> ApplyOutcome.Retryable(RuntimeException("rejected"))
                                "C" -> ApplyOutcome.Retryable(RuntimeException("rejected"))
                                "D" -> ApplyOutcome.Retryable(IOException("offline"))
                                else -> error("unexpected id ${item.id}")
                            }
                        },
                    ).take(4)
                    .toList()

            assertEquals(CommitEvent.Acked("A"), events[0])
            assertEquals(CommitEvent.Retried("B", 2, "rejected"), events[1])
            assertEquals(CommitEvent.Pruned("C", "rejected"), events[2])
            assertEquals(CommitEvent.Retried("D", 4, "offline"), events[3])
        }

    // ─── no implicit backoff ────────────────────────────────────────────

    @Test
    fun commit_doesNotEnforceBackoff_applyIsCalledOnceNoDelay() =
        runTest {
            var applyCalls = 0
            val outcome =
                outbox.commit(item("outbox-6")) {
                    applyCalls++
                    ApplyOutcome.Retryable(RuntimeException("retry"))
                }

            assertEquals(1, applyCalls)
            assertNotEquals(CommitOutcome.Acked, outcome)
            coVerify(exactly = 1) { outboxDao.incrementRetryCount("outbox-6", TEST_USER_ID, "retry") }
        }

    // ─── apply throws → exception bubbles, NOT converted to Retryable ──

    @Test
    fun commit_applyThrows_propagatesException_notCaught() =
        runTest {
            val thrown = RuntimeException("apply failed")

            val caught =
                runCatching {
                    outbox.commit(item("outbox-throw")) { throw thrown }
                }.exceptionOrNull()

            assertNotNull(caught)
            assertEquals(thrown, caught)
            coVerify(exactly = 0) { outboxDao.deleteById(any(), any()) }
            coVerify(exactly = 0) { outboxDao.incrementRetryCount(any(), any(), any()) }
        }

    // ─── Discarded-change counter ───────────────────────────────────────

    @Test
    fun everyDropSiteCountsOneDiscardedChange_perUser() =
        runTest {
            val discarded = InMemoryDiscardedChangesStore()
            val commit = OutboxCommit(outboxDao, clock = { NOW }, discarded = discarded)

            // 1. Caller-declared unrecoverable.
            commit.commit(item("rejected")) { ApplyOutcome.Poison(rest(422)) }
            // 2. A counted failure that crosses both thresholds.
            commit.commit(item("exhausted", retryCount = 9, createdAt = STALE)) { ApplyOutcome.Retryable(rest(400)) }
            // 3. The start-of-pass filter.
            commit.selectPushable(listOf(item("filtered", retryCount = 10, createdAt = STALE)))
            // Another account's drop never lands on this one.
            commit.commit(item("other").copy(userId = OTHER_USER)) { ApplyOutcome.Poison(rest(422)) }

            assertEquals(3, discarded.get(TEST_USER_ID))
            assertEquals(1, discarded.get(OTHER_USER))
        }

    @Test
    fun ackedRetriedAndTransientRowsAreNotCountedAsDiscarded() =
        runTest {
            val discarded = InMemoryDiscardedChangesStore()
            val commit = OutboxCommit(outboxDao, clock = { NOW }, discarded = discarded)

            commit.commit(item("ok")) { ApplyOutcome.Ok }
            commit.commit(item("offline", retryCount = 9, createdAt = STALE)) { ApplyOutcome.Retryable(IOException("offline")) }
            commit.commit(item("young", retryCount = 9)) { ApplyOutcome.Retryable(rest(400)) }
            commit.selectPushable(listOf(item("session", retryCount = 10, createdAt = STALE, type = SyncEntityType.READING_SESSION)))

            assertEquals(0, discarded.get(TEST_USER_ID))
        }

    // ─── Server rejected the session token ──────────────────────────────

    @Test
    fun jwtExpired401_refreshesOnceAndRetriesOnce() =
        runTest {
            var refreshes = 0
            var applies = 0
            val commit =
                OutboxCommit(outboxDao, clock = { NOW }, refreshRejectedSession = {
                    refreshes++
                    true
                })

            val outcome =
                commit.commit(item("expired")) {
                    applies++
                    if (applies == 1) ApplyOutcome.Retryable(jwtExpired()) else ApplyOutcome.Ok
                }

            assertEquals(CommitOutcome.Acked, outcome)
            assertEquals(1, refreshes)
            assertEquals(2, applies)
            coVerify(exactly = 0) { outboxDao.incrementRetryCount(any(), any(), any()) }
        }

    @Test
    fun stillRejectedAfterRefresh_doesNotRefreshAgain() =
        runTest {
            var refreshes = 0
            var applies = 0
            val commit =
                OutboxCommit(outboxDao, clock = { NOW }, refreshRejectedSession = {
                    refreshes++
                    true
                })

            val outcome =
                commit.commit(item("expired")) {
                    applies++
                    ApplyOutcome.Retryable(jwtExpired())
                }

            assertTrue(outcome is CommitOutcome.Retryable)
            assertEquals(1, refreshes)
            assertEquals(2, applies)
            coVerify(exactly = 1) { outboxDao.incrementRetryCount("expired", TEST_USER_ID, any()) }
        }

    @Test
    fun failingRefresh_keepsTodaysBehaviourWithoutRetrying() =
        runTest {
            var refreshes = 0
            var applies = 0
            val commit =
                OutboxCommit(outboxDao, clock = { NOW }, refreshRejectedSession = {
                    refreshes++
                    false
                })

            val outcome =
                commit.commit(item("expired")) {
                    applies++
                    ApplyOutcome.Retryable(jwtExpired())
                }

            assertTrue(outcome is CommitOutcome.Retryable)
            assertEquals(1, refreshes)
            assertEquals(1, applies)
            coVerify(exactly = 1) { outboxDao.incrementRetryCount("expired", TEST_USER_ID, any()) }
        }

    @Test
    fun otherFailures_neverForceARefresh() =
        runTest {
            var refreshes = 0
            val commit =
                OutboxCommit(outboxDao, clock = { NOW }, refreshRejectedSession = {
                    refreshes++
                    true
                })

            commit.commit(item("forbidden")) { ApplyOutcome.Retryable(rest(403)) }
            commit.commit(item("offline")) { ApplyOutcome.Retryable(IOException("offline")) }
            commit.commit(item("rejected")) { ApplyOutcome.Retryable(rest(422)) }

            assertEquals(0, refreshes)
        }

    @Test
    fun pullRejectedForExpiredJwt_refreshesOnceAndRetriesOnce() =
        runTest {
            var refreshes = 0
            var calls = 0
            val commit =
                OutboxCommit(outboxDao, clock = { NOW }, refreshRejectedSession = {
                    refreshes++
                    true
                })

            val result =
                commit.retryOnceIfSessionRejected {
                    calls++
                    if (calls == 1) throw IllegalStateException("JWT expired") else "rows"
                }

            assertEquals("rows", result)
            assertEquals(1, refreshes)
            assertEquals(2, calls)
        }

    @Test
    fun pullWithFailingRefresh_rethrowsWithoutLooping() =
        runTest {
            var refreshes = 0
            var calls = 0
            val commit =
                OutboxCommit(outboxDao, clock = { NOW }, refreshRejectedSession = {
                    refreshes++
                    false
                })

            val thrown =
                runCatching {
                    commit.retryOnceIfSessionRejected<String> {
                        calls++
                        throw jwtExpired()
                    }
                }.exceptionOrNull()

            assertNotNull(thrown)
            assertEquals(1, refreshes)
            assertEquals(1, calls)
        }

    private fun jwtExpired(): RestException = rest(401).also { every { it.message } returns "JWT expired" }

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val SEVEN_DAYS = 7L * 24 * 60 * 60 * 1000
        const val FRESH = NOW - 60_000L
        const val STALE = NOW - SEVEN_DAYS - 1
        const val OTHER_USER = "other-user"
    }
}
