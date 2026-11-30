package com.nexo.presentation.navigation

import com.nexo.domain.event.UiEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderEventRoutingTest {
    @Test
    fun isHandledByReaderScreen_snackbarToastAndShareText_isTrue() {
        assertTrue(ReaderEventRouting.isHandledByReaderScreen(UiEvent.ShowSnackbar("m")))
        assertTrue(ReaderEventRouting.isHandledByReaderScreen(UiEvent.ShowToast("m")))
        assertTrue(ReaderEventRouting.isHandledByReaderScreen(UiEvent.ShareText("t")))
    }

    @Test
    fun isHandledByReaderScreen_otherEvents_isFalse() {
        assertFalse(ReaderEventRouting.isHandledByReaderScreen(UiEvent.ShareFile("p", "application/pdf")))
        assertFalse(ReaderEventRouting.isHandledByReaderScreen(UiEvent.CopyToClipboard("t")))
        assertFalse(ReaderEventRouting.isHandledByReaderScreen(UiEvent.OpenBookAtLocation("b", "c")))
    }
}
