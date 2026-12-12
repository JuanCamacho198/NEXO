package com.nexo.presentation.screen.reader.quote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteCardLayoutTest {
    private val measure: Measure = { text, size -> text.length * size * 0.5f }

    @Test
    fun normalizeQuote_trimsAndCollapsesWhitespace() {
        assertEquals("uno dos tres", normalizeQuote("  uno\n\ndos \t tres \n"))
    }

    @Test
    fun isQuoteTooLong_flagsOnlyPastLimit() {
        assertFalse(isQuoteTooLong("a".repeat(QUOTE_MAX_CHARS)))
        assertTrue(isQuoteTooLong("a".repeat(QUOTE_MAX_CHARS + 1)))
        assertFalse(isQuoteTooLong("a ".repeat(QUOTE_MAX_CHARS / 2) + "\n\n\n   "))
    }

    @Test
    fun fitQuote_shortTextKeepsStartSize() {
        val fit = fitQuote("Una frase breve.", cardTextWidth(QuoteFormat.POST), maxQuoteHeight(QuoteFormat.POST, true), measure)
        assertEquals(QUOTE_START_SIZE.toFloat(), fit.size)
        assertFalse(fit.truncated)
    }

    @Test
    fun fitQuote_longTextPicksSmallerSize() {
        val text = List(40) { "palabra$it" }.joinToString(" ")
        val fit = fitQuote(text, cardTextWidth(QuoteFormat.POST), maxQuoteHeight(QuoteFormat.POST, true), measure)
        assertTrue(fit.size < QUOTE_START_SIZE)
        assertTrue(fit.size >= QUOTE_MIN_SIZE)
        assertFalse(fit.truncated)
    }

    @Test
    fun fitQuote_pastMinSizeEllipsizesAtWordBoundary() {
        val text = List(600) { "palabra" }.joinToString(" ")
        val fit = fitQuote(text, cardTextWidth(QuoteFormat.POST), maxQuoteHeight(QuoteFormat.POST, true), measure)
        assertEquals(QUOTE_MIN_SIZE.toFloat(), fit.size)
        assertTrue(fit.truncated)
        assertTrue(fit.lines.last().endsWith("palabra…"))
        assertTrue(fit.height <= maxQuoteHeight(QuoteFormat.POST, true))
    }

    @Test
    fun computeLayout_storyIsCenteredAndPostBiasedUp() {
        val story = computeLayout(QuoteFormat.STORY, true, 400f)
        assertEquals((QuoteFormat.STORY.height - story.card.h) / 2f, story.card.y, 1f)
        val post = computeLayout(QuoteFormat.POST, true, 400f)
        assertTrue(post.card.y < (QuoteFormat.POST.height - post.card.h) / 2f)
    }

    @Test
    fun seedFor_isStable() {
        assertEquals(seedFor("kraft"), seedFor("kraft"))
        assertTrue(seedFor("kraft") != seedFor("ivory"))
    }
}
