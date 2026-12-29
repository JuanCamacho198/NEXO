package com.nexo.presentation.navigation

import com.nexo.domain.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportFormatTest {
    @Test
    fun `a supported extension picks its format`() {
        assertEquals(ImportSourceFormat.EPUB, importFormatOf("Dune.epub", null))
        assertEquals(ImportSourceFormat.PDF, importFormatOf("Scan.PDF", "application/octet-stream"))
        assertEquals(ImportSourceFormat.CBZ, importFormatOf("OnePiece_01.cbz", "application/octet-stream"))
        assertEquals(ImportSourceFormat.CB7, importFormatOf("Berserk_01.cb7", "application/octet-stream"))
        assertEquals(ImportSourceFormat.CBR, importFormatOf("Akira_01.cbr", "application/octet-stream"))
        assertEquals(ImportSourceFormat.TXT, importFormatOf("notes.txt", null))
        assertEquals(ImportSourceFormat.MARKDOWN, importFormatOf("README.md", "application/octet-stream"))
        assertEquals(ImportSourceFormat.MARKDOWN, importFormatOf("guide.MARKDOWN", "text/plain"))
        assertEquals(ImportSourceFormat.HTML, importFormatOf("article.html", null))
        assertEquals(ImportSourceFormat.HTML, importFormatOf("legacy.htm", "application/octet-stream"))
        assertEquals(ImportSourceFormat.FB2, importFormatOf("novel.fb2", "application/octet-stream"))
        assertEquals(ImportSourceFormat.FB2, importFormatOf("war_and_peace.FB2.ZIP", "application/zip"))
        assertEquals(ImportSourceFormat.MOBI, importFormatOf("classic.mobi", "application/octet-stream"))
        assertEquals(ImportSourceFormat.MOBI, importFormatOf("old_doc.prc", null))
        assertEquals(ImportSourceFormat.AZW3, importFormatOf("kindle_book.azw3", "application/octet-stream"))
    }

    @Test
    fun `the mime type names the format when the name has no supported extension`() {
        assertEquals(ImportSourceFormat.EPUB, importFormatOf("imported_book", "application/epub+zip"))
        assertEquals(ImportSourceFormat.PDF, importFormatOf("document", "application/pdf"))
        assertEquals(ImportSourceFormat.CBZ, importFormatOf("comic", "application/vnd.comicbook+zip"))
        assertEquals(ImportSourceFormat.CBZ, importFormatOf("comic", "application/x-cbz"))
        assertEquals(ImportSourceFormat.CB7, importFormatOf("comic", "application/x-cb7"))
        assertEquals(ImportSourceFormat.CBR, importFormatOf("comic", "application/vnd.comicbook-rar"))
        assertEquals(ImportSourceFormat.TXT, importFormatOf("notes", "text/plain"))
        assertEquals(ImportSourceFormat.TXT, importFormatOf("notes", "text/plain; charset=utf-8"))
        assertEquals(ImportSourceFormat.MARKDOWN, importFormatOf("doc", "text/markdown"))
        assertEquals(ImportSourceFormat.MARKDOWN, importFormatOf("doc", "text/x-markdown"))
        assertEquals(ImportSourceFormat.HTML, importFormatOf("page", "text/html"))
        assertEquals(ImportSourceFormat.HTML, importFormatOf("page", "application/xhtml+xml"))
        assertEquals(ImportSourceFormat.FB2, importFormatOf("book", "application/x-fictionbook+xml"))
        assertEquals(ImportSourceFormat.MOBI, importFormatOf("book", "application/x-mobipocket-ebook"))
        assertEquals(ImportSourceFormat.AZW3, importFormatOf("book", "application/vnd.amazon.mobi8-ebook"))
    }

    @Test
    fun `pdf wins when either the name or the mime type says pdf`() {
        assertEquals(ImportSourceFormat.PDF, importFormatOf("book.epub", "application/pdf"))
        assertEquals(ImportSourceFormat.PDF, importFormatOf("book.pdf", "application/epub+zip"))
    }

    @Test
    fun `an unsupported file is rejected instead of imported as epub`() {
        assertNull(importFormatOf("archive.zip", "application/zip"))
        assertNull(importFormatOf("data.xml", "text/xml"))
        assertNull(importFormatOf("document.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        assertNull(importFormatOf("imported_book", null))
    }

    @Test
    fun `the supported formats label lists every format`() {
        assertEquals("EPUB, PDF, CBZ, CB7, CBR, TXT, MD, HTML, FB2, MOBI, AZW3, MP3, M4B", supportedImportFormatsLabel())
    }

    @Test
    fun `local audiobook files are recognized by extension or mime type`() {
        assertEquals(ImportSourceFormat.MP3, importFormatOf("chapter_01.mp3", "audio/mpeg"))
        assertEquals(ImportSourceFormat.M4B, importFormatOf("Odyssey.m4b", "application/octet-stream"))
        assertEquals(ImportSourceFormat.M4B, importFormatOf("track", "audio/mp4"))
        assertEquals(BookFormat.AUDIOBOOK, ImportSourceFormat.MP3.toNativeBookFormat())
        assertEquals(BookFormat.AUDIOBOOK, ImportSourceFormat.M4B.toNativeBookFormat())
    }

    @Test
    fun `importMimeTypes includes all Wave 1 mime types`() {
        val mimes = importMimeTypes().toSet()
        assertTrue("application/epub+zip" in mimes)
        assertTrue("application/pdf" in mimes)
        assertTrue("application/vnd.comicbook+zip" in mimes)
        assertTrue("application/x-cbz" in mimes)
        assertTrue("text/plain" in mimes)
        assertTrue("text/markdown" in mimes)
        assertTrue("text/x-markdown" in mimes)
        assertTrue("text/html" in mimes)
        assertTrue("application/xhtml+xml" in mimes)
        assertTrue("application/x-fictionbook+xml" in mimes)
        assertTrue("application/x-mobipocket-ebook" in mimes)
        assertTrue("application/vnd.amazon.mobi8-ebook" in mimes)
        assertTrue("application/octet-stream" in mimes)
        assertTrue("application/zip" in mimes)
    }
}
