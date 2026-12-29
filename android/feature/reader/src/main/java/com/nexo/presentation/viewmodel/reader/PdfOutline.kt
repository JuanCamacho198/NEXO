package com.nexo.presentation.viewmodel.reader

import com.nexo.domain.model.ReadingPosition

/**
 * One entry of a PDF's own outline (its `/Outlines` tree), resolved by the pdf.js
 * bridge into something a reader can jump to.
 *
 * @param title The outline's own label, as the document wrote it.
 * @param depth 0 for a top-level entry, +1 per nesting level. It comes from how
 * deep the entry sits in the outline, so a skipped parent does not flatten its
 * children.
 * @param page **1-based**, the same convention every PDF.js page number uses.
 */
data class PdfOutlineEntry(
    val title: String,
    val depth: Int,
    val page: Int,
)

/**
 * The chapter list a PDF reader navigates by.
 *
 * A PDF has no reading order to jump into, only pages, so a PDF TOC row carries
 * its destination in its href as `pdfpage:N` — **N is 0-based**, the same
 * convention bookmarks already use (`BookmarkManager` writes `pdfpage:$n` for
 * page `n + 1`, and the reader restores it through `pdfStartPageIndex`).
 *
 * PDF.js reports pages 1-based: outline entries ([PdfOutlineEntry.page]) and the
 * bridge's `page` message. The conversion to the 0-based href happens here and
 * nowhere else; `ReadingNavigator` reads the index back with [pageIndexFrom] and
 * the `+ 1` the viewer needs happens once, in `PdfJsReaderContent`.
 */
object PdfChapters {
    /** The href of the chapter that starts on the 0-based page [pageIndex]. */
    fun hrefFor(pageIndex: Int): String = ReadingPosition.PdfPage(pageIndex).encode()

    /**
     * The 0-based page index an href points at, or null when it is not a PDF page
     * href at all (an EPUB resource href, for instance).
     */
    fun pageIndexFrom(href: String): Int? =
        when (val position = ReadingPosition.decode(href)) {
            is ReadingPosition.PdfPage -> position.pageIndex.takeIf { it >= 0 }
            is ReadingPosition.CbzPage, is ReadingPosition.EpubCfi, is ReadingPosition.ReadiumHref, is ReadingPosition.AudioPosition, null -> null
        }

    /** The outline as chapter rows, in outline order, each pointing at its page. */
    fun fromOutline(entries: List<PdfOutlineEntry>): List<BookChapter> =
        entries.mapNotNull { entry ->
            val pageIndex = (entry.page - 1).takeIf { it >= 0 } ?: return@mapNotNull null
            BookChapter(
                index = pageIndex,
                id = hrefFor(pageIndex),
                title = entry.title,
                href = hrefFor(pageIndex),
                depth = entry.depth.coerceAtLeast(0),
            )
        }

    /**
     * One row per page, titled "Page N" — the same label the bookmark list gives a
     * page. A PDF without an outline has no chapter structure to show, and an empty
     * TOC button is worse than an honest page list.
     */
    fun pageFallback(totalPages: Int): List<BookChapter> =
        (0 until totalPages.coerceAtLeast(0)).map { pageIndex ->
            BookChapter(
                index = pageIndex,
                id = hrefFor(pageIndex),
                title = "Page ${pageIndex + 1}",
                href = hrefFor(pageIndex),
                depth = 0,
            )
        }

    /**
     * The position of the entry covering [pageIndex]: the last page chapter that
     * starts at or before it. Null when no chapter is a page href, so a caller can
     * keep the index it already had.
     */
    fun indexForPage(
        chapters: List<BookChapter>,
        pageIndex: Int,
    ): Int? {
        var match: Int? = null
        chapters.forEachIndexed { position, chapter ->
            val chapterPage = pageIndexFrom(chapter.href) ?: return@forEachIndexed
            if (chapterPage <= pageIndex) match = position
        }
        return match
    }
}
