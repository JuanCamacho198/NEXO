package com.nexo.presentation.screen.pdfjs

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfTapZonesTest {
    private fun action(
        x: Float,
        paginated: Boolean = true,
        isLink: Boolean = false,
        selectionActive: Boolean = false,
    ) = pdfTapAction(x, 1000f, paginated, isLink, selectionActive)

    @Test
    fun pdfTapAction_link_doesNothing() {
        assertEquals(PdfTapAction.NONE, action(x = 100f, isLink = true))
    }

    @Test
    fun pdfTapAction_verticalMode_alwaysTogglesChrome() {
        assertEquals(PdfTapAction.TOGGLE_CHROME, action(x = 50f, paginated = false))
        assertEquals(PdfTapAction.TOGGLE_CHROME, action(x = 950f, paginated = false))
    }

    @Test
    fun pdfTapAction_paginatedEdges_stepPages() {
        assertEquals(PdfTapAction.PREVIOUS_PAGE, action(x = 299f))
        assertEquals(PdfTapAction.NEXT_PAGE, action(x = 701f))
    }

    @Test
    fun pdfTapAction_paginatedCentre_togglesChrome() {
        assertEquals(PdfTapAction.TOGGLE_CHROME, action(x = 300f))
        assertEquals(PdfTapAction.TOGGLE_CHROME, action(x = 700f))
    }

    @Test
    fun pdfTapAction_selectionOpen_neverStepsPages() {
        assertEquals(PdfTapAction.TOGGLE_CHROME, action(x = 50f, selectionActive = true))
        assertEquals(PdfTapAction.TOGGLE_CHROME, action(x = 950f, selectionActive = true))
    }
}
