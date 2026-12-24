package com.nexo.data.repository

import com.nexo.data.local.dao.BookDao
import com.nexo.data.local.dao.ReadingProgressDao
import com.nexo.data.local.dao.ReadingSessionDao
import com.nexo.data.local.entity.legacyStatus
import com.nexo.domain.model.Book
import com.nexo.domain.model.ReadingDay
import com.nexo.domain.model.ReadingStats
import com.nexo.domain.model.ReadingStatus
import com.nexo.domain.model.isActiveReadingCandidate
import com.nexo.domain.repository.HomeRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.time.ZoneId

class HomeRepositoryImpl(
    private val bookDao: BookDao,
    private val readingProgressDao: ReadingProgressDao,
    private val readingSessionDao: ReadingSessionDao,
    /**
     * Explicit zone for the reading-day contract. Required: production passes
     * it at the DI composition root, tests pass a fixed zone.
     */
    private val zoneId: ZoneId,
) : HomeRepository {
    override fun observeBooks(userId: String): Flow<List<Book>> =
        combine(bookDao.observeAllBooks(userId), readingProgressDao.observeAll(userId)) { entities, progresses ->
            val progressById = progresses.associateBy { it.bookId }
            entities.map { entity ->
                val canonical = progressById[entity.id]
                if (canonical != null) entity.toBookWithCanonical(canonical) else entity.toBook()
            }
        }

    override fun observeRecentBooks(
        userId: String,
        limit: Int,
    ): Flow<List<Book>> =
        combine(bookDao.observeAllBooks(userId), readingProgressDao.observeAll(userId)) { entities, progresses ->
            val progressById = progresses.associateBy { it.bookId }
            entities.take(limit).map { entity ->
                val canonical = progressById[entity.id]
                if (canonical != null) entity.toBookWithCanonical(canonical) else entity.toBook()
            }
        }

    override fun observeCurrentBooks(userId: String): Flow<List<Book>> =
        combine(bookDao.observeReadingBooks(userId), readingProgressDao.observeAll(userId)) { entities, progresses ->
            val progressById = progresses.associateBy { it.bookId }
            entities
                .map { entity ->
                    val canonical = progressById[entity.id]
                    if (canonical != null) entity.toBookWithCanonical(canonical) else entity.toBook()
                }.filter { it.isActiveReadingCandidate() }
        }

    override fun observeDailyStats(
        userId: String?,
        goalMinutes: Int,
    ): Flow<ReadingStats> {
        val todayStart = getTodayStartMillis()
        return if (userId != null && userId.isNotBlank()) {
            combine(
                readingSessionDao.getTotalMinutesForDateAndUser(todayStart, userId),
                readingSessionDao.getSessionCountForDateAndUser(todayStart, userId),
            ) { minutes, sessions ->
                ReadingStats(
                    minutesRead = minutes,
                    sessionCount = sessions,
                    dailyProgressPercent = calculateProgress(minutes, goalMinutes),
                )
            }
        } else {
            // No account is active: nothing is owned by anyone, so nothing is
            // reported. The previous unscoped branch counted every account's
            // rows (and every unowned legacy row) for whoever was signed in.
            combine(
                readingSessionDao.getTotalMinutesForDateAndUser(todayStart, NO_USER),
                readingSessionDao.getSessionCountForDateAndUser(todayStart, NO_USER),
            ) { minutes, sessions ->
                ReadingStats(
                    minutesRead = minutes,
                    sessionCount = sessions,
                    dailyProgressPercent = calculateProgress(minutes, goalMinutes),
                )
            }
        }
    }

    override suspend fun deleteBook(
        bookId: String,
        userId: String,
    ): Result<Unit> =
        runCatching {
            val now = System.currentTimeMillis()
            bookDao.deleteBook(bookId, userId, now)
            readingSessionDao.deleteSessionsForBook(bookId, userId)
        }

    private fun getTodayStartMillis(): Long = ReadingDay.todayStartMillis(zoneId)

    private fun calculateProgress(
        minutesRead: Int,
        dailyGoal: Int,
    ): Float {
        // Daily goal comes from the injected provider (user's own goal), never hardcoded.
        return (minutesRead.toFloat() / dailyGoal.coerceAtLeast(1)).coerceIn(0f, 1f)
    }

    private fun com.nexo.data.local.entity.BookEntity.toBook(): Book =
        Book(
            id = id,
            title = title,
            author = author,
            description = description,
            coverPath = coverPath,
            filePath = filePath,
            format = format,
            totalPages = totalPages,
            chapterCount = chapterCount,
            userRating = userRating,
            updatedAtEpochMillis = updatedAtEpochMillis,
            status = legacyStatus(),
            manualStatus = ReadingStatus.fromWire(readingStatus),
            isFavorite = isFavorite,
            readingState = readingState,
            startedAtEpochMillis = startedAtEpochMillis,
            completedAtEpochMillis = completedAtEpochMillis,
            progressUpdatedAtEpochMillis = progressUpdatedAtEpochMillis,
            stateVersion = stateVersion,
            sourceAddonId = sourceAddonId,
            sourceItemId = sourceItemId,
            isbn13 = isbn13,
        )

    private fun com.nexo.data.local.entity.BookEntity.toBookWithCanonical(
        canonical: com.nexo.data.local.entity.ReadingProgressEntity,
    ): Book =
        Book(
            id = id,
            title = title,
            author = author,
            description = description,
            coverPath = coverPath,
            filePath = filePath,
            format = format,
            totalPages = totalPages,
            chapterCount = chapterCount,
            userRating = userRating,
            updatedAtEpochMillis = updatedAtEpochMillis,
            status = legacyStatus(),
            manualStatus = ReadingStatus.fromWire(readingStatus),
            isFavorite = isFavorite,
            readingState = readingState,
            startedAtEpochMillis = startedAtEpochMillis,
            completedAtEpochMillis = completedAtEpochMillis,
            progressPercentage = canonical.percentage,
            progressUpdatedAtEpochMillis = canonical.updatedAtEpochMillis,
            stateVersion = stateVersion,
            sourceAddonId = sourceAddonId,
            sourceItemId = sourceItemId,
            isbn13 = isbn13,
        )

    private companion object {
        /** Sentinel used when no account is active: no row ever carries it. */
        const val NO_USER = ""
    }
}
