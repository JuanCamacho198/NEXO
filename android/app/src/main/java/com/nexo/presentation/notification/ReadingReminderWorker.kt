package com.nexo.presentation.notification

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import com.nexo.data.session.NotificationPreferencesStore
import com.nexo.data.session.SessionManager
import com.nexo.domain.model.ReadingDay
import com.nexo.domain.notification.NotificationStore
import com.nexo.domain.notification.isReminderWindowOpen
import com.nexo.domain.notification.parseReminderTime
import com.nexo.domain.notification.readingReminderFor
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.streak.ReadingStreakRule
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The daily reading reminder: at the reader's chosen time, if today has not
 * reached the goal yet, posts one notification (naming the streak when there is
 * one worth keeping) through the notification store, so the reminders switch
 * and quiet hours apply. Always queues the next day's run.
 *
 * WorkManager can start it in a cold process where no screen has published the
 * account yet, so the account is recovered from the persisted session.
 */
@HiltWorker
class ReadingReminderWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted params: WorkerParameters,
        private val activeUser: ActiveUserProvider,
        private val sessionManager: SessionManager,
        private val statsRepository: ReadingStatsRepository,
        private val dailyGoalProvider: @JvmSuppressWildcards () -> Int,
        private val preferencesStore: NotificationPreferencesStore,
        private val notificationStore: NotificationStore,
        private val scheduler: ReadingReminderScheduler,
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            try {
                remindIfDue()
            } finally {
                scheduler.schedule(preferencesStore.load().reminderTime, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }
            return Result.success()
        }

        private suspend fun remindIfDue() {
            val userId =
                activeUser.currentUserId()
                    ?: sessionManager
                        .getCurrentSession()
                        .getOrNull()
                        ?.userId
                        ?.also(activeUser::set)
                    ?: return
            val preferences = preferencesStore.load()
            if (!preferences.nudge) return
            val time = parseReminderTime(preferences.reminderTime) ?: return
            val zone = ZoneId.systemDefault()
            if (!isReminderWindowOpen(time, ZonedDateTime.now(zone).toLocalTime())) return
            val today = ReadingDay.readingDay(Instant.now(), zone)
            val streak =
                ReadingStreakRule.fromDailyActivity(
                    dailyActivity = statsRepository.getDailyActivity(userId),
                    goalMinutes = dailyGoalProvider(),
                    today = today,
                )
            readingReminderFor(streak, today)?.let { notificationStore.emit(it) }
        }
    }
