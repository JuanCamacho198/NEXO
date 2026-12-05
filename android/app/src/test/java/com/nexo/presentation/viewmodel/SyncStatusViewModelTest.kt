package com.nexo.presentation.viewmodel

import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.remote.supabase.InMemoryCatchUpCursorStore
import com.nexo.data.remote.sync.InMemoryDiscardedChangesStore
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.testutil.FakeSyncOutboxDao
import com.nexo.testutil.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncStatusViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val activeUser = ActiveUserProvider()
    private val outboxDao = FakeSyncOutboxDao()
    private val cursor = InMemoryCatchUpCursorStore()
    private val discarded = InMemoryDiscardedChangesStore()

    private fun outboxRow(
        id: String,
        userId: String,
    ) = SyncOutboxEntity(
        id = id,
        entityType = "HIGHLIGHT",
        entityId = id,
        operation = "UPSERT",
        payloadJson = "{}",
        createdAtEpochMillis = 0L,
        userId = userId,
    )

    @Test
    fun exposesThePendingCountAndLastPullOfTheActiveUser() =
        runTest {
            outboxDao.insert(outboxRow("a", USER))
            outboxDao.insert(outboxRow("b", USER))
            outboxDao.insert(outboxRow("c", OTHER_USER))
            cursor.set(USER, LAST_PULL)
            cursor.set(OTHER_USER, LAST_PULL + 1)
            discarded.increment(USER)
            discarded.increment(OTHER_USER)
            discarded.increment(OTHER_USER)
            activeUser.set(USER)

            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded)
            viewModel.uiState.launchIn(backgroundScope)
            advanceUntilIdle()

            assertEquals(
                SyncStatusUiState(pendingCount = 2, lastSyncedAtMillis = LAST_PULL, discardedCount = 1),
                viewModel.uiState.value,
            )
        }

    @Test
    fun lastSyncedIsNullWhenThisAccountNeverFinishedAPull() =
        runTest {
            activeUser.set(USER)

            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded)
            viewModel.uiState.launchIn(backgroundScope)
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.lastSyncedAtMillis)
            assertEquals(0, viewModel.uiState.value.pendingCount)
            assertEquals(0, viewModel.uiState.value.discardedCount)
        }

    @Test
    fun followsOutboxChangesAndRereadsTheLastPull() =
        runTest {
            activeUser.set(USER)
            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded)
            viewModel.uiState.launchIn(backgroundScope)
            advanceUntilIdle()

            cursor.set(USER, LAST_PULL)
            outboxDao.insert(outboxRow("a", USER))
            advanceUntilIdle()

            assertEquals(SyncStatusUiState(pendingCount = 1, lastSyncedAtMillis = LAST_PULL), viewModel.uiState.value)
        }

    @Test
    fun signedOutShowsTheEmptyState() =
        runTest {
            outboxDao.insert(outboxRow("a", USER))
            cursor.set(USER, LAST_PULL)

            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded)
            viewModel.uiState.launchIn(backgroundScope)
            advanceUntilIdle()

            assertEquals(SyncStatusUiState(), viewModel.uiState.value)
        }

    private companion object {
        const val USER = "user-1"
        const val OTHER_USER = "user-2"
        const val LAST_PULL = 1_700_000_000_000L
    }
}
