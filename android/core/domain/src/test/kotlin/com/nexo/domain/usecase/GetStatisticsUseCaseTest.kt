package com.nexo.domain.usecase

import com.nexo.domain.model.Book
import com.nexo.domain.model.DailyReadingActivity
import com.nexo.domain.model.ReadingDay
import com.nexo.domain.model.Statistics
import com.nexo.domain.repository.HomeRepository
import com.nexo.domain.repository.ReadingStatsData
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.streak.StreakStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Tests for [GetStatisticsUseCase]:
 * - refresh trigger re-aggregation (R5)
 * - injected daily goal (REQ-daily-reading-goal-3, SCEN-3)
 * - user scoping via setUserId (REQ-reading-sessions-sync-6)
 * - today-anchored streak (REQ-streak-widget-3, SCEN-streak-1/2/3)
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GetStatisticsUseCaseTest {
    private val zoneId: ZoneId = ZoneId.of("UTC")
    private val todayStart: Long = ReadingDay.todayStartMillis(zoneId)

    private fun daysAgo(days: Long): Long = todayStart - TimeUnit.DAYS.toMillis(days)

    @Test
    fun refreshTrigger_picksUpNewDailyActivityOnRefresh() =
        runBlocking {
            val statsRepo =
                FakeReadingStatsRepository().apply {
                    dailyActivity = listOf(DailyReadingActivity(dateEpochMillis = todayStart, minutesRead = 5))
                }
            val useCase = GetStatisticsUseCase(statsRepo, FakeHomeRepository(), zoneId = zoneId)

            val first = useCase().first()
            val firstToday = first.weeklyActivity.find { it.dateEpochMillis == todayStart }
            assertEquals(5L, firstToday?.minutesRead?.toLong() ?: -1L)

            // Mutate the underlying "table" — without refresh(), the use case flow
            // does not re-aggregate (the getDailyActivity() call only fires when
            // the refreshTrigger emits, which happens on refresh()).
            statsRepo.dailyActivity = listOf(DailyReadingActivity(dateEpochMillis = todayStart, minutesRead = 99))
            useCase.refresh()
            val second = useCase().first()
            val secondToday = second.weeklyActivity.find { it.dateEpochMillis == todayStart }
            assertEquals(99L, secondToday?.minutesRead?.toLong() ?: -1L)
        }

    @Test
    fun weeklyActivity_coversSevenDays_evenWhenNoData() =
        runBlocking {
            val useCase = GetStatisticsUseCase(FakeReadingStatsRepository(), FakeHomeRepository(), zoneId = zoneId)
            val stats = useCase().first()
            assertEquals(7, stats.weeklyActivity.size)
            // Each day's minutes should default to 0 when no data is present
            assertEquals(0, stats.weeklyActivity.sumOf { it.minutesRead })
        }

    // ── Daily goal (REQ-daily-reading-goal-3, SCEN-daily-reading-goal-3) ──

    @Test
    fun goalProgress_usesInjectedGoalProvider_notHardcoded30() =
        runBlocking {
            val statsRepo =
                FakeReadingStatsRepository().apply {
                    dailyActivity = listOf(DailyReadingActivity(dateEpochMillis = todayStart, minutesRead = 22))
                }
            val useCase =
                GetStatisticsUseCase(
                    statsRepo,
                    FakeHomeRepository(),
                    dailyGoalProvider = { 45 },
                    zoneId = zoneId,
                )

            val stats = useCase().first()

            assertEquals(
                22L,
                stats.weeklyActivity
                    .find { it.dateEpochMillis == todayStart }
                    ?.minutesRead
                    ?.toLong(),
            )
            // 22/45 ≈ 0.4889, NOT 22/30 ≈ 0.7333
            assertEquals(22f / 45f, stats.goalProgress, 0.001f)
        }

    @Test
    fun goalProgress_isClampedToOneWhenAboveGoal() =
        runBlocking {
            val statsRepo =
                FakeReadingStatsRepository().apply {
                    dailyActivity = listOf(DailyReadingActivity(dateEpochMillis = todayStart, minutesRead = 90))
                }
            val useCase =
                GetStatisticsUseCase(
                    statsRepo,
                    FakeHomeRepository(),
                    dailyGoalProvider = { 30 },
                    zoneId = zoneId,
                )

            val stats = useCase().first()

            assertEquals(1f, stats.goalProgress, 0.001f)
        }

    @Test
    fun goalProgress_neverDividesByZero() =
        runBlocking {
            val statsRepo =
                FakeReadingStatsRepository().apply {
                    dailyActivity = listOf(DailyReadingActivity(dateEpochMillis = todayStart, minutesRead = 22))
                }
            val useCase =
                GetStatisticsUseCase(
                    statsRepo,
                    FakeHomeRepository(),
                    dailyGoalProvider = { 0 },
                    zoneId = zoneId,
                )

            val stats = useCase().first()

            assertEquals(1f, stats.goalProgress, 0.001f)
        }

    // ── User scoping (REQ-reading-sessions-sync-6, SCEN-sync-9) ──

    @Test
    fun setUserId_scopesDailyAggregationToThatUser() =
        runBlocking {
            val statsRepo =
                FakeReadingStatsRepository().apply {
                    scopedActivity["user-a"] = listOf(DailyReadingActivity(dateEpochMillis = todayStart, minutesRead = 30))
                    scopedActivity["user-b"] = listOf(DailyReadingActivity(dateEpochMillis = todayStart, minutesRead = 7))
                }
            val useCase = GetStatisticsUseCase(statsRepo, FakeHomeRepository(), zoneId = zoneId)

            useCase.setUserId("user-a")
            val statsA: Statistics = useCase().first()
            assertEquals(
                30L,
                statsA.weeklyActivity
                    .find { it.dateEpochMillis == todayStart }
                    ?.minutesRead
                    ?.toLong(),
            )

            useCase.setUserId("user-b")
            val statsB: Statistics = useCase().first()
            assertEquals(
                7L,
                statsB.weeklyActivity
                    .find { it.dateEpochMillis == todayStart }
                    ?.minutesRead
                    ?.toLong(),
            )
        }

    @Test
    fun setUserId_nullFallsBackToLegacyRows() =
        runBlocking {
            val statsRepo =
                FakeReadingStatsRepository().apply {
                    scopedActivity[null] = listOf(DailyReadingActivity(dateEpochMillis = todayStart, minutesRead = 3))
                }
            val useCase = GetStatisticsUseCase(statsRepo, FakeHomeRepository(), zoneId = zoneId)

            useCase.setUserId(null)
            val stats = useCase().first()

            assertEquals(
                3L,
                stats.weeklyActivity
                    .find { it.dateEpochMillis == todayStart }
                    ?.minutesRead
                    ?.toLong(),
            )
        }

    // ── Streak: account rule, packages/streak-fixtures/CONTRACT.md ──

    private fun streakUseCase(
        activity: List<DailyReadingActivity>,
        goal: Int = 10,
    ) = GetStatisticsUseCase(
        FakeReadingStatsRepository().apply { dailyActivity = activity },
        FakeHomeRepository(),
        dailyGoalProvider = { goal },
        zoneId = zoneId,
    )

    @Test
    fun streak_fiveConsecutiveDaysIncludingToday_isFiveAndDone() =
        runBlocking {
            val activity = (0L..4L).map { DailyReadingActivity(dateEpochMillis = daysAgo(it), minutesRead = 10) }

            val stats = streakUseCase(activity).invoke().first()

            assertEquals(5, stats.currentStreak)
            assertEquals(StreakStatus.DONE_TODAY, stats.streak.status)
        }

    @Test
    fun streak_notReadYetToday_keepsTheRunThroughYesterdayAtRisk() =
        runBlocking {
            val activity =
                listOf(
                    DailyReadingActivity(dateEpochMillis = daysAgo(1), minutesRead = 10),
                    DailyReadingActivity(dateEpochMillis = daysAgo(2), minutesRead = 10),
                )

            val stats = streakUseCase(activity).invoke().first()

            assertEquals(2, stats.currentStreak)
            assertEquals(StreakStatus.AT_RISK, stats.streak.status)
        }

    @Test
    fun streak_gapThenToday_isOne() =
        runBlocking {
            // 3-day run, a missed day, then reading today → 1.
            val activity =
                listOf(
                    DailyReadingActivity(dateEpochMillis = todayStart, minutesRead = 10),
                    DailyReadingActivity(dateEpochMillis = daysAgo(2), minutesRead = 10),
                    DailyReadingActivity(dateEpochMillis = daysAgo(3), minutesRead = 10),
                    DailyReadingActivity(dateEpochMillis = daysAgo(4), minutesRead = 10),
                )

            val stats = streakUseCase(activity).invoke().first()

            assertEquals(1, stats.currentStreak)
            assertEquals(3, stats.streak.best)
        }

    @Test
    fun streak_daysBelowTheGoalDoNotCount() =
        runBlocking {
            val activity = (0L..2L).map { DailyReadingActivity(dateEpochMillis = daysAgo(it), minutesRead = 9) }

            val stats = streakUseCase(activity, goal = 10).invoke().first()

            assertEquals(0, stats.currentStreak)
            assertEquals(StreakStatus.NONE, stats.streak.status)
            assertEquals(1, stats.streak.minutesLeftToday)
        }

    @Test
    fun streak_noActivity_isZero() =
        runBlocking {
            val useCase = GetStatisticsUseCase(FakeReadingStatsRepository(), FakeHomeRepository(), zoneId = zoneId)
            val stats = useCase().first()
            assertEquals(0, stats.currentStreak)
        }

    // ── Favorite genres ──

    @Test
    fun favoriteGenres_readsGenreFieldNotHtmlDescription() =
        runBlocking {
            val homeRepo =
                FakeHomeRepository().apply {
                    books =
                        listOf(
                            bookWith(
                                id = "1",
                                description = "<p class=\"description\">Subtitulado: Una historia personal</p>",
                                genre = null,
                            ),
                            bookWith(
                                id = "2",
                                description = "<p>Long HTML synopsis that must never appear as a genre</p>",
                                genre = "Psicología, Ensayo",
                            ),
                            bookWith(
                                id = "3",
                                genre = "ensayo, Ciencia",
                            ),
                        )
                }
            val useCase = GetStatisticsUseCase(FakeReadingStatsRepository(), homeRepo, zoneId = zoneId)

            val stats = useCase().first()

            assertEquals(listOf("Ensayo", "Psicología", "Ciencia"), stats.favoriteGenres)
        }

    @Test
    fun favoriteGenres_stripsHtmlAndIgnoresOversizedEntries() =
        runBlocking {
            val homeRepo =
                FakeHomeRepository().apply {
                    books =
                        listOf(
                            bookWith(
                                id = "1",
                                genre = "<b>Ficción</b>, Este texto es demasiado largo para ser un género literario real y debe descartarse",
                            ),
                        )
                }
            val useCase = GetStatisticsUseCase(FakeReadingStatsRepository(), homeRepo, zoneId = zoneId)

            val stats = useCase().first()

            assertEquals(listOf("Ficción"), stats.favoriteGenres)
        }

    private fun bookWith(
        id: String,
        description: String? = null,
        genre: String? = null,
    ): Book =
        Book(
            id = id,
            title = "Book $id",
            author = "Author",
            coverPath = null,
            filePath = "/tmp/$id.epub",
            format = "EPUB",
            description = description,
            genre = genre,
            updatedAtEpochMillis = 0L,
        )

    private class FakeReadingStatsRepository : ReadingStatsRepository {
        var dailyActivity: List<DailyReadingActivity> = emptyList()
        val scopedActivity = mutableMapOf<String?, List<DailyReadingActivity>>()
        private val stats = MutableStateFlow<ReadingStatsData?>(null)
        private val total = MutableStateFlow(0L)
        private val allStats = MutableStateFlow<List<ReadingStatsData>>(emptyList())

        override fun observeStats(
            bookId: String,
            userId: String,
        ): Flow<ReadingStatsData?> = stats

        override fun observeTotalTime(userId: String): Flow<Long> = total

        override fun observeBookStats(userId: String): Flow<List<ReadingStatsData>> = allStats

        override suspend fun getDailyActivity(userId: String?): List<DailyReadingActivity> = scopedActivity[userId] ?: dailyActivity

        override suspend fun updateReadingTime(
            bookId: String,
            userId: String,
            additionalMinutes: Long,
        ) = Unit

        override suspend fun deleteStats(
            bookId: String,
            userId: String,
        ) = Unit
    }

    private class FakeHomeRepository : HomeRepository {
        var books: List<Book> = emptyList()

        override fun observeBooks(userId: String): Flow<List<Book>> = MutableStateFlow(books)

        override fun observeRecentBooks(
            userId: String,
            limit: Int,
        ): Flow<List<Book>> = MutableStateFlow(emptyList())

        override fun observeCurrentBooks(userId: String): Flow<List<Book>> = MutableStateFlow(emptyList())

        override fun observeDailyStats(
            userId: String?,
            goalMinutes: Int,
        ): Flow<com.nexo.domain.model.ReadingStats> =
            MutableStateFlow(
                com.nexo.domain.model
                    .ReadingStats(0, 0, 0f),
            )

        override suspend fun deleteBook(
            bookId: String,
            userId: String,
        ): Result<Unit> = Result.success(Unit)
    }
}
