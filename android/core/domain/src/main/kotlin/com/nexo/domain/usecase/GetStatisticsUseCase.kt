package com.nexo.domain.usecase

import com.nexo.domain.model.DailyReadingActivity
import com.nexo.domain.model.ReadingDay
import com.nexo.domain.model.Statistics
import com.nexo.domain.repository.HomeRepository
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.streak.ReadingStreak
import com.nexo.domain.streak.ReadingStreakRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GetStatisticsUseCase(
    private val readingStatsRepository: ReadingStatsRepository,
    private val homeRepository: HomeRepository,
    private val dailyGoalProvider: () -> Int = { 30 },
    /**
     * Explicit zone for the reading-day contract. Required: production passes
     * it at the DI composition root, tests pass a fixed zone.
     */
    private val zoneId: ZoneId,
) {
    private val refreshTrigger = MutableStateFlow(Unit)

    /**
     * Active user scope for daily aggregation (REQ-reading-sessions-sync-6).
     * `null` means "legacy rows only" (userId = ''); set from the NavHost
     * session effect via [setUserId].
     */
    private val userFilter = MutableStateFlow<String?>(null)

    fun refresh() {
        refreshTrigger.value = Unit
    }

    fun setUserId(userId: String?) {
        userFilter.value = userId
    }

    operator fun invoke(): Flow<Statistics> =
        combine(
            userFilter.flatMapLatest { userId ->
                readingStatsRepository.observeTotalTime(userId.orEmpty())
            },
            userFilter.flatMapLatest { userId ->
                readingStatsRepository.observeBookStats(userId.orEmpty())
            },
            refreshTrigger
                .combine(userFilter) { _, userId -> userId }
                .flatMapLatest { userId ->
                    combine(
                        flow { emit(readingStatsRepository.getDailyActivity(userId)) },
                        homeRepository.observeDailyStats(userId, dailyGoalProvider()),
                    ) { dailyActivity, todayStats -> dailyActivity to todayStats }
                },
            userFilter.flatMapLatest { userId ->
                homeRepository.observeBooks(userId.orEmpty())
            },
        ) { totalMinutes, bookStats, daily, books ->
            val dailyActivity = daily.first
            val todayStats = daily.second
            val todayStart = getTodayStartMillis()
            val todayMinutes =
                dailyActivity
                    .filter { it.dateEpochMillis == todayStart }
                    .sumOf { it.minutesRead }
                    .toLong()

            val streak = accountStreak(dailyActivity)
            Statistics(
                totalMinutesRead = totalMinutes,
                currentStreak = streak.days,
                streak = streak,
                booksRead = bookStats.count { it.totalMinutesRead >= BOOKS_READ_MINUTES },
                weeklyActivity = lastSevenDaysActivity(dailyActivity, todayStart),
                goalProgress =
                    (todayMinutes.toFloat() / dailyGoalProvider().coerceAtLeast(1))
                        .coerceIn(0f, 1f),
                favoriteGenres = extractFavoriteGenres(books),
                minutesReadToday = todayStats.minutesRead,
                sessionsToday = todayStats.sessionCount,
            )
        }

    /**
     * The account streak (see `packages/streak-fixtures/CONTRACT.md`): a day counts
     * when its minutes reach the daily goal, and a run that ends yesterday is still
     * alive today. [dailyActivity] is keyed by the canonical reading-day key.
     */
    private fun accountStreak(dailyActivity: List<DailyReadingActivity>): ReadingStreak =
        ReadingStreakRule.fromDailyActivity(
            dailyActivity = dailyActivity,
            goalMinutes = dailyGoalProvider(),
            today = ReadingDay.readingDay(Instant.now(), zoneId),
        )

    private fun lastSevenDaysActivity(
        dailyActivity: List<DailyReadingActivity>,
        todayStart: Long,
    ): List<DailyReadingActivity> {
        val activityByDate = dailyActivity.associateBy { it.dateEpochMillis }
        val days = mutableListOf<DailyReadingActivity>()
        repeat(7) { offset ->
            val date = todayStart - TimeUnit.DAYS.toMillis((6 - offset).toLong())
            days.add(activityByDate[date] ?: DailyReadingActivity(dateEpochMillis = date, minutesRead = 0))
        }
        return days
    }

    private fun extractFavoriteGenres(books: List<com.nexo.domain.model.Book>): List<String> {
        val counts = linkedMapOf<String, Pair<String, Int>>()
        books.forEach { book ->
            val rawGenre = book.genre ?: return@forEach
            rawGenre
                .split(',', ';')
                .asSequence()
                .map { token ->
                    token
                        .replace(HTML_TAG_REGEX, " ")
                        .replace(WHITESPACE_REGEX, " ")
                        .trim()
                }.filter { it.isNotEmpty() && it.length <= MAX_GENRE_LENGTH }
                .forEach { cleaned ->
                    val key = cleaned.lowercase()
                    val existing = counts[key]
                    counts[key] =
                        if (existing == null) {
                            cleaned to 1
                        } else {
                            existing.first to (existing.second + 1)
                        }
                }
        }
        return counts.values
            .sortedByDescending { it.second }
            .map { it.first }
            .take(MAX_FAVORITE_GENRES)
    }

    private fun getTodayStartMillis(): Long = ReadingDay.todayStartMillis(zoneId)

    companion object {
        private const val BOOKS_READ_MINUTES = 300L
        private const val MAX_FAVORITE_GENRES = 5
        private const val MAX_GENRE_LENGTH = 40
        private val HTML_TAG_REGEX = Regex("<[^>]*>")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
