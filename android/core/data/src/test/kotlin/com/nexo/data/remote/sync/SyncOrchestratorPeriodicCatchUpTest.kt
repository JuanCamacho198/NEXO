package com.nexo.data.remote.sync

import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.remote.supabase.SupabaseBookCatalogSync
import com.nexo.data.remote.supabase.SupabaseProgressSync
import com.nexo.domain.notification.MutableAppForegroundSignal
import com.nexo.domain.sync.SessionGate
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SyncOrchestratorPeriodicCatchUpTest {
    private val progress = mockk<SupabaseProgressSync>(relaxed = true)

    private fun TestScope.orchestrator(foreground: MutableAppForegroundSignal): Pair<SyncOrchestratorImpl, CoroutineScope> {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val catalog = mockk<SupabaseBookCatalogSync>(relaxed = true)
        every { progress.state } returns MutableStateFlow(SupabaseProgressSync.State.Idle)
        every { catalog.state } returns MutableStateFlow(SupabaseBookCatalogSync.State.Idle)
        val gate = mockk<SessionGate>(relaxed = true)
        every { gate.sessionEvents() } returns MutableSharedFlow()
        val outbox = mockk<SyncOutboxDao>(relaxed = true)
        every { outbox.observePendingCount(any()) } returns MutableStateFlow(0)
        val drive = mockk<SyncService>(relaxed = true)
        every { drive.syncState } returns MutableStateFlow<DriveSyncState>(DriveSyncState.Idle)
        every { drive.pendingCount } returns MutableStateFlow(0)
        return SyncOrchestratorImpl(
            drive = drive,
            catalog = catalog,
            progress = progress,
            gate = gate,
            outboxDao = outbox,
            externalScope = scope,
            foreground = foreground,
            periodicCatchUpMs = 60_000L,
        ) to scope
    }

    @Test
    fun periodicCatchUp_pullsEveryMinuteWhileForeground_andStopsInBackground() =
        runTest {
            val foreground = MutableAppForegroundSignal.create()
            foreground.set(true)
            val (orchestrator, scope) = orchestrator(foreground)
            orchestrator.start("u1")
            runCurrent()
            verify(exactly = 1) { progress.requestCatchUp() }

            advanceTimeBy(60_001L)
            verify(exactly = 2) { progress.requestCatchUp() }

            foreground.set(false)
            advanceTimeBy(180_000L)
            verify(exactly = 2) { progress.requestCatchUp() }
            scope.cancel()
        }
}
