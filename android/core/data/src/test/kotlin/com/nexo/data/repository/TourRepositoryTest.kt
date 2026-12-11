package com.nexo.data.repository

import com.nexo.data.session.PendingTourOp
import com.nexo.data.session.TourLocalStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class TourRepositoryTest {
    private class FakeLocal : TourLocalStore {
        val completed = mutableMapOf<String?, Set<String>>()
        val pending = mutableMapOf<String?, List<PendingTourOp>>()

        override fun completed(owner: String?) = completed[owner].orEmpty()

        override fun setCompleted(
            owner: String?,
            tourIds: Set<String>,
        ) {
            completed[owner] = tourIds
        }

        override fun pending(owner: String?) = pending[owner].orEmpty()

        override fun setPending(
            owner: String?,
            ops: List<PendingTourOp>,
        ) {
            pending[owner] = ops
        }
    }

    private val local = FakeLocal()
    private val remote = mockk<TourRemote>(relaxed = true)
    private val repository = TourRepository(local, remote)

    @Test
    fun markCompleted_remoteSucceeds_cachesLocallyAndLeavesNothingPending() =
        runTest {
            coEvery { remote.markCompleted(LIBRARY) } returns setOf(LIBRARY)

            repository.markCompleted(USER, LIBRARY)

            assertTrue(repository.isCompleted(USER, LIBRARY))
            assertTrue(local.pending(USER).isEmpty())
        }

    @Test
    fun markCompleted_readerAndTip_persistIndependentlyOfLibrary() =
        runTest {
            coEvery { remote.markCompleted(READER) } returns setOf(READER)
            coEvery { remote.markCompleted(TIP) } returns setOf(READER, TIP)

            repository.markCompleted(USER, READER)
            repository.markCompleted(USER, TIP)

            assertTrue(repository.isCompleted(USER, READER))
            assertTrue(repository.isCompleted(USER, TIP))
            assertFalse(repository.isCompleted(USER, LIBRARY))
        }

    @Test
    fun markCompleted_remoteFails_keepsLocalAndQueuesPendingOp() =
        runTest {
            coEvery { remote.markCompleted(any()) } throws IOException("offline")

            repository.markCompleted(USER, LIBRARY)

            assertTrue(repository.isCompleted(USER, LIBRARY))
            assertEquals(listOf(PendingTourOp.Mark(LIBRARY)), local.pending(USER))
        }

    @Test
    fun markCompleted_anonymousSession_neverCallsServer() =
        runTest {
            repository.markCompleted(null, LIBRARY)
            repository.markCompleted("local-device", READER)

            assertTrue(repository.isCompleted(null, LIBRARY))
            assertTrue(repository.isCompleted("local-device", READER))
            coVerify(exactly = 0) { remote.markCompleted(any()) }
        }

    @Test
    fun sync_localAndRemoteDiffer_storesUnionAndUploadsLocalOnlyIds() =
        runTest {
            local.setCompleted(USER, setOf(LIBRARY))
            coEvery { remote.fetchCompleted(USER) } returns setOf(READER)

            repository.sync(USER)

            assertEquals(setOf(LIBRARY, READER), local.completed(USER))
            coVerify(exactly = 1) { remote.markCompleted(LIBRARY) }
            coVerify(exactly = 0) { remote.markCompleted(READER) }
        }

    @Test
    fun sync_fetchFails_keepsLocalCacheUntouched() =
        runTest {
            local.setCompleted(USER, setOf(LIBRARY))
            coEvery { remote.fetchCompleted(any()) } throws IOException("offline")

            repository.sync(USER)

            assertEquals(setOf(LIBRARY), local.completed(USER))
        }

    @Test
    fun sync_pendingOps_replaysInOrderBeforeReading() =
        runTest {
            local.setPending(USER, listOf(PendingTourOp.Reset, PendingTourOp.Mark(LIBRARY)))
            coEvery { remote.fetchCompleted(USER) } returns setOf(LIBRARY)

            repository.sync(USER)

            coVerifyOrder {
                remote.reset()
                remote.markCompleted(LIBRARY)
                remote.fetchCompleted(USER)
            }
            assertTrue(local.pending(USER).isEmpty())
        }

    @Test
    fun sync_pendingFlushFails_skipsReadAndKeepsRemainingOps() =
        runTest {
            local.setPending(USER, listOf(PendingTourOp.Mark(LIBRARY), PendingTourOp.Mark(READER)))
            coEvery { remote.markCompleted(LIBRARY) } returns setOf(LIBRARY)
            coEvery { remote.markCompleted(READER) } throws IOException("offline")

            repository.sync(USER)

            assertEquals(listOf(PendingTourOp.Mark(READER)), local.pending(USER))
            coVerify(exactly = 0) { remote.fetchCompleted(any()) }
        }

    @Test
    fun reset_remoteFails_clearsLocalAndQueuesOnlyTheReset() =
        runTest {
            local.setCompleted(USER, setOf(LIBRARY))
            local.setPending(USER, listOf(PendingTourOp.Mark(LIBRARY)))
            coEvery { remote.markCompleted(any()) } throws IOException("offline")
            coEvery { remote.reset() } throws IOException("offline")

            repository.reset(USER)

            assertFalse(repository.isCompleted(USER, LIBRARY))
            assertEquals(listOf(PendingTourOp.Reset), local.pending(USER))
        }

    private companion object {
        const val USER = "8f1c2a8e-0000-4000-8000-000000000001"
        const val LIBRARY = "library_v1"
        const val READER = "reader_v1"
        const val TIP = "tip_first_highlight_v1"
    }
}
