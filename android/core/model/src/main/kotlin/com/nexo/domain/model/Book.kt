package com.nexo.domain.model

import androidx.compose.runtime.Immutable

@Immutable
data class Book(
    val id: String,
    val title: String,
    val author: String?,
    val coverPath: String?,
    val filePath: String,
    val format: String,
    val totalPages: Int? = null,
    val chapterCount: Int? = null,
    val description: String? = null,
    /** Half-units 1..10 (10 = 5 stars, 9 = 4.5); null when unrated. */
    val userRating: Int? = null,
    /** User-chosen status; null means automatic (derive with [resolveReadingStatus]). */
    val manualStatus: ReadingStatus? = null,
    val isFavorite: Boolean = false,
    val updatedAtEpochMillis: Long,
    /** Explicit reading status set by the user; null means derive from reading time. */
    val status: String? = null,
    val readingState: String = ReadingState.TO_READ,
    val startedAtEpochMillis: Long? = null,
    val completedAtEpochMillis: Long? = null,
    val progressPercentage: Float = 0f,
    val progressUpdatedAtEpochMillis: Long? = null,
    val stateVersion: Long = 0L,
    /** Free-text genre; null when unknown (PDF does not expose it). */
    val genre: String? = null,
    /** Language code (e.g. ISO 639-1); null when unknown. */
    val language: String? = null,
    /** Publisher name; null when unknown. */
    val publisher: String? = null,
    /** Comma-separated tags; null when none. */
    val tags: String? = null,
    /** Publication date as ISO `yyyy-MM-dd`; null when unknown. */
    val publishedDate: String? = null,
    /** Installed addon that produced this book; null for local imports. */
    val sourceAddonId: String? = null,
    /** Frozen protocol id (e.g. `gutenberg:1342`) used for ownership checks. */
    val sourceItemId: String? = null,
    val isbn13: String? = null,
    /** Optional series name (e.g. from ComicInfo.xml `<Series>`). */
    val series: String? = null,
    /** Optional numeric volume/issue index within [series]. */
    val seriesIndex: Float? = null,
)

/** Persisted book status values stored in [Book.status]. */
object BookStatus {
    const val COMPLETED = "completed"
    const val PLAN_TO_READ = "plan_to_read"
    const val READING = "reading"
}

enum class ReadingStatus(
    val wire: String,
) {
    TO_READ("to_read"),
    READING("reading"),
    COMPLETED("completed"),
    ;

    companion object {
        fun fromWire(value: String?): ReadingStatus? = entries.firstOrNull { it.wire == value }
    }
}

/** Stored manual status wins; otherwise progress 0 is to read, above 0 reading, the end completed. */
fun resolveReadingStatus(
    manual: ReadingStatus?,
    progressPercentage: Float,
): ReadingStatus =
    manual ?: when {
        progressPercentage >= 100f -> ReadingStatus.COMPLETED
        progressPercentage > 0f -> ReadingStatus.READING
        else -> ReadingStatus.TO_READ
    }

/** A manual "to read" is released (back to automatic) once reading progress increases. */
fun releaseManualToRead(
    manual: ReadingStatus?,
    previousPercentage: Float,
    newPercentage: Float,
): ReadingStatus? = if (manual == ReadingStatus.TO_READ && newPercentage > previousPercentage) null else manual

object ReadingState {
    const val TO_READ = "to_read"
    const val READING = "reading"
    const val COMPLETED = "completed"
}

fun resolveReadingState(
    explicitState: String?,
    progressPercentage: Float,
): String {
    val progress = progressPercentage.coerceIn(0f, 100f)
    return when {
        explicitState == ReadingState.COMPLETED || progress >= 100f -> ReadingState.COMPLETED
        explicitState == ReadingState.READING || progress > 0f -> ReadingState.READING
        else -> ReadingState.TO_READ
    }
}

/**
 * Whether this book belongs in Continue Reading: it is actively being read and is
 * neither finished nor parked. Precedence for exclusion, highest first, is the
 * explicit [status], the canonical [progressPercentage], then [readingState]
 * (see the `home-continue-reading` spec). [progressPercentage] is expected to be
 * the canonical value merged from `reading_progress.percentage`.
 */
fun Book.isActiveReadingCandidate(): Boolean {
    if (status == BookStatus.COMPLETED || status == BookStatus.PLAN_TO_READ) return false
    if (progressPercentage >= 100f) return false
    if (readingState == ReadingState.COMPLETED) return false
    return resolveReadingState(readingState, progressPercentage) == ReadingState.READING
}

/**
 * Resolves the effective reading status: an explicit [Book.status] wins; otherwise
 * the status is derived from accumulated [minutesRead] using [readingTargetMinutes].
 */
fun Book.effectiveStatus(
    minutesRead: Long,
    readingTargetMinutes: Long = READING_TARGET_MINUTES_DEFAULT,
): String =
    when {
        status != null -> status
        minutesRead >= readingTargetMinutes -> BookStatus.COMPLETED
        minutesRead > 0L -> BookStatus.READING
        else -> PLAN_TO_READ_DERIVED
    }

private const val PLAN_TO_READ_DERIVED = "pending"
private const val READING_TARGET_MINUTES_DEFAULT = 300L
