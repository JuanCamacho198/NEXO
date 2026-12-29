package com.nexo.presentation.viewmodel.reader.cbz

import org.junit.Assert.assertEquals
import org.junit.Test

class CbzTapZonesTest {
    @Test
    fun `LTR single and double page modes map left to previous, center to chrome, right to next`() {
        for (mode in listOf(CbzReadingMode.SINGLE_PAGE, CbzReadingMode.DOUBLE_PAGE)) {
            assertEquals(CbzTapAction.PREVIOUS, CbzTapZones.resolve(0.10f, CbzReadingDirection.LTR, mode))
            assertEquals(CbzTapAction.TOGGLE_CHROME, CbzTapZones.resolve(0.50f, CbzReadingDirection.LTR, mode))
            assertEquals(CbzTapAction.NEXT, CbzTapZones.resolve(0.85f, CbzReadingDirection.LTR, mode))
        }
    }

    @Test
    fun `RTL manga mode inverts left and right zones while keeping center chrome toggle`() {
        for (mode in listOf(CbzReadingMode.SINGLE_PAGE, CbzReadingMode.DOUBLE_PAGE)) {
            assertEquals(CbzTapAction.NEXT, CbzTapZones.resolve(0.10f, CbzReadingDirection.RTL, mode))
            assertEquals(CbzTapAction.TOGGLE_CHROME, CbzTapZones.resolve(0.50f, CbzReadingDirection.RTL, mode))
            assertEquals(CbzTapAction.PREVIOUS, CbzTapZones.resolve(0.85f, CbzReadingDirection.RTL, mode))
        }
    }

    @Test
    fun `webtoon mode always toggles chrome regardless of horizontal tap coordinate`() {
        assertEquals(CbzTapAction.TOGGLE_CHROME, CbzTapZones.resolve(0.05f, CbzReadingDirection.LTR, CbzReadingMode.WEBTOON))
        assertEquals(CbzTapAction.TOGGLE_CHROME, CbzTapZones.resolve(0.50f, CbzReadingDirection.RTL, CbzReadingMode.WEBTOON))
        assertEquals(CbzTapAction.TOGGLE_CHROME, CbzTapZones.resolve(0.95f, CbzReadingDirection.RTL, CbzReadingMode.WEBTOON))
    }
}
