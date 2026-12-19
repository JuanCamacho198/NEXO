package com.nexo.presentation.feature.streak

import com.nexo.domain.streak.StreakStatus
import java.time.LocalDate

/** Share of today's goal already read, 0..1. With no goal, any reading fills it. */
internal fun ringFraction(
    todayMinutes: Int,
    goalMinutes: Int,
): Float =
    if (goalMinutes <= 0) {
        if (todayMinutes > 0) 1f else 0f
    } else {
        (todayMinutes.toFloat() / goalMinutes).coerceIn(0f, 1f)
    }

/** For each day, whether a streak bar joins it to the next day. */
internal fun connectsToNext(recentDays: List<Boolean>): List<Boolean> =
    recentDays.mapIndexed { index, met -> met && recentDays.getOrNull(index + 1) == true }

internal fun shouldCelebrate(
    status: StreakStatus,
    lastCelebratedDay: String?,
    today: LocalDate,
): Boolean = status == StreakStatus.DONE_TODAY && lastCelebratedDay != today.toString()

internal fun shouldStartCelebration(
    eligible: Boolean,
    alreadyStarted: Boolean,
): Boolean = eligible && !alreadyStarted

internal fun showsGoalInProgress(goalMinutes: Int): Boolean = goalMinutes > 0
