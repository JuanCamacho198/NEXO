package com.nexo.presentation.screen.pdfjs

import com.nexo.presentation.screen.readium.VolumeKeyAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PdfJsVolumeKeysTest {
    @Test
    fun `paginated actions step pages`() {
        assertEquals("window.nexoPageStep(1)", pdfVolumeKeyJs(VolumeKeyAction.NEXT_PAGE))
        assertEquals("window.nexoPageStep(-1)", pdfVolumeKeyJs(VolumeKeyAction.PREVIOUS_PAGE))
    }

    @Test
    fun `scroll actions scroll one viewport`() {
        assertEquals(
            "window.nexoScrollScreen && window.nexoScrollScreen(1)",
            pdfVolumeKeyJs(VolumeKeyAction.SCROLL_DOWN),
        )
        assertEquals(
            "window.nexoScrollScreen && window.nexoScrollScreen(-1)",
            pdfVolumeKeyJs(VolumeKeyAction.SCROLL_UP),
        )
    }

    @Test
    fun `none produces no script`() {
        assertNull(pdfVolumeKeyJs(VolumeKeyAction.NONE))
    }
}
