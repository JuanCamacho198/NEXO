package com.nexo.presentation.viewmodel.reader

import com.nexo.domain.model.BookFormat

/**
 * The engine that opens, renders, navigates and searches a book.
 *
 * Every place the reader behaves differently per engine branches with an exhaustive
 * `when` over this enum, so a new format is one line in [readerEngine] and a new engine
 * is one entry here that the compiler then demands everywhere.
 */
enum class ReaderEngine {
    /**
     * Fixed pages addressed by a 0-based index, rendered and searched by the PDF.js
     * viewer (or by Readium's PDF navigator when `PdfJsSpike` is rolled back).
     */
    PDF_JS,

    /** A Readium `Publication` with a reading order, searched through Readium's search service. */
    READIUM,

    /** Native Compose image viewer for `.cbz` comic/manga archives backed by Coil 3. */
    CBZ,
}

val BookFormat.readerEngine: ReaderEngine
    get() =
        when (this) {
            BookFormat.EPUB -> ReaderEngine.READIUM
            BookFormat.PDF -> ReaderEngine.PDF_JS
            BookFormat.CBZ -> ReaderEngine.CBZ
            BookFormat.AUDIOBOOK -> error("audiobook playback engine is not implemented yet")
        }
