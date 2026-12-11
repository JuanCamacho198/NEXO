package com.nexo.ui.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class PublishedDateFormatterTest {
    private val es = Locale.forLanguageTag("es-ES")
    private val en = Locale.US

    @Test
    fun fullDateIsLocalized() {
        assertEquals("16 de octubre de 2018", formatPublishedDate("2018-10-16", es))
        assertEquals("October 16, 2018", formatPublishedDate("2018-10-16", en))
    }

    @Test
    fun partialDatesDegradeGracefully() {
        assertEquals("2018", formatPublishedDate("2018", en))
        assertEquals("October 2018", formatPublishedDate("2018-10", en))
    }

    @Test
    fun unknownOrInvalidIsNull() {
        assertNull(formatPublishedDate(null, en))
        assertNull(formatPublishedDate("  ", en))
        assertNull(formatPublishedDate("soon", en))
    }
}
