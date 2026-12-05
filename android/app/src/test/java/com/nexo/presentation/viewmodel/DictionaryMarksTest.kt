package com.nexo.presentation.viewmodel

import com.nexo.domain.model.DictionaryMarkStyle
import com.nexo.domain.model.DictionaryWord
import org.junit.Assert.assertEquals
import org.junit.Test

class DictionaryMarksTest {
    private fun word(text: String) = DictionaryWord(id = text, word = text, addedAtEpochMillis = 0L)

    @Test
    fun buildDictionaryMarks_offStyle_stillCarriesWords() {
        val marks = buildDictionaryMarks(DictionaryMarkStyle.OFF, listOf(word("alba")))

        assertEquals(DictionaryMarkStyle.OFF, marks.style)
        assertEquals(listOf("alba"), marks.words)
    }

    @Test
    fun buildDictionaryMarks_whitespaceEntries_areDropped() {
        val marks = buildDictionaryMarks(DictionaryMarkStyle.BOX, listOf(word("de nuevo"), word(" sol "), word("  "), word("a\tb")))

        assertEquals(listOf("sol"), marks.words)
    }

    @Test
    fun buildDictionaryMarks_caseInsensitiveDuplicates_keepFirst() {
        val marks = buildDictionaryMarks(DictionaryMarkStyle.UNDERLINE, listOf(word("Sol"), word("sol"), word("SOL"), word("luna")))

        assertEquals(listOf("Sol", "luna"), marks.words)
    }
}
