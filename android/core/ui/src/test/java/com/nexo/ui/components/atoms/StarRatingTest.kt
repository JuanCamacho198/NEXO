package com.nexo.ui.components.atoms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StarRatingTest {
    @Test
    fun tap_setsTheTappedStar() {
        assertEquals(3, ratingAfterTap(null, 3))
        assertEquals(2, ratingAfterTap(5, 2))
    }

    @Test
    fun tap_onTheCurrentValue_clears() {
        assertNull(ratingAfterTap(4, 4))
    }

    @Test
    fun starAtPosition_mapsFifthsOfTheRow() {
        assertEquals(1, starAtPosition(0f, 500f))
        assertEquals(1, starAtPosition(99f, 500f))
        assertEquals(2, starAtPosition(100f, 500f))
        assertEquals(5, starAtPosition(499f, 500f))
    }

    @Test
    fun starAtPosition_clampsOutsideTheRow() {
        assertEquals(1, starAtPosition(-40f, 500f))
        assertEquals(5, starAtPosition(900f, 500f))
        assertEquals(1, starAtPosition(10f, 0f))
    }

    @Test
    fun release_withoutDrag_toggles() {
        assertEquals(3, ratingOnRelease(null, dragged = false, pressedStar = 3, endStar = 3))
        assertNull(ratingOnRelease(3, dragged = false, pressedStar = 3, endStar = 3))
    }

    @Test
    fun release_afterDrag_commitsWhereTheFingerEnded() {
        assertEquals(5, ratingOnRelease(5, dragged = true, pressedStar = 2, endStar = 5))
        assertEquals(4, ratingOnRelease(null, dragged = true, pressedStar = 1, endStar = 4))
    }

    @Test
    fun fill_isFirstNStars() {
        assertTrue(isStarFilled(3, 3))
        assertFalse(isStarFilled(3, 4))
        assertFalse(isStarFilled(0, 1))
    }

    @Test
    fun stagger_isFortyMillisecondsPerStarAndFitsTheBudget() {
        assertEquals(0L, starDelayMs(1))
        assertEquals(160L, starDelayMs(5))
        assertTrue(starDelayMs(MAX_STARS) < 200L)
    }
}
