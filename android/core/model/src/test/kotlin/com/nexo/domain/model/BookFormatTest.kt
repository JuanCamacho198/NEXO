package com.nexo.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookFormatTest {
    @Test
    fun `persisted ids stay the exact lowercase strings`() {
        assertEquals("epub", BookFormat.EPUB.id)
        assertEquals("pdf", BookFormat.PDF.id)
        assertEquals("cbz", BookFormat.CBZ.id)
        assertEquals("audiobook", BookFormat.AUDIOBOOK.id)
    }

    @Test
    fun `cbz declares extension mime and fixed-layout capabilities`() {
        assertEquals("cbz", BookFormat.CBZ.extension)
        assertEquals("application/vnd.comicbook+zip", BookFormat.CBZ.mimeType)
        assertEquals(
            BookFormatCapabilities(layout = BookLayout.FIXED, pageCountIsExact = true, supportsTextSettings = false),
            BookFormat.CBZ.capabilities,
        )
    }

    @Test
    fun `audiobook declares extension mime and audio capabilities`() {
        assertEquals("m4b", BookFormat.AUDIOBOOK.extension)
        assertEquals("audio/mpeg", BookFormat.AUDIOBOOK.mimeType)
        assertEquals(
            BookFormatCapabilities(layout = BookLayout.AUDIO, pageCountIsExact = false, supportsTextSettings = false),
            BookFormat.AUDIOBOOK.capabilities,
        )
    }

    @Test
    fun `fromId parses known ids case-insensitively`() {
        assertEquals(BookFormat.EPUB, BookFormat.fromId("epub"))
        assertEquals(BookFormat.EPUB, BookFormat.fromId("EPUB"))
        assertEquals(BookFormat.PDF, BookFormat.fromId("pdf"))
        assertEquals(BookFormat.PDF, BookFormat.fromId("Pdf"))
        assertEquals(BookFormat.CBZ, BookFormat.fromId("cbz"))
        assertEquals(BookFormat.CBZ, BookFormat.fromId("CBZ"))
    }

    @Test
    fun `fromId returns null for null, blank and unknown ids`() {
        assertNull(BookFormat.fromId(null))
        assertNull(BookFormat.fromId(""))
        assertNull(BookFormat.fromId("cbr"))
        assertNull(BookFormat.fromId("zip"))
    }

    @Test
    fun `fromHeader trusts the bytes, not the name`() {
        assertEquals(BookFormat.EPUB, BookFormat.fromHeader("PK\u0003\u0004mimetype".toByteArray()))
        assertEquals(BookFormat.PDF, BookFormat.fromHeader("%PDF-1.7".toByteArray()))
        assertEquals(BookFormat.PDF, BookFormat.fromHeader(ByteArray(BookFormat.HEADER_BYTES - 5) + "%PDF-".toByteArray()))
    }

    @Test
    fun `fromHeader returns null for anything else`() {
        assertNull(BookFormat.fromHeader(ByteArray(0)))
        assertNull(BookFormat.fromHeader("<!DOCTYPE html><html>".toByteArray()))
        assertNull(BookFormat.fromHeader(ByteArray(BookFormat.HEADER_BYTES) + "%PDF-".toByteArray()))
    }

    @Test
    fun `fromExtension reads the file name's last extension case-insensitively`() {
        assertEquals(BookFormat.EPUB, BookFormat.fromExtension("book.epub"))
        assertEquals(BookFormat.EPUB, BookFormat.fromExtension("My.Book.EPUB"))
        assertEquals(BookFormat.PDF, BookFormat.fromExtension("/storage/scan.PDF"))
        assertEquals(BookFormat.CBZ, BookFormat.fromExtension("manga_vol1.cbz"))
        assertEquals(BookFormat.CBZ, BookFormat.fromExtension("/storage/comic.CBZ"))
    }

    @Test
    fun `fromExtension returns null without a supported extension`() {
        assertNull(BookFormat.fromExtension(null))
        assertNull(BookFormat.fromExtension("book"))
        assertNull(BookFormat.fromExtension("book.cbr"))
        assertNull(BookFormat.fromExtension("book.pdf.tmp"))
    }

    @Test
    fun `fromMimeType parses known mime types case-insensitively`() {
        assertEquals(BookFormat.EPUB, BookFormat.fromMimeType("application/epub+zip"))
        assertEquals(BookFormat.PDF, BookFormat.fromMimeType("application/pdf"))
        assertEquals(BookFormat.PDF, BookFormat.fromMimeType("Application/PDF"))
        assertEquals(BookFormat.CBZ, BookFormat.fromMimeType("application/vnd.comicbook+zip"))
        assertEquals(BookFormat.CBZ, BookFormat.fromMimeType("application/x-cbz"))
    }

    @Test
    fun `fromMimeType returns null for null and unknown mime types`() {
        assertNull(BookFormat.fromMimeType(null))
        assertNull(BookFormat.fromMimeType("application/octet-stream"))
        assertNull(BookFormat.fromMimeType("application/zip"))
    }

    @Test
    fun `epub and pdf declare the capabilities the UI branches on`() {
        assertEquals(
            BookFormatCapabilities(layout = BookLayout.REFLOWABLE, pageCountIsExact = false, supportsTextSettings = true),
            BookFormat.EPUB.capabilities,
        )
        assertEquals(
            BookFormatCapabilities(layout = BookLayout.FIXED, pageCountIsExact = true, supportsTextSettings = false),
            BookFormat.PDF.capabilities,
        )
    }

    @Test
    fun `every format has a distinct id, extension and mime type`() {
        val entries = BookFormat.entries
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        assertEquals(entries.size, entries.map { it.extension.lowercase() }.toSet().size)
        assertEquals(entries.size, entries.map { it.mimeType.lowercase() }.toSet().size)
        entries.forEach { format ->
            assertEquals(format, BookFormat.fromId(format.id))
            assertEquals(format, BookFormat.fromExtension("book.${format.extension}"))
            assertEquals(format, BookFormat.fromMimeType(format.mimeType))
        }
    }
}
