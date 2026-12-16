package com.nexo.ui.components.atoms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class StarRatingTest {
    @Test
    fun tap_setsTheTappedValue() {
        assertEquals(7, ratingAfterTap(null, 7))
        assertEquals(4, ratingAfterTap(10, 4))
    }

    @Test
    fun tap_onTheCurrentValue_clears() {
        assertNull(ratingAfterTap(9, 9))
    }

    @Test
    fun position_leftHalfOfStarIsHalfStar_rightHalfIsWhole() {
        // 500px row, 100px per star: star 3 spans 200..300.
        assertEquals(5, halfUnitsAtPosition(210f, 500f))
        assertEquals(6, halfUnitsAtPosition(260f, 500f))
        assertEquals(1, halfUnitsAtPosition(0f, 500f))
        assertEquals(2, halfUnitsAtPosition(50f, 500f))
        assertEquals(9, halfUnitsAtPosition(410f, 500f))
        assertEquals(10, halfUnitsAtPosition(499f, 500f))
    }

    @Test
    fun position_clampsOutsideTheRow() {
        assertEquals(1, halfUnitsAtPosition(-40f, 500f))
        assertEquals(10, halfUnitsAtPosition(900f, 500f))
        assertEquals(1, halfUnitsAtPosition(10f, 0f))
    }

    @Test
    fun drag_scrubsInHalfStepsAcrossTheRow() {
        val sweep = listOf(30f, 70f, 130f, 170f, 330f, 470f).map { halfUnitsAtPosition(it, 500f) }
        assertEquals(listOf(1, 2, 3, 4, 7, 10), sweep)
    }

    @Test
    fun release_withoutDrag_toggles() {
        assertEquals(5, ratingOnRelease(null, dragged = false, pressed = 5, end = 5))
        assertNull(ratingOnRelease(5, dragged = false, pressed = 5, end = 5))
    }

    @Test
    fun release_afterDrag_commitsWhereTheFingerEnded() {
        assertEquals(9, ratingOnRelease(10, dragged = true, pressed = 4, end = 9))
        assertEquals(7, ratingOnRelease(null, dragged = true, pressed = 1, end = 7))
    }

    @Test
    fun fill_wholeAndHalfStars() {
        assertEquals(StarFill.FULL, starFillAt(9, 4))
        assertEquals(StarFill.HALF, starFillAt(9, 5))
        assertEquals(StarFill.EMPTY, starFillAt(8, 5))
        assertEquals(StarFill.FULL, starFillAt(8, 4))
        assertEquals(StarFill.HALF, starFillAt(1, 1))
        assertEquals(StarFill.EMPTY, starFillAt(0, 1))
    }

    @Test
    fun badge_usesTheLocaleDecimalSeparator() {
        assertEquals("4,5", formatStars(9, Locale("es")))
        assertEquals("4.5", formatStars(9, Locale.ENGLISH))
        assertEquals("4", formatStars(8, Locale("es")))
        assertEquals("0,5", formatStars(1, Locale("es")))
        assertEquals("5", formatStars(10, Locale.ENGLISH))
    }

    @Test
    fun stagger_isFortyMillisecondsPerStarAndFitsTheBudget() {
        assertEquals(0L, starDelayMs(1))
        assertEquals(160L, starDelayMs(5))
        assertTrue(starDelayMs(MAX_STARS) < 200L)
    }
}
