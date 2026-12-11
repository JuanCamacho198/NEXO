package com.nexo.presentation.tour

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTourTest {
    @Test
    fun pendingReaderTour_contentNotRendered_showsNothing() {
        assertNull(pendingReaderTour(contentReady = false, highlightSaved = true) { false })
    }

    @Test
    fun pendingReaderTour_contentRenderedAndNotCompleted_showsReaderTour() {
        assertEquals(ReaderTour, pendingReaderTour(contentReady = true, highlightSaved = false) { false })
    }

    @Test
    fun pendingReaderTour_readerCompleted_doesNotShowAgain() {
        val done = setOf("reader_v1")

        assertNull(pendingReaderTour(contentReady = true, highlightSaved = false) { it in done })
    }

    @Test
    fun pendingReaderTour_highlightSavedBeforeReaderCompleted_keepsReaderTourFirst() {
        assertEquals(ReaderTour, pendingReaderTour(contentReady = true, highlightSaved = true) { false })
    }

    @Test
    fun pendingReaderTour_readerCompletedAndHighlightSaved_showsTipOnce() {
        assertEquals(FirstHighlightTip, pendingReaderTour(contentReady = true, highlightSaved = true) { it == "reader_v1" })
        assertNull(pendingReaderTour(contentReady = true, highlightSaved = true) { true })
    }

    @Test
    fun reduce_readerTourFourSteps_completesAtStepFour() {
        var state = TourState(ReaderTour)
        repeat(3) { state = state.reduce(TourEvent.NEXT).first }
        val (next, metric) = state.reduce(TourEvent.NEXT)

        assertTrue(next.finished)
        assertEquals(TourMetric(TourMetric.COMPLETED, "reader_v1", 4), metric)
    }

    @Test
    fun reduce_tipSingleStep_completesOnFirstNext() {
        val (next, metric) = TourState(FirstHighlightTip).reduce(TourEvent.NEXT)

        assertTrue(next.finished)
        assertEquals(TourMetric(TourMetric.COMPLETED, "tip_first_highlight_v1", 1), metric)
    }
}
