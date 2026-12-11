package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.remote.supabase.CatchUpCursorStore
import com.nexo.data.remote.supabase.ClockOffsetTracker
import com.nexo.data.remote.sync.DiscardedChangesStore
import com.nexo.domain.session.ActiveUserProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import kotlin.math.abs

data class SyncStatusUiState(
    val pendingCount: Int = 0,
    /** Books whose file still waits to be uploaded to Drive; not part of [pendingCount]. */
    val driveUploadsWaiting: Int = 0,
    /** End of the last complete catch-up pull, or null when this account never finished one here. */
    val lastSyncedAtMillis: Long? = null,
    /** Changes dropped from the outbox after the server kept refusing them. */
    val discardedCount: Int = 0,
    /** Device minus server clock; null until a server response has been seen. */
    val clockOffsetMillis: Long? = null,
) {
    /** Whole minutes the clock is off when that is past the warning threshold; null hides the warning. */
    val clockWarningMinutes: Long?
        get() =
            clockOffsetMillis
                ?.takeIf { ClockOffsetTracker.isClockOff(it) }
                ?.let { (abs(it) + MILLIS_PER_MINUTE / 2) / MILLIS_PER_MINUTE }

    private companion object {
        const val MILLIS_PER_MINUTE = 60_000L
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SyncStatusViewModel
    @Inject
    constructor(
        activeUser: ActiveUserProvider,
        outboxDao: SyncOutboxDao,
        catchUpCursor: CatchUpCursorStore,
        discarded: DiscardedChangesStore,
        clockOffset: ClockOffsetTracker,
    ) : ViewModel() {
        val uiState: StateFlow<SyncStatusUiState> =
            activeUser.userId
                .flatMapLatest { userId ->
                    if (userId.isNullOrBlank()) {
                        flowOf(SyncStatusUiState())
                    } else {
                        // The stores are re-read on every outbox change: a sync pass
                        // that drains or prunes the outbox is also when they move.
                        combine(
                            outboxDao.observePendingDataChangeCount(userId),
                            outboxDao.observePendingBookUploadCount(userId),
                        ) { pending, driveUploads ->
                            SyncStatusUiState(
                                pendingCount = pending,
                                driveUploadsWaiting = driveUploads,
                                lastSyncedAtMillis = catchUpCursor.get(userId),
                                discardedCount = discarded.get(userId),
                            )
                        }
                    }
                }.combine(clockOffset.offsetMillis) { state, offset -> state.copy(clockOffsetMillis = offset) }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SyncStatusUiState())

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
