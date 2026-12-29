package com.nexo.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingPositionTest {
    /** Values already stored by existing rows and fixtures (Room, Supabase, Drive backups). */
    private val storedSamples =
        listOf(
            "pdfpage:0",
            "pdfpage:2",
            "pdfpage:3",
            "pdfpage:4",
            "pdfpage:7",
            "cbzpage:0",
            "cbzpage:12",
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
            // A note on an EPUB selection without a locator has always been stored this way.
            "readium:epubcfi(/6/3)",
        )

    @Test
    fun `stored values re-encode byte for byte`() {
        storedSamples.forEach { stored ->
            assertEquals(stored, ReadingPosition.decode(stored)?.encode())
        }
    }

    @Test
    fun `typed positions survive encode then decode`() {
        val positions =
            listOf(
                ReadingPosition.PdfPage(0),
                ReadingPosition.PdfPage(41),
                ReadingPosition.CbzPage(0),
                ReadingPosition.CbzPage(183),
                ReadingPosition.EpubCfi("epubcfi(/6/4!/4/2,/1:10,/1:30)"),
                ReadingPosition.EpubCfi.ofChapter(0),
                ReadingPosition.ReadiumHref("OEBPS/Text/Section0001.xhtml"),
            )
        positions.forEach { position ->
            assertEquals(position, ReadingPosition.decode(position.encode()))
        }
    }

    @Test
    fun `each kind decodes to its typed fields`() {
        assertEquals(ReadingPosition.PdfPage(4), ReadingPosition.decode("pdfpage:4"))
        assertEquals(ReadingPosition.CbzPage(12), ReadingPosition.decode("cbzpage:12"))
        assertEquals(ReadingPosition.EpubCfi("epubcfi(/6/4)"), ReadingPosition.decode("epubcfi(/6/4)"))
        assertEquals(ReadingPosition.ReadiumHref("ch1.xhtml"), ReadingPosition.decode("readium:ch1.xhtml"))
    }

    @Test
    fun `chapter cfi is 1-based from a 0-based chapter index`() {
        assertEquals("epubcfi(/6/4)", ReadingPosition.EpubCfi.ofChapter(3).encode())
    }

    @Test
    fun `audio positions encode and decode non-negative track and offset`() {
        assertEquals("audio:3:142500", ReadingPosition.AudioPosition(3, 142500).encode())
        assertEquals(ReadingPosition.AudioPosition(3, 142500), ReadingPosition.decode("audio:3:142500"))
        assertEquals(ReadingPosition.AudioPosition(0, 0), ReadingPosition.decode("audio:0:0"))
    }

    @Test
    fun `malformed audio positions decode to null`() {
        assertNull(ReadingPosition.decode("audio:-1:0"))
        assertNull(ReadingPosition.decode("audio:abc:100"))
        assertNull(ReadingPosition.decode("audio:1"))
        assertNull(ReadingPosition.decode("audio:1:2:3"))
    }

    @Test
    fun `unknown or malformed values decode to null`() {
        assertNull(ReadingPosition.decode("pdfpage:x"))
        assertNull(ReadingPosition.decode("cbzpage:x"))
        assertNull(ReadingPosition.decode("cbzpage:-1"))
        assertNull(ReadingPosition.decode("no-pdfpage-prefix"))
        assertNull(ReadingPosition.decode(""))
    }
}
