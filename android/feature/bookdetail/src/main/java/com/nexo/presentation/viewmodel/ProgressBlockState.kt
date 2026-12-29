package com.nexo.presentation.viewmodel

import com.nexo.domain.model.Book
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.ReadingProgress
import kotlin.math.roundToInt

sealed interface ProgressBlockState {
    data object NotStarted : ProgressBlockState

    data class Started(
        val percent: Int,
        val chapter: Int?,
        val chapterCount: Int?,
        val page: Int?,
        val totalPages: Int?,
        val minutesRead: Long?,
        val lastReadEpochMillis: Long?,
    ) : ProgressBlockState
}

fun progressBlockState(
    book: Book,
    progress: ReadingProgress?,
    minutesRead: Long?,
    currentChapter: Int? = null,
): ProgressBlockState {
    val percentage = (progress?.percentage ?: book.progressPercentage).coerceIn(0f, 100f)
    if (percentage <= 0f) return ProgressBlockState.NotStarted
    val chapters = book.chapterCount?.takeIf { it > 0 }
    val hasExactPages = BookFormat.fromId(book.format)?.capabilities?.pageCountIsExact == true
    val pages = book.totalPages?.takeIf { hasExactPages && it > 0 }
    return ProgressBlockState.Started(
        percent = percentage.roundToInt(),
        chapter = currentChapter?.takeIf { chapters != null && it in 1..chapters },
        chapterCount = chapters,
        page =
            pages?.let {
                progress?.currentPage?.takeIf { page -> page > 0 }
                    ?: (percentage / 100f * it).roundToInt().coerceIn(1, it)
            },
        totalPages = pages,
        minutesRead = minutesRead?.takeIf { it > 0 },
        lastReadEpochMillis = progress?.updatedAtEpochMillis ?: book.progressUpdatedAtEpochMillis,
    )
}
