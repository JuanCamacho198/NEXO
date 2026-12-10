package com.nexo.presentation.feature.bookdetail

import com.nexo.domain.model.ReadingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookStatusStateTest {
    @Test
    fun automaticFollowsProgress() {
        assertEquals(StatusSegmentState(ReadingStatus.TO_READ, true), statusSegmentState(null, 0f))
        assertEquals(StatusSegmentState(ReadingStatus.READING, true), statusSegmentState(null, 40f))
        assertEquals(StatusSegmentState(ReadingStatus.COMPLETED, true), statusSegmentState(null, 100f))
    }

    @Test
    fun manualWinsAndIsNotAutomatic() {
        val state = statusSegmentState(ReadingStatus.COMPLETED, 10f)
        assertEquals(ReadingStatus.COMPLETED, state.selected)
        assertFalse(state.automatic)
        assertTrue(statusSegmentState(null, 10f).automatic)
    }

    @Test
    fun tapPinsAndTapAgainReleases() {
        assertEquals(ReadingStatus.READING, statusAfterTap(null, ReadingStatus.READING))
        assertEquals(ReadingStatus.COMPLETED, statusAfterTap(ReadingStatus.READING, ReadingStatus.COMPLETED))
        assertNull(statusAfterTap(ReadingStatus.COMPLETED, ReadingStatus.COMPLETED))
    }
}
