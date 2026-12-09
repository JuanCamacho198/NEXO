package com.nexo.presentation.viewmodel

import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.remote.sync.SyncOrchestrator
import com.nexo.data.remote.sync.SyncState
import com.nexo.domain.connectivity.FakeConnectivityObserver
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.presentation.feature.library.SyncChipState
import com.nexo.testutil.FakeSyncOutboxDao
import com.nexo.testutil.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncChipViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val activeUser = ActiveUserProvider()
    private val outboxDao = FakeSyncOutboxDao()
    private val connectivity = FakeConnectivityObserver(initiallyOnline = true)
    private val orchestrator = FakeSyncOrchestrator()

    private fun TestScope.viewModel(): SyncChipViewModel =
        SyncChipViewModel(activeUser, outboxDao, connectivity, orchestrator).also {
            it.chip.launchIn(backgroundScope)
        }

    private fun outboxRow(
        id: String,
        userId: String,
        entityType: String = "HIGHLIGHT",
        operation: String = "UPSERT",
    ) = SyncOutboxEntity(
        id = id,
        entityType = entityType,
        entityId = id,
        operation = operation,
        payloadJson = "{}",
        createdAtEpochMillis = 0L,
        userId = userId,
    )

    @Test
    fun onlineAndSettledShowsNothing() =
        runTest {
            activeUser.set(USER)
            val viewModel = viewModel()
            advanceUntilIdle()

            assertNull(viewModel.chip.value)
        }

    @Test
    fun goingOfflineCountsOnlyTheActiveAccountsPendingChanges() =
        runTest {
            outboxDao.insert(outboxRow("a", USER))
            outboxDao.insert(outboxRow("b", USER))
            outboxDao.insert(outboxRow("c", OTHER_USER))
            activeUser.set(USER)
            val viewModel = viewModel()

            connectivity.setOnline(false)
            advanceUntilIdle()

            assertEquals(SyncChipState.OfflinePending(2), viewModel.chip.value)
        }

    @Test
    fun bookFilesWaitingForDriveAreNotCountedAsChanges() =
        runTest {
            repeat(8) { outboxDao.insert(outboxRow("book$it", USER, entityType = "BOOK", operation = "CREATE")) }
            outboxDao.insert(outboxRow("hl", USER))
            activeUser.set(USER)
            val viewModel = viewModel()

            connectivity.setOnline(false)
            advanceUntilIdle()

            assertEquals(SyncChipState.OfflinePending(1), viewModel.chip.value)
            assertEquals(9, outboxDao.items.size)
        }

    @Test
    fun aChangeQueuedWhileOfflineUpdatesTheCount() =
        runTest {
            activeUser.set(USER)
            connectivity.setOnline(false)
            val viewModel = viewModel()
            advanceUntilIdle()
            assertEquals(SyncChipState.Offline, viewModel.chip.value)

            outboxDao.insert(outboxRow("a", USER))
            advanceUntilIdle()

            assertEquals(SyncChipState.OfflinePending(1), viewModel.chip.value)
        }

    @Test
    fun reconnectingSaysSyncingUntilTheOutboxDrains() =
        runTest {
            outboxDao.insert(outboxRow("a", USER))
            activeUser.set(USER)
            connectivity.setOnline(false)
            val viewModel = viewModel()
            advanceUntilIdle()

            connectivity.setOnline(true)
            orchestrator.state.value = SyncState.Active
            advanceUntilIdle()
            assertEquals(SyncChipState.Syncing, viewModel.chip.value)

            outboxDao.deleteById("a", USER)
            orchestrator.state.value = SyncState.Idle
            advanceUntilIdle()
            assertNull(viewModel.chip.value)
        }

    @Test
    fun onlineWithChangesStuckForANonNetworkReasonLeavesTheSlotToTheExistingPill() =
        runTest {
            outboxDao.insert(outboxRow("a", USER))
            activeUser.set(USER)
            orchestrator.state.value = SyncState.Error("rejected")
            val viewModel = viewModel()
            advanceUntilIdle()

            assertNull(viewModel.chip.value)
        }

    @Test
    fun signedOutOfflineShowsPlainOffline() =
        runTest {
            outboxDao.insert(outboxRow("a", USER))
            connectivity.setOnline(false)
            val viewModel = viewModel()
            advanceUntilIdle()

            assertEquals(SyncChipState.Offline, viewModel.chip.value)
        }

    private class FakeSyncOrchestrator : SyncOrchestrator {
        override val state: MutableStateFlow<SyncState> = MutableStateFlow(SyncState.Idle)

        override val pendingCount: Flow<Int> = emptyFlow()

        override suspend fun start(userId: String) {}

        override suspend fun stop() {}

        override suspend fun schedulePush() {}

        override suspend fun schedulePull() {}
    }

    private companion object {
        const val USER = "user-a"
        const val OTHER_USER = "user-b"
    }
}
