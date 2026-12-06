package com.nexo.presentation.navigation

import com.nexo.domain.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImportFormatTest {
    @Test
    fun `a supported extension picks its format`() {
        assertEquals(BookFormat.EPUB, importFormatOf("Dune.epub", null))
        assertEquals(BookFormat.PDF, importFormatOf("Scan.PDF", "application/octet-stream"))
    }

    @Test
    fun `the mime type names the format when the name has no supported extension`() {
        assertEquals(BookFormat.EPUB, importFormatOf("imported_book", "application/epub+zip"))
        assertEquals(BookFormat.PDF, importFormatOf("document", "application/pdf"))
    }

    @Test
    fun `pdf wins when either the name or the mime type says pdf`() {
        assertEquals(BookFormat.PDF, importFormatOf("book.epub", "application/pdf"))
        assertEquals(BookFormat.PDF, importFormatOf("book.pdf", "application/epub+zip"))
    }

    @Test
    fun `an unsupported file is rejected instead of imported as epub`() {
        assertNull(importFormatOf("comic.cbz", "application/vnd.comicbook+zip"))
        assertNull(importFormatOf("notes.txt", "text/plain"))
        assertNull(importFormatOf("archive.zip", "application/zip"))
        assertNull(importFormatOf("imported_book", null))
    }

    @Test
    fun `the supported formats label lists every format`() {
        assertEquals("EPUB, PDF", supportedImportFormatsLabel())
    }
}
