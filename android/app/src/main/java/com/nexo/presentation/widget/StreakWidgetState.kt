package com.nexo.presentation.widget

import java.time.LocalDateTime
import java.time.LocalTime

/** Which mascot drawing the widget shows. */
enum class MascotMood { NEUTRAL, HAPPY, SAD, SURPRISED, SLEEPY }

/** What the widget's headline says; the UI turns it into a localized string. */
sealed interface StreakMessage {
    data class StreakKept(
        val days: Int,
    ) : StreakMessage

    data class MinutesLeft(
        val minutes: Int,
    ) : StreakMessage

    data object AtRisk : StreakMessage

    data object StartToday : StreakMessage
}

data class StreakWidgetState(
    val mood: MascotMood,
    val message: StreakMessage,
)

/** The evening hour from which an unfinished day puts a live streak at risk. */
val STREAK_AT_RISK_FROM: LocalTime = LocalTime.of(20, 0)

/** Before this hour the mascot is still asleep. */
val MASCOT_WAKES_AT: LocalTime = LocalTime.of(9, 0)

/** Just after midnight, when yesterday's streak has been settled. */
val AFTER_MIDNIGHT: LocalTime = LocalTime.of(0, 1)

/**
 * How the widget reacts to the reader's day.
 *
 * @param goalMinutes the daily goal, or `null` when the account has not set one.
 * @param time the reader's local wall-clock time.
 */
fun streakWidgetState(
    streakDays: Int,
    minutesToday: Int,
    goalMinutes: Int?,
    time: LocalTime,
): StreakWidgetState {
    val goal = goalMinutes?.takeIf { it > 0 } ?: return StreakWidgetState(MascotMood.NEUTRAL, StreakMessage.StartToday)
    return when {
        minutesToday >= goal -> StreakWidgetState(MascotMood.HAPPY, StreakMessage.StreakKept(streakDays))
        streakDays <= 0 -> StreakWidgetState(MascotMood.NEUTRAL, StreakMessage.StartToday)
        time >= STREAK_AT_RISK_FROM -> {
            // Some reading already done today reads as "so close!", none as sad.
            val mood = if (minutesToday > 0) MascotMood.SURPRISED else MascotMood.SAD
            StreakWidgetState(mood, StreakMessage.AtRisk)
        }
        else -> {
            val mood = if (time < MASCOT_WAKES_AT) MascotMood.SLEEPY else MascotMood.NEUTRAL
            StreakWidgetState(mood, StreakMessage.MinutesLeft(goal - minutesToday))
        }
    }
}

/**
 * The next moment the widget must redraw on its own: the times where
 * [streakWidgetState] can change without the reader doing anything.
 */
fun nextWidgetRefresh(now: LocalDateTime): LocalDateTime {
    val today = now.toLocalDate()
    return listOf(AFTER_MIDNIGHT, MASCOT_WAKES_AT, STREAK_AT_RISK_FROM)
        .map { today.atTime(it) }
        .firstOrNull { it.isAfter(now) }
        ?: today.plusDays(1).atTime(AFTER_MIDNIGHT)
}
