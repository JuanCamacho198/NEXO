package com.nexo.domain.streak

import com.nexo.domain.model.DailyReadingActivity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Where the reader stands today. */
enum class StreakStatus {
    /** No live run: nothing counted yesterday or today. */
    NONE,

    /** The run ends yesterday and today has not reached the goal yet; it dies at midnight. */
    AT_RISK,

    /** Today already reached the goal. */
    DONE_TODAY,
}

/**
 * The account's reading streak as of one day.
 *
 * @property days Consecutive counting days in the live run (0 when [status] is NONE).
 * @property best Longest run of counting days in the history that was available.
 * @property todayMinutes Minutes read today across every device of the account.
 * @property goalMinutes The daily goal a day had to reach to count.
 * @property recentDays Whether each of the last [RECENT_DAYS] days counted, oldest first, today last.
 */
data class ReadingStreak(
    val days: Int,
    val status: StreakStatus,
    val best: Int,
    val todayMinutes: Int,
    val goalMinutes: Int,
    val recentDays: List<Boolean> = List(RECENT_DAYS) { false },
) {
    /** Minutes still missing for today to count; 0 once it does. */
    val minutesLeftToday: Int get() = (goalMinutes - todayMinutes).coerceAtLeast(0)

    companion object {
        const val RECENT_DAYS = 7
        val NONE = ReadingStreak(days = 0, status = StreakStatus.NONE, best = 0, todayMinutes = 0, goalMinutes = 0)
    }
}

/**
 * The account streak rule shared with desktop; see
 * `packages/streak-fixtures/CONTRACT.md`. Both clients run the same fixture.
 */
object ReadingStreakRule {
    /**
     * [compute] over stored daily activity, whose keys are canonical reading-day
     * keys (00:00 UTC of the local day). Every caller that holds daily activity
     * goes through here, so the screens and the reminder count the same way.
     */
    fun fromDailyActivity(
        dailyActivity: List<DailyReadingActivity>,
        goalMinutes: Int,
        today: LocalDate,
    ): ReadingStreak =
        compute(
            minutesByDay =
                dailyActivity
                    .groupBy { Instant.ofEpochMilli(it.dateEpochMillis).atZone(ZoneOffset.UTC).toLocalDate() }
                    .mapValues { (_, days) -> days.sumOf { it.minutesRead } },
            goalMinutes = goalMinutes,
            today = today,
        )

    /**
     * @param minutesByDay Minutes read per reading day, already summed over every
     *   device of the account.
     * @param goalMinutes Daily goal; zero or less counts any reading.
     * @param today The viewer's current reading day.
     */
    fun compute(
        minutesByDay: Map<LocalDate, Int>,
        goalMinutes: Int,
        today: LocalDate,
    ): ReadingStreak {
        val threshold = goalMinutes.coerceAtLeast(1)
        val counting =
            minutesByDay
                .filter { (day, minutes) -> !day.isAfter(today) && minutes >= threshold }
                .keys
        val todayCounts = today in counting
        val runEnd = if (todayCounts) today else today.minusDays(1)
        val days = runEndingAt(runEnd, counting)
        val status =
            when {
                todayCounts -> StreakStatus.DONE_TODAY
                days > 0 -> StreakStatus.AT_RISK
                else -> StreakStatus.NONE
            }
        return ReadingStreak(
            days = days,
            status = status,
            best = maxOf(days, longestRun(counting)),
            todayMinutes = minutesByDay[today] ?: 0,
            goalMinutes = goalMinutes.coerceAtLeast(0),
            recentDays = (ReadingStreak.RECENT_DAYS - 1 downTo 0).map { today.minusDays(it.toLong()) in counting },
        )
    }

    private fun runEndingAt(
        end: LocalDate,
        counting: Set<LocalDate>,
    ): Int {
        var cursor = end
        var days = 0
        while (cursor in counting) {
            days++
            cursor = cursor.minusDays(1)
        }
        return days
    }

    private fun longestRun(counting: Set<LocalDate>): Int =
        counting
            .filter { it.minusDays(1) !in counting }
            .maxOfOrNull { start ->
                var cursor = start
                var length = 0
                while (cursor in counting) {
                    length++
                    cursor = cursor.plusDays(1)
                }
                length
            } ?: 0
}
