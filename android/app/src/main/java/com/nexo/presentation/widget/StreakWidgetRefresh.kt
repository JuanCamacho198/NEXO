package com.nexo.presentation.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nexo.domain.notification.AppForegroundSignal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/**
 * Keeps the streak widget current without polling.
 *
 * - The reader's own changes (a finished session, a new goal) happen inside the
 *   app, and the widget is only visible once the app leaves the screen, so one
 *   redraw each time the app goes to the background covers both.
 * - The clock changes the mascot on its own at [MASCOT_WAKES_AT],
 *   [STREAK_AT_RISK_FROM] and [AFTER_MIDNIGHT]; one self-rescheduling run lands
 *   on the next of those.
 */
object StreakWidgetRefresh {
    private const val WORK_NAME = "streak-widget-refresh"

    fun install(
        context: Context,
        scope: CoroutineScope,
        foreground: AppForegroundSignal,
    ) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching {
                val placed = GlanceAppWidgetManager(appContext).getGlanceIds(StreakWidget::class.java)
                if (placed.isNotEmpty()) scheduleNext(appContext, ExistingWorkPolicy.KEEP)
            }
        }
        scope.launch {
            foreground.isForeground
                .drop(1)
                .filter { isForeground -> !isForeground }
                .collect { runCatching { StreakWidget().updateAll(appContext) } }
        }
    }

    fun scheduleNext(
        context: Context,
        policy: ExistingWorkPolicy,
        now: LocalDateTime = LocalDateTime.now(),
    ) {
        val delay = Duration.between(now, nextWidgetRefresh(now))
        val request =
            OneTimeWorkRequestBuilder<StreakWidgetRefreshWorker>()
                .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
                .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK_NAME, policy, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
    }
}

class StreakWidgetRefreshWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        try {
            StreakWidget().updateAll(applicationContext)
        } finally {
            // APPEND_OR_REPLACE: REPLACE would cancel this very run.
            StreakWidgetRefresh.scheduleNext(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
        return Result.success()
    }
}
