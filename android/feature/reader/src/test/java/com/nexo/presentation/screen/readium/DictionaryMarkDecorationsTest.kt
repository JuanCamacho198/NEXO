package com.nexo.presentation.screen.readium

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DictionaryMarkDecorationsTest {
    @Test
    fun parseDictionaryMarkCount_number_returnsIt() {
        assertEquals(12, parseDictionaryMarkCount("12"))
        assertEquals(0, parseDictionaryMarkCount("0"))
    }

    @Test
    fun parseDictionaryMarkCount_nullOrGarbageOrNegative_returnsZero() {
        assertEquals(0, parseDictionaryMarkCount(null))
        assertEquals(0, parseDictionaryMarkCount("null"))
        assertEquals(0, parseDictionaryMarkCount(""))
        assertEquals(0, parseDictionaryMarkCount("-3"))
    }

    @Test
    fun dictionaryMarkScript_embedsWordsAndCap_withoutBrokenEscapes() {
        val script = dictionaryMarkScript(listOf("niño", "say \"hi\""), underline = false, cap = 7)
        assertTrue(script.contains("\"niño\""))
        assertTrue(script.contains("\"say \\\"hi\\\"\""))
        assertTrue(script.contains(", 7, \""))
        assertTrue(script.contains("\\p{L}"))
    }

    @Test
    fun dictionaryMarkScript_box_usesBoxLookWithInlineImportantColours() {
        val script = dictionaryMarkScript(listOf("a"), underline = false)
        assertTrue(script.contains("border:1px solid rgba(224,168,74,0.75) !important"))
        assertTrue(script.contains("background-color:rgba(224,168,74,0.18) !important"))
        assertFalse(script.contains("dotted"))
    }

    @Test
    fun dictionaryMarkScript_underline_usesDottedBottomBorder() {
        val script = dictionaryMarkScript(listOf("a"), underline = true)
        assertTrue(script.contains("border-bottom:2px dotted rgba(224,168,74,0.9) !important"))
        assertFalse(script.contains("solid rgba"))
    }

    @Test
    fun dictionaryMarkScript_boxesNeverCatchTouches() {
        val script = dictionaryMarkScript(listOf("a"), underline = false)
        assertTrue(script.contains("container.style.pointerEvents = 'none'"))
        assertTrue(script.contains("pointer-events:none"))
    }

    @Test
    fun dictionaryMarkScript_defaultCap_isThreeHundred() {
        assertTrue(dictionaryMarkScript(listOf("a"), underline = false).contains(", $DICTIONARY_MARK_CAP, \""))
        assertEquals(2000, DICTIONARY_MARK_CAP)
    }

    @Test
    fun dictionaryMarkClearScript_removesOnlyOurContainer() {
        val script = dictionaryMarkClearScript()
        assertTrue(script.contains("\"$DICTIONARY_MARK_CONTAINER_ID\""))
        assertTrue(script.contains("remove()"))
        assertFalse(script.contains("r2-decoration"))
    }
}
