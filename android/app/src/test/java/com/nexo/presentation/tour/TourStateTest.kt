package com.nexo.presentation.tour

import androidx.compose.ui.geometry.Rect
import com.nexo.debug.SentryMetrics
import com.nexo.ui.tour.BubblePosition
import com.nexo.ui.tour.bubblePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TourStateTest {
    private val start = TourState(LibraryTour)

    @Test
    fun reduce_nextOnFirstStep_advancesWithoutMetric() {
        val (next, metric) = start.reduce(TourEvent.NEXT)

        assertEquals(1, next.stepIndex)
        assertFalse(next.finished)
        assertNull(metric)
    }

    @Test
    fun reduce_nextOnLastStep_finishesWithCompletedAtLastStep() {
        val (next, metric) = start.copy(stepIndex = 1).reduce(TourEvent.NEXT)

        assertTrue(next.finished)
        assertEquals(TourMetric(TourMetric.COMPLETED, "library_v1", 2), metric)
    }

    @Test
    fun reduce_skip_finishesWithSkippedAtCurrentStep() {
        val (next, metric) = start.reduce(TourEvent.SKIP)

        assertTrue(next.finished)
        assertEquals(TourMetric(TourMetric.SKIPPED, "library_v1", 1), metric)
    }

    @Test
    fun reduce_sampleBook_countsAsCompleted() {
        val (next, metric) = start.reduce(TourEvent.SAMPLE_BOOK)

        assertTrue(next.finished)
        assertEquals(TourMetric.COMPLETED, metric?.name)
    }

    @Test
    fun reduce_afterFinished_isIgnored() {
        val finished = start.copy(finished = true)

        assertEquals(finished to null, finished.reduce(TourEvent.NEXT))
    }

    @Test
    fun tags_anyMetric_carryOnlyTourStepPlatformAndPassTheAllowlist() {
        val tags = start.viewedMetric().tags

        assertEquals(mapOf("tour" to "library_v1", "step" to "1", "platform" to "android"), tags)
        SentryMetrics.clearForTest()
        SentryMetrics.install { false }
        SentryMetrics.count(TourMetric.STEP_VIEWED, tags)
        SentryMetrics.clearForTest()
    }

    @Test
    fun sampleBookFor_englishOrOther_picksAliceOrBecquer() {
        assertEquals("https://www.gutenberg.org/ebooks/11.epub3.images", sampleBookFor("en").downloadUrl)
        assertEquals("https://www.gutenberg.org/ebooks/53552.epub3.images", sampleBookFor("es").downloadUrl)
        assertEquals("gutendex:53552", sampleBookFor("fr").id)
    }

    @Test
    fun bubblePosition_roomBelowTarget_placesBelow() {
        val hole = Rect(100f, 100f, 300f, 200f)

        assertEquals(BubblePosition(100, 208), bubblePosition(hole, 200, 150, 1080, 2000, 16, 8))
    }

    @Test
    fun bubblePosition_targetAtBottom_placesAboveAndClampsX() {
        val hole = Rect(0f, 1900f, 100f, 1990f)

        assertEquals(BubblePosition(16, 1742), bubblePosition(hole, 300, 150, 1080, 2000, 16, 8))
    }
}
