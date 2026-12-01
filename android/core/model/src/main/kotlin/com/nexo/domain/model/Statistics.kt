package com.nexo.domain.model

import com.nexo.domain.streak.ReadingStreak

/**
 * Reading activity for a single day.
 */
data class DailyReadingActivity(
    val dateEpochMillis: Long,
    val minutesRead: Int,
)

/**
 * Aggregated reading statistics for the user.
 *
 * [minutesReadToday] and [sessionsToday] describe the current reading day
 * only; the session count comes from the repository's daily-session query so
 * it means exactly what Home used to show before the summary moved here.
 */
data class Statistics(
    val totalMinutesRead: Long = 0L,
    val currentStreak: Int = 0,
    /** The account streak behind [currentStreak]: its status, best run and today's minutes. */
    val streak: ReadingStreak = ReadingStreak.NONE,
    val booksRead: Int = 0,
    val weeklyActivity: List<DailyReadingActivity> = emptyList(),
    val goalProgress: Float = 0f,
    val favoriteGenres: List<String> = emptyList(),
    val minutesReadToday: Int = 0,
    val sessionsToday: Int = 0,
)
