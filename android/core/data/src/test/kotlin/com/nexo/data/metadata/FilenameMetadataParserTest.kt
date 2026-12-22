package com.nexo.data.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilenameMetadataParserTest {
    @Test
    fun parse_stripsBookExtensionsAndNoisyReleaseTags() {
        val parsed =
            FilenameMetadataParser.parse(
                "[epublibre] Brandon_Sanderson - The_Way_of_Kings (Spanish Edition) (z-lib.org)_v2.epub",
            )
        assertEquals("The Way of Kings", parsed.title)
        assertEquals("Brandon Sanderson", parsed.author)
        assertNull(parsed.year)
        assertNull(parsed.series)
    }

    @Test
    fun parse_extractsAuthorTitleAndYear() {
        val parsed = FilenameMetadataParser.parse("Frank Herbert - Dune (1965) (libgen.li).pdf")
        assertEquals("Dune", parsed.title)
        assertEquals("Frank Herbert", parsed.author)
        assertEquals("1965", parsed.year)
    }

    @Test
    fun parse_handlesTitleDashAuthorWhenTitleStartsWithArticle() {
        val parsed = FilenameMetadataParser.parse("The Great Gatsby - F. Scott Fitzgerald (English Edition).txt")
        assertEquals("The Great Gatsby", parsed.title)
        assertEquals("F. Scott Fitzgerald", parsed.author)
    }

    @Test
    fun parse_handlesSeriesPrefix() {
        val parsed = FilenameMetadataParser.parse("[Stormlight 01] The Way of Kings.markdown")
        assertEquals("The Way of Kings", parsed.title)
        assertEquals("Stormlight 01", parsed.series)
        assertNull(parsed.author)
    }

    @Test
    fun parse_normalizesInvertedAuthorInFilename() {
        val parsed = FilenameMetadataParser.parse("Tolkien, J. R. R. - The Hobbit (zlib).html")
        assertEquals("The Hobbit", parsed.title)
        assertEquals("J. R. R. Tolkien", parsed.author)
    }

    @Test
    fun parse_stripsTrailingVersionBeforeNoiseTag() {
        val parsed = FilenameMetadataParser.parse("Clean_Code_v2 (z-lib.org).md")
        assertEquals("Clean Code", parsed.title)
        assertNull(parsed.author)
    }

    @Test
    fun parse_handlesAllSupportedExtensions() {
        assertEquals("Notes", FilenameMetadataParser.parse("Notes.txt").title)
        assertEquals("Notes", FilenameMetadataParser.parse("Notes.md").title)
        assertEquals("Notes", FilenameMetadataParser.parse("Notes.markdown").title)
        assertEquals("Notes", FilenameMetadataParser.parse("Notes.html").title)
        assertEquals("Notes", FilenameMetadataParser.parse("Notes.htm").title)
        assertEquals("Notes", FilenameMetadataParser.parse("Notes.pdf").title)
        assertEquals("Notes", FilenameMetadataParser.parse("Notes.epub").title)
    }

    @Test
    fun metadataSanitizer_normalizesAuthorsAndPreservesSuffixes() {
        assertEquals("Gabriel García Márquez", MetadataSanitizer.normalizeAuthor("García Márquez, Gabriel"))
        assertEquals("Martin Luther King, Jr.", MetadataSanitizer.normalizeAuthor("Martin Luther King, Jr."))
        assertEquals("John Doe, III", MetadataSanitizer.normalizeAuthor("John Doe, III"))
        assertNull(MetadataSanitizer.normalizeAuthor("Unknown"))
        assertNull(MetadataSanitizer.normalizeAuthor("Calibre"))
        assertNull(MetadataSanitizer.normalizeAuthor("Admin"))
        assertNull(MetadataSanitizer.normalizeAuthor("editor@example.com"))
        assertNull(MetadataSanitizer.normalizeAuthor("C:\\Users\\Alice\\Desktop"))
    }
}
