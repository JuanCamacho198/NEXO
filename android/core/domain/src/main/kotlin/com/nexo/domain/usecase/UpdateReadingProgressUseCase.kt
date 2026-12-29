package com.nexo.domain.usecase

import com.nexo.domain.model.ReadingProgress
import com.nexo.domain.repository.ReaderRepository

class UpdateReadingProgressUseCase(
    private val readerRepository: ReaderRepository,
) {
    suspend operator fun invoke(
        bookId: String,
        userId: String,
        cfiLocation: String,
        percentage: Float,
        locatorJson: String? = null,
        currentPage: Int? = null,
    ) {
        val clamped = percentage.coerceIn(0f, 100f)
        val stamp = readerRepository.stampNowMillis()
        val progress =
            ReadingProgress(
                id = "progress-$bookId",
                bookId = bookId,
                cfiLocation = cfiLocation,
                percentage = clamped,
                currentPage = currentPage,
                updatedAtEpochMillis = stamp,
                locatorJson = locatorJson,
            )
        readerRepository.upsertProgress(progress, userId)
        // Keep the book's reading_state in sync so the Home "Continue reading"
        // section (which filters on reading_state == "reading") shows it.
        readerRepository.updateBookReadingState(
            bookId = bookId,
            userId = userId,
            progressPercent = clamped,
            updatedAt = stamp,
        )
    }
}
