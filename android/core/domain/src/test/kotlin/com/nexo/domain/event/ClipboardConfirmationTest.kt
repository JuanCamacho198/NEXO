package com.nexo.domain.event

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClipboardConfirmationTest {
    @Test
    fun appShouldConfirm_belowApi33_isTrue() {
        assertTrue(ClipboardConfirmation.appShouldConfirm(0))
        assertTrue(ClipboardConfirmation.appShouldConfirm(32))
    }

    @Test
    fun appShouldConfirm_api33AndAbove_isFalse() {
        assertFalse(ClipboardConfirmation.appShouldConfirm(33))
        assertFalse(ClipboardConfirmation.appShouldConfirm(35))
    }
}
