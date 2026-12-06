package com.nexo.presentation.viewmodel.reader

import com.nexo.presentation.viewmodel.reader.lifecycle.pdfStartPageIndex
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The reader's position parsers moved from string prefixes to `ReadingPosition`; these pin
 * them to the prefix logic they replaced, over the values already stored in the wild.
 */
class ReadingPositionParsingTest {
    private val storedSamples =
        listOf(
            "pdfpage:0",
            "pdfpage:2",
            "pdfpage:3",
            "pdfpage:4",
            "pdfpage:7",
            "epubcfi(/6/2)",
            "epubcfi(/6/4)",
            "epubcfi(/6/10)",
            "epubcfi(/6/4!/4/2)",
            "epubcfi(/6/4!/4/10)",
            "epubcfi(/6/4!/4/2,/1:10,/1:30)",
            "epubcfi(/6/11!/4/2,/1:0,/1:5)",
            "epubcfi(/6/1!/4/2,/1:200,/1:210)",
            "readium:OEBPS/Text/Section0001.xhtml",
            "readium:ch1.xhtml",
            "readium:epubcfi(/6/3)",
        )

    private val edgeCases = listOf("", "pdfpage:", "pdfpage:-2", "pdfpage:x", "chapter1.xhtml")

    private fun legacyPdfPage(value: String): Int? = value.takeIf { it.startsWith("pdfpage:") }?.removePrefix("pdfpage:")?.toIntOrNull()

    @Test
    fun `pdfStartPageIndex matches the prefix parser it replaced`() {
        (storedSamples + edgeCases).forEach { stored ->
            assertEquals(stored, legacyPdfPage(stored)?.coerceAtLeast(0) ?: 0, pdfStartPageIndex(stored))
        }
        assertEquals(0, pdfStartPageIndex(null))
    }

    @Test
    fun `pdf chapter href parsing matches the prefix parser it replaced`() {
        (storedSamples + edgeCases).forEach { stored ->
            assertEquals(stored, legacyPdfPage(stored)?.takeIf { it >= 0 }, PdfChapters.pageIndexFrom(stored))
        }
    }

    @Test
    fun `pdf chapter hrefs keep the stored pdfpage form`() {
        listOf(0, 2, 7, 41).forEach { page ->
            assertEquals("pdfpage:$page", PdfChapters.hrefFor(page))
        }
    }
}
