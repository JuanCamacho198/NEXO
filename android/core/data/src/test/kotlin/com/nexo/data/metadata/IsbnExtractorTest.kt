package com.nexo.data.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IsbnExtractorTest {
    @Test
    fun normalize_acceptsValidIsbn13WithPrefixesAndHyphens() {
        assertEquals("9780141439518", IsbnExtractor.normalize("978-0-14-143951-8"))
        assertEquals("9780141439518", IsbnExtractor.normalize("urn:isbn:978-0-14-143951-8"))
        assertEquals("9780141439518", IsbnExtractor.normalize("ISBN-13: 978 0 14 143951 8"))
        assertEquals("9791032305690", IsbnExtractor.normalize("979-10-323-0569-0"))
    }

    @Test
    fun normalize_rejectsInvalidIsbn13ChecksumsAndNonBookPrefixes() {
        assertNull(IsbnExtractor.normalize("9780141439519")) // wrong check digit
        assertNull(IsbnExtractor.normalize("9770141439518")) // ISSN prefix, not 978/979
        assertNull(IsbnExtractor.normalize("1234567890123"))
        assertNull(IsbnExtractor.normalize(""))
        assertNull(IsbnExtractor.normalize(null))
    }

    @Test
    fun normalize_convertsValidIsbn10IncludingCheckXToIsbn13() {
        // 0-14-143951-3 -> 9780141439518
        assertEquals("9780141439518", IsbnExtractor.normalize("0-14-143951-3"))
        assertEquals("9780141439518", IsbnExtractor.normalize("urn:isbn:0141439513"))
        // 0-439-42089-X -> 9780439420891
        assertEquals("9780439420891", IsbnExtractor.normalize("0-439-42089-X"))
        assertEquals("9780439420891", IsbnExtractor.normalize("ISBN-10: 043942089x"))
    }

    @Test
    fun normalize_rejectsInvalidIsbn10Checksum() {
        assertNull(IsbnExtractor.normalize("0-14-143951-4"))
        assertNull(IsbnExtractor.normalize("0-439-42089-9"))
        assertFalse(IsbnExtractor.isValidIsbn10("0141439514"))
        assertTrue(IsbnExtractor.isValidIsbn10("043942089X"))
    }

    @Test
    fun extractFromIdentifiers_prefersNativeIsbn13OverConvertedIsbn10() {
        val result =
            IsbnExtractor.extractFromIdentifiers(
                listOf(
                    "urn:uuid:12345678-1234-1234-1234-1234567890ab",
                    "0-439-42089-X",
                    "urn:isbn:978-0-14-143951-8",
                ),
            )
        assertEquals("9780141439518", result)
    }

    @Test
    fun extractFromText_findsLabeledIsbn13AndIsbn10AndBareIsbn13() {
        val copyrightPage =
            """
            Copyright © 2003 Penguin Classics
            All rights reserved.
            ISBN-10: 0-14-143951-3
            """.trimIndent()
        assertEquals("9780141439518", IsbnExtractor.extractFromText(copyrightPage))

        val bareIsbnText = "Published in London. Catalog code 978-0-14-143951-8 first printing."
        assertEquals("9780141439518", IsbnExtractor.extractFromText(bareIsbnText))

        // Unlabeled 10-digit numbers should NOT match to prevent phone/ID false positives
        val phoneNumberText = "Call support at 0141439513 for assistance."
        assertNull(IsbnExtractor.extractFromText(phoneNumberText))
    }

    @Test
    fun extractFromText_respectsMaxCharsScanWindow() {
        val padding = "a".repeat(200)
        val text = "$padding ISBN 978-0-14-143951-8"
        assertNull(IsbnExtractor.extractFromText(text, maxChars = 100))
        assertEquals("9780141439518", IsbnExtractor.extractFromText(text, maxChars = 300))
    }
}
