package com.nexo.presentation.notification

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nexo.BuildConfig
import com.nexo.domain.notification.Category
import com.nexo.domain.notification.Interruption
import com.nexo.domain.notification.NotificationRouteTarget
import com.nexo.domain.notification.NotificationSource
import com.nexo.domain.notification.NotificationStore
import com.nexo.domain.notification.NotificationTarget
import com.nexo.domain.notification.NotifyDraft
import com.nexo.domain.notification.Severity
import com.nexo.domain.update.CheckForUpdatesUseCase
import com.nexo.domain.update.UpdateCandidate
import com.nexo.domain.update.UpdateCheckOutcome
import com.nexo.domain.update.UpdateSettingsStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

/** i18n key of the "NEXO x.y.z is available" notification. */
const val UPDATE_AVAILABLE_KEY = "notifications.update.available"

/**
 * The update notification for a new version: once per version (the dedup key),
 * delivered by the OS when the app is in the background, and a tap opens the
 * update sheet (see [UpdatePromptRequests]).
 */
fun updateAvailableDraft(candidate: UpdateCandidate): NotifyDraft =
    NotifyDraft(
        source = NotificationSource.UPDATE,
        severity = Severity.INFO,
        i18nKey = UPDATE_AVAILABLE_KEY,
        i18nParams = mapOf("p1" to candidate.version),
        target = NotificationTarget.Route(NotificationRouteTarget.HOME),
        dedupKey = "update-available:${candidate.version}",
        category = Category.SYSTEM,
        interruption = Interruption.SYSTEM,
    )

/**
 * Looks for a new version once a day, so a reader who keeps NEXO in the
 * background still hears about it. "Remind me later" keeps a version quiet for
 * a week, as for the launch check.
 */
@HiltWorker
class UpdateCheckWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val checkForUpdates: CheckForUpdatesUseCase,
        private val notificationStore: NotificationStore,
        private val settings: UpdateSettingsStore,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            if (!settings.autoCheckEnabled) return Result.success()
            val outcome = checkForUpdates.check(manual = false, installedVersionCode = BuildConfig.VERSION_CODE)
            if (outcome is UpdateCheckOutcome.Available) notificationStore.emit(updateAvailableDraft(outcome.candidate))
            return Result.success()
        }
    }

/** Keeps the daily update check queued; a build with no feed checks nothing. */
class UpdateCheckScheduler(
    private val context: Context,
) {
    fun schedule(feedConfigured: Boolean) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        if (!feedConfigured) {
            workManager.cancelUniqueWork(WORK_NAME)
            return
        }
        val request =
            PeriodicWorkRequestBuilder<UpdateCheckWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                // The launch check already covers this session.
                .setInitialDelay(INITIAL_DELAY_HOURS, TimeUnit.HOURS)
                .build()
        workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    companion object {
        const val WORK_NAME = "update-check"
        private const val INITIAL_DELAY_HOURS = 6L
    }
}

/**
 * A tap on an update notification, waiting for the navigation host to open the
 * update sheet. The activity sets it, the host consumes it.
 */
object UpdatePromptRequests {
    /** Extra put on every OS notification's intent: the [NotificationSource] name. */
    const val EXTRA_NOTIFICATION_SOURCE = "nexo.notification.source"

    private val mutablePending = MutableStateFlow(false)
    val pending: StateFlow<Boolean> = mutablePending.asStateFlow()

    fun request() {
        mutablePending.value = true
    }

    fun consume() {
        mutablePending.value = false
    }
}

/** A tap on the download notification, waiting for the navigation host to open the updates screen. */
object UpdatesScreenRequests {
    private val mutablePending = MutableStateFlow(false)
    val pending: StateFlow<Boolean> = mutablePending.asStateFlow()

    fun request() {
        mutablePending.value = true
    }

    fun consume() {
        mutablePending.value = false
    }
}
