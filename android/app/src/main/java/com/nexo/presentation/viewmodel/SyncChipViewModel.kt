package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.remote.sync.SyncOrchestrator
import com.nexo.data.remote.sync.SyncState
import com.nexo.domain.connectivity.ConnectivityObserver
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.presentation.feature.library.SyncChipState
import com.nexo.presentation.feature.library.deriveSyncChipState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Library header connection/sync chip. The pending count is the same Room outbox
 * count Settings → Sync shows as "Waiting to send", scoped to the active account.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SyncChipViewModel
    @Inject
    constructor(
        activeUser: ActiveUserProvider,
        outboxDao: SyncOutboxDao,
        connectivity: ConnectivityObserver,
        syncOrchestrator: SyncOrchestrator,
    ) : ViewModel() {
        private val pendingCount =
            activeUser.userId.flatMapLatest { userId ->
                if (userId.isNullOrBlank()) flowOf(0) else outboxDao.observePendingDataChangeCount(userId)
            }

        val chip: StateFlow<SyncChipState?> =
            combine(
                connectivity.isOnline,
                pendingCount,
                syncOrchestrator.state.map { it is SyncState.Active },
            ) { online, pending, uploading -> deriveSyncChipState(online, pending, uploading) }
                .distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
