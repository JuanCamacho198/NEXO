package com.nexo.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookFormatTest {
    @Test
    fun `persisted ids stay the exact lowercase strings`() {
        assertEquals("epub", BookFormat.EPUB.id)
        assertEquals("pdf", BookFormat.PDF.id)
    }

    @Test
    fun `fromId parses known ids case-insensitively`() {
        assertEquals(BookFormat.EPUB, BookFormat.fromId("epub"))
        assertEquals(BookFormat.EPUB, BookFormat.fromId("EPUB"))
        assertEquals(BookFormat.PDF, BookFormat.fromId("pdf"))
        assertEquals(BookFormat.PDF, BookFormat.fromId("Pdf"))
    }

    @Test
    fun `fromId returns null for null, blank and unknown ids`() {
        assertNull(BookFormat.fromId(null))
        assertNull(BookFormat.fromId(""))
        assertNull(BookFormat.fromId("cbz"))
        assertNull(BookFormat.fromId("zip"))
    }

    @Test
    fun `fromExtension reads the file name's last extension case-insensitively`() {
        assertEquals(BookFormat.EPUB, BookFormat.fromExtension("book.epub"))
        assertEquals(BookFormat.EPUB, BookFormat.fromExtension("My.Book.EPUB"))
        assertEquals(BookFormat.PDF, BookFormat.fromExtension("/storage/scan.PDF"))
    }

    @Test
    fun `fromExtension returns null without a supported extension`() {
        assertNull(BookFormat.fromExtension(null))
        assertNull(BookFormat.fromExtension("book"))
        assertNull(BookFormat.fromExtension("book.cbz"))
        assertNull(BookFormat.fromExtension("book.pdf.tmp"))
    }

    @Test
    fun `fromMimeType parses known mime types case-insensitively`() {
        assertEquals(BookFormat.EPUB, BookFormat.fromMimeType("application/epub+zip"))
        assertEquals(BookFormat.PDF, BookFormat.fromMimeType("application/pdf"))
        assertEquals(BookFormat.PDF, BookFormat.fromMimeType("Application/PDF"))
    }

    @Test
    fun `fromMimeType returns null for null and unknown mime types`() {
        assertNull(BookFormat.fromMimeType(null))
        assertNull(BookFormat.fromMimeType("application/octet-stream"))
        assertNull(BookFormat.fromMimeType("application/zip"))
    }
}
