package com.nexo.domain.notification

import com.nexo.domain.streak.ReadingStreak
import com.nexo.domain.streak.StreakStatus
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** i18n key of the plain daily reminder: "read N min today to reach your goal". */
const val READING_REMINDER_DAILY_KEY = "notifications.reminder.daily"

/** i18n key of the streak reminder: "your N-day streak ends at midnight". */
const val READING_REMINDER_STREAK_KEY = "notifications.reminder.streak"

/** A live run this long or longer is worth naming in the reminder. */
private const val STREAK_WORTH_NAMING = 2

/**
 * The day's single reading reminder, or null when today needs none.
 *
 * One reminder a day at most: a reader with a live streak of two days or more
 * is told the streak ends at midnight, everyone else gets the plain goal
 * reminder, and both share one dedup key per day so the notification policy
 * can never deliver both. A day already done needs nothing.
 */
fun readingReminderFor(
    streak: ReadingStreak,
    today: LocalDate,
): NotifyDraft? {
    if (streak.status == StreakStatus.DONE_TODAY) return null
    val minutesLeft = streak.minutesLeftToday.coerceAtLeast(1).toString()
    val namesStreak = streak.status == StreakStatus.AT_RISK && streak.days >= STREAK_WORTH_NAMING
    return NotifyDraft(
        source = if (namesStreak) NotificationSource.STREAK else NotificationSource.GOAL,
        severity = if (namesStreak) Severity.WARNING else Severity.INFO,
        i18nKey = if (namesStreak) READING_REMINDER_STREAK_KEY else READING_REMINDER_DAILY_KEY,
        i18nParams = if (namesStreak) mapOf("p1" to streak.days.toString(), "p2" to minutesLeft) else mapOf("p1" to minutesLeft),
        target = NotificationTarget.Route(NotificationRouteTarget.HOME),
        dedupKey = "reading-reminder:$today",
        category = Category.NUDGE,
        interruption = Interruption.SYSTEM,
    )
}

/** `HH:MM` as a local time, or null when malformed. */
fun parseReminderTime(raw: String): LocalTime? {
    val parts = raw.split(":")
    val hour = parts.getOrNull(0)?.toIntOrNull() ?: return null
    val minute = parts.getOrNull(1)?.toIntOrNull() ?: return null
    if (parts.size != 2 || hour !in 0..23 || minute !in 0..59) return null
    return LocalTime.of(hour, minute)
}

/** Time until the next [time] strictly after [now], today or tomorrow. */
fun delayUntilNextReminder(
    time: LocalTime,
    now: ZonedDateTime,
): Duration {
    var next = now.with(time).withSecond(0).withNano(0)
    if (!next.isAfter(now)) next = next.plusDays(1)
    return Duration.between(now, next)
}

/**
 * True when a reminder may go out at [now]: from [time] until midnight. A run
 * the system delayed past midnight is dropped instead of nagging about a day
 * that already ended.
 */
fun isReminderWindowOpen(
    time: LocalTime,
    now: LocalTime,
): Boolean = !now.isBefore(time)
