package com.nexo.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinishPromptTest {
    @Test
    fun showsWhenTheEndIsReachedForTheFirstTime() {
        assertTrue(shouldShowFinishPrompt(100f, alreadyPrompted = false))
        assertTrue(shouldShowFinishPrompt(99.2f, alreadyPrompted = false))
    }

    @Test
    fun staysHiddenMidBook() {
        assertFalse(shouldShowFinishPrompt(60f, alreadyPrompted = false))
    }

    @Test
    fun neverShowsTwiceForTheSameBook() {
        assertFalse(shouldShowFinishPrompt(100f, alreadyPrompted = true))
    }
}
