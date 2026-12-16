package com.nexo.presentation.viewmodel

import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.remote.supabase.ClockOffsetTracker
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
    private var deviceNow = SERVER_MILLIS
    private val clockOffset = ClockOffsetTracker(deviceClock = { deviceNow })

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

            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded, clockOffset)
            viewModel.uiState.launchIn(backgroundScope)
            advanceUntilIdle()

            assertEquals(
                SyncStatusUiState(pendingCount = 2, lastSyncedAtMillis = LAST_PULL, discardedCount = 1),
                viewModel.uiState.value,
            )
        }

    @Test
    fun bookFilesWaitingForDriveAreReportedApartFromTheChanges() =
        runTest {
            repeat(8) { outboxDao.insert(outboxRow("book$it", USER, entityType = "BOOK", operation = "CREATE")) }
            outboxDao.insert(outboxRow("hl", USER))
            outboxDao.insert(outboxRow("theirs", OTHER_USER, entityType = "BOOK", operation = "CREATE"))
            activeUser.set(USER)

            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded, clockOffset)
            viewModel.uiState.launchIn(backgroundScope)
            advanceUntilIdle()

            assertEquals(1, viewModel.uiState.value.pendingCount)
            assertEquals(8, viewModel.uiState.value.driveUploadsWaiting)
        }

    @Test
    fun lastSyncedIsNullWhenThisAccountNeverFinishedAPull() =
        runTest {
            activeUser.set(USER)

            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded, clockOffset)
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
            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded, clockOffset)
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

            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded, clockOffset)
            viewModel.uiState.launchIn(backgroundScope)
            advanceUntilIdle()

            assertEquals(SyncStatusUiState(), viewModel.uiState.value)
        }

    @Test
    fun clockWarningIsHiddenWhileTheOffsetIsUnknown() =
        runTest {
            activeUser.set(USER)
            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded, clockOffset)
            viewModel.uiState.launchIn(backgroundScope)
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.clockOffsetMillis)
            assertNull(viewModel.uiState.value.clockWarningMinutes)
        }

    @Test
    fun clockWarningShowsTheMinutesOnlyPastTwoMinutes() =
        runTest {
            activeUser.set(USER)
            val viewModel = SyncStatusViewModel(activeUser, outboxDao, cursor, discarded, clockOffset)
            viewModel.uiState.launchIn(backgroundScope)

            deviceNow = SERVER_MILLIS + 90_000L
            clockOffset.recordServerDate(SERVER_DATE)
            advanceUntilIdle()
            assertEquals(90_000L, viewModel.uiState.value.clockOffsetMillis)
            assertNull(viewModel.uiState.value.clockWarningMinutes)

            deviceNow = SERVER_MILLIS - 7 * 60_000L
            repeat(3) { clockOffset.recordServerDate(SERVER_DATE) }
            advanceUntilIdle()
            assertEquals(7L, viewModel.uiState.value.clockWarningMinutes)
        }

    private companion object {
        const val USER = "user-1"
        const val OTHER_USER = "user-2"
        const val LAST_PULL = 1_700_000_000_000L
        const val SERVER_DATE = "Sat, 05 Dec 2026 14:00:00 GMT"
        const val SERVER_MILLIS = 1_796_479_200_000L
    }
}
