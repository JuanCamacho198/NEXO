package com.nexo.presentation.widget

import android.content.Context
import android.graphics.Bitmap
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.nexo.BuildConfig
import com.nexo.data.session.ReadingGoalPreferences
import com.nexo.data.session.SessionManager
import com.nexo.domain.model.Book
import com.nexo.domain.model.ReadingDay
import com.nexo.domain.repository.HomeRepository
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.domain.streak.ReadingStreakRule
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

@EntryPoint
@InstallIn(SingletonComponent::class)
interface StreakWidgetEntryPoint {
    fun activeUser(): ActiveUserProvider

    fun sessionManager(): SessionManager

    fun statsRepository(): ReadingStatsRepository

    fun homeRepository(): HomeRepository

    fun goalPreferences(): ReadingGoalPreferences
}

data class WidgetBook(
    val id: String,
    val title: String,
    val progressPercent: Int,
    val cover: Bitmap?,
)

data class StreakWidgetSnapshot(
    val state: StreakWidgetState,
    val streakDays: Int,
    val minutesToday: Int,
    val goalMinutes: Int?,
    val book: WidgetBook?,
)

/**
 * Reads what the widget shows from the same sources as the statistics screen.
 * WorkManager and the launcher can start it in a cold process, so the account
 * is recovered from the persisted session when no screen has published it.
 */
object StreakWidgetData {
    private const val COVER_WIDTH_PX = 96
    private const val COVER_HEIGHT_PX = 144

    suspend fun load(context: Context): StreakWidgetSnapshot {
        val deps = EntryPointAccessors.fromApplication(context, StreakWidgetEntryPoint::class.java)
        val userId =
            deps.activeUser().currentUserId()
                ?: deps
                    .sessionManager()
                    .getCurrentSession()
                    .getOrNull()
                    ?.userId
                    ?.also(deps.activeUser()::set)
        val zone = ZoneId.systemDefault()
        val goal = userId?.let { deps.goalPreferences().load(it) }
        val streak =
            if (userId == null || goal == null) {
                null
            } else {
                ReadingStreakRule.fromDailyActivity(
                    dailyActivity = deps.statsRepository().getDailyActivity(userId),
                    goalMinutes = goal,
                    today = ReadingDay.readingDay(Instant.now(), zone),
                )
            }
        val inputs =
            debugInputs(context)
                ?: WidgetInputs(
                    streakDays = streak?.days ?: 0,
                    minutesToday = streak?.todayMinutes ?: 0,
                    goalMinutes = goal,
                    time = LocalTime.now(zone),
                )
        val book = userId?.let { currentBook(context, deps.homeRepository(), it) }
        return StreakWidgetSnapshot(
            state = streakWidgetState(inputs.streakDays, inputs.minutesToday, inputs.goalMinutes, inputs.time),
            streakDays = inputs.streakDays,
            minutesToday = inputs.minutesToday,
            goalMinutes = inputs.goalMinutes,
            book = book,
        )
    }

    private suspend fun currentBook(
        context: Context,
        homeRepository: HomeRepository,
        userId: String,
    ): WidgetBook? {
        val book =
            homeRepository
                .observeCurrentBooks(userId)
                .first()
                .maxByOrNull { it.progressUpdatedAtEpochMillis ?: it.updatedAtEpochMillis }
                ?: return null
        return WidgetBook(
            id = book.id,
            title = book.title,
            progressPercent = book.progressPercentage.toInt().coerceIn(0, 100),
            cover = loadCover(context, book),
        )
    }

    private suspend fun loadCover(
        context: Context,
        book: Book,
    ): Bitmap? {
        val path = book.coverPath?.takeIf { it.isNotBlank() } ?: return null
        val request =
            ImageRequest
                .Builder(context)
                .data(path)
                .size(COVER_WIDTH_PX, COVER_HEIGHT_PX)
                // RemoteViews parcels the bitmap; hardware bitmaps cannot be parcelled.
                .allowHardware(false)
                .build()
        val result = SingletonImageLoader.get(context).execute(request)
        return (result as? SuccessResult)?.image?.toBitmap()
    }

    private data class WidgetInputs(
        val streakDays: Int,
        val minutesToday: Int,
        val goalMinutes: Int?,
        val time: LocalTime,
    )

    /** Debug builds only: inputs forced by `StreakWidgetDebugReceiver` for visual checks. */
    private fun debugInputs(context: Context): WidgetInputs? {
        if (!BuildConfig.DEBUG) return null
        val prefs = context.getSharedPreferences(DEBUG_PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(DEBUG_KEY_STREAK)) return null
        return WidgetInputs(
            streakDays = prefs.getInt(DEBUG_KEY_STREAK, 0),
            minutesToday = prefs.getInt(DEBUG_KEY_MINUTES, 0),
            goalMinutes = prefs.getInt(DEBUG_KEY_GOAL, 0).takeIf { it > 0 },
            time = LocalTime.of(prefs.getInt(DEBUG_KEY_HOUR, 0), 0),
        )
    }

    const val DEBUG_PREFS = "streak_widget_debug"
    const val DEBUG_KEY_STREAK = "streak"
    const val DEBUG_KEY_MINUTES = "minutes"
    const val DEBUG_KEY_GOAL = "goal"
    const val DEBUG_KEY_HOUR = "hour"
}
