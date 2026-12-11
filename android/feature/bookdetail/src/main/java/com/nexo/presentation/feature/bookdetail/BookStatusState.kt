package com.nexo.presentation.feature.bookdetail

import com.nexo.domain.model.ReadingStatus
import com.nexo.domain.model.resolveReadingStatus

internal val StatusSegmentOrder = listOf(ReadingStatus.TO_READ, ReadingStatus.READING, ReadingStatus.COMPLETED)

internal data class StatusSegmentState(
    val selected: ReadingStatus,
    val automatic: Boolean,
)

internal fun statusSegmentState(
    manual: ReadingStatus?,
    progressPercentage: Float,
): StatusSegmentState = StatusSegmentState(resolveReadingStatus(manual, progressPercentage), manual == null)

/** Tapping the manual choice again hands the book back to automatic; any other tap pins it. */
internal fun statusAfterTap(
    manual: ReadingStatus?,
    tapped: ReadingStatus,
): ReadingStatus? = if (manual == tapped) null else tapped
