package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.remote.supabase.CatchUpCursorStore
import com.nexo.domain.session.ActiveUserProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class SyncStatusUiState(
    val pendingCount: Int = 0,
    /** End of the last complete catch-up pull, or null when this account never finished one here. */
    val lastSyncedAtMillis: Long? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SyncStatusViewModel
    @Inject
    constructor(
        activeUser: ActiveUserProvider,
        outboxDao: SyncOutboxDao,
        catchUpCursor: CatchUpCursorStore,
    ) : ViewModel() {
        val uiState: StateFlow<SyncStatusUiState> =
            activeUser.userId
                .flatMapLatest { userId ->
                    if (userId.isNullOrBlank()) {
                        flowOf(SyncStatusUiState())
                    } else {
                        // The cursor is re-read on every outbox change: a sync pass
                        // that drains the outbox is also when the pull marker moves.
                        outboxDao.observePendingCount(userId).map { pending ->
                            SyncStatusUiState(
                                pendingCount = pending,
                                lastSyncedAtMillis = catchUpCursor.get(userId),
                            )
                        }
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SyncStatusUiState())

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
