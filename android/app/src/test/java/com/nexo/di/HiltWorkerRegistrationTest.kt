package com.nexo.di

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `@HiltWorker` classes live in `:core:data`, and HiltWorkerFactory only knows a
 * worker when its generated `*_HiltModule` reaches the app's component. That happens
 * through a `hilt_aggregated_deps` entry, which only Dagger's Hilt processor writes.
 *
 * `:core:data` once ran the androidx Hilt processor alone: the modules compiled, none
 * was installed, and WorkManager fell back to reflection, so every outbox drain died
 * with "Could not instantiate OutboxDrainWorker" (seen on the emulator on every page
 * change). Losing the entry again fails here instead of silently on device.
 */
class HiltWorkerRegistrationTest {
    @Test
    fun workerModules_arePublishedToTheAppComponent() {
        val missing =
            listOf("OutboxDrainWorker", "RetentionPruneWorker").filter { worker ->
                val entry = "hilt_aggregated_deps._com_nexo_data_remote_work_${worker}_HiltModule"
                runCatching { Class.forName(entry) }.isFailure
            }
        assertTrue("No hilt_aggregated_deps entry for: $missing", missing.isEmpty())
    }
}
