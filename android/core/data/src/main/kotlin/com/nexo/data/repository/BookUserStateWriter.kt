package com.nexo.data.repository

import com.nexo.data.local.dao.BookDao
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.remote.supabase.starsFromHalfUnits
import com.nexo.domain.model.ReadingStatus
import com.nexo.domain.model.releaseManualToRead
import com.nexo.domain.sync.OutboxDrainScheduler
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

internal enum class BookStateField(
    val wire: String,
) {
    RATING("rating"),
    STATUS("readingStatus"),
    FAVORITE("favorite"),
}

internal fun bookStateOutboxId(
    bookId: String,
    field: BookStateField,
): String = "$bookId:${field.wire}"

/**
 * Local write plus outbox entry for the per-field user state of a book. Each field
 * carries its own stamp so a change to one never overwrites another on any device.
 */
internal class BookUserStateWriter(
    private val bookDao: BookDao,
    private val outboxDao: SyncOutboxDao?,
    private val drainScheduler: OutboxDrainScheduler? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun setRating(
        bookId: String,
        userId: String,
        halfUnits: Int?,
    ) {
        require(halfUnits == null || halfUnits in MIN_RATING..MAX_RATING) { "rating must be 1..10 half-units or null" }
        val book = bookDao.getBookById(bookId, userId) ?: return
        val stamp = nextStamp(book.ratingUpdatedAtEpochMillis)
        bookDao.upsert(book.copy(userRating = halfUnits, ratingUpdatedAtEpochMillis = stamp))
        enqueue(userId, bookId, BookStateField.RATING, halfUnits?.let(::starsFromHalfUnits), stamp)
    }

    suspend fun setStatus(
        bookId: String,
        userId: String,
        status: ReadingStatus?,
    ) {
        val book = bookDao.getBookById(bookId, userId) ?: return
        val stamp = nextStamp(book.readingStatusUpdatedAtEpochMillis)
        bookDao.upsert(book.copy(readingStatus = status?.wire, readingStatusUpdatedAtEpochMillis = stamp))
        enqueue(userId, bookId, BookStateField.STATUS, status?.wire, stamp)
    }

    suspend fun setFavorite(
        bookId: String,
        userId: String,
        favorite: Boolean,
    ) {
        val book = bookDao.getBookById(bookId, userId) ?: return
        val stamp = nextStamp(book.favoriteUpdatedAtEpochMillis)
        bookDao.upsert(book.copy(isFavorite = favorite, favoriteUpdatedAtEpochMillis = stamp))
        enqueue(userId, bookId, BookStateField.FAVORITE, favorite, stamp)
    }

    suspend fun onProgressIncreased(
        bookId: String,
        userId: String,
        previousPercentage: Float,
        newPercentage: Float,
    ) {
        val book = bookDao.getBookById(bookId, userId) ?: return
        val manual = ReadingStatus.fromWire(book.readingStatus)
        if (releaseManualToRead(manual, previousPercentage, newPercentage) != manual) setStatus(bookId, userId, null)
    }

    private fun nextStamp(previous: Long?): Long = maxOf(clock(), (previous ?: 0L) + 1)

    private suspend fun enqueue(
        userId: String,
        bookId: String,
        field: BookStateField,
        value: Any?,
        stamp: Long,
    ) {
        val dao = outboxDao ?: return
        dao.upsertCoalesced(
            SyncOutboxEntity(
                id = "outbox-${UUID.randomUUID()}",
                entityType = SyncEntityType.BOOK_STATE.name,
                entityId = bookStateOutboxId(bookId, field),
                operation = SyncOperation.UPDATE.name,
                payloadJson = bookStatePayload(bookId, field, value, stamp),
                createdAtEpochMillis = stamp,
                userId = userId,
            ),
        )
        drainScheduler?.scheduleDrain()
    }

    private companion object {
        const val MIN_RATING = 1
        const val MAX_RATING = 10
    }
}

internal fun bookStatePayload(
    bookId: String,
    field: BookStateField,
    value: Any?,
    stampEpochMillis: Long,
): String =
    JSONObject()
        .put("bookId", bookId)
        .put("field", field.wire)
        .put("value", value ?: JSONObject.NULL)
        .put("updatedAt", Instant.ofEpochMilli(stampEpochMillis).toString())
        .toString()
