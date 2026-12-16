package com.nexo.presentation.notification

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.nexo.domain.notification.NotificationPreferences
import com.nexo.domain.notification.delayUntilNextReminder
import com.nexo.domain.notification.parseReminderTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Keeps exactly one reading-reminder run queued, at the next occurrence of the
 * reader's reminder time. A one-time run that reschedules itself, rather than a
 * periodic one, so the reminder lands on the chosen minute instead of drifting.
 */
class ReadingReminderScheduler(
    private val context: Context,
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
) {
    /**
     * Queues the next run at [reminderTime] (`HH:MM`); a malformed time falls back
     * to the default.
     *
     * @param policy REPLACE when the time changed; KEEP at app start, so an
     *   already queued run at the reader's own time survives; APPEND_OR_REPLACE
     *   from the running reminder itself, which REPLACE would cancel.
     */
    fun schedule(
        reminderTime: String,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
    ) {
        val time =
            parseReminderTime(reminderTime)
                ?: parseReminderTime(NotificationPreferences.DEFAULT_REMINDER_TIME)
                ?: return
        val delay = delayUntilNextReminder(time, now())
        val request =
            OneTimeWorkRequestBuilder<ReadingReminderWorker>()
                .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
                .build()
        WorkManager
            .getInstance(context.applicationContext)
            .enqueueUniqueWork(WORK_NAME, policy, request)
    }

    companion object {
        const val WORK_NAME = "reading-reminder"
    }
}
