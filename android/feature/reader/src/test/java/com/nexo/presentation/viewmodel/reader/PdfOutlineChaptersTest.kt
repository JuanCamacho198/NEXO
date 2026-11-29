package com.nexo.presentation.viewmodel.reader

import android.app.Application
import android.util.Log
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.repository.ReadingStatsRepository
import com.nexo.domain.usecase.UpdateReadingProgressUseCase
import com.nexo.testutil.MainDispatcherRule
import com.nexo.testutil.activeUserProviderFor
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * A PDF's table of contents: the outline the bridge resolved becomes the shared
 * chapter list, and a row tap reaches the page it names.
 *
 * The navigation requests recorded here are the **0-based** page indexes the
 * navigator hands to the WebView; `PdfJsReaderContent` adds the 1 the viewer wants
 * (`window.nexoGoToPage(pageIndex + 1)`), exactly where the 1-based/0-based split
 * is documented.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PdfOutlineChaptersTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val useCase = mockk<UpdateReadingProgressUseCase>(relaxed = true)
    private val navigations = mutableListOf<Int>()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        coEvery { useCase(any(), any(), any(), any(), any()) } returns Unit
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `outline entries become chapters with zero based page hrefs`() {
        val chapters =
            PdfChapters.fromOutline(
                listOf(
                    PdfOutlineEntry("Part I", depth = 0, page = 2),
                    PdfOutlineEntry("Chapter 1", depth = 1, page = 3),
                    PdfOutlineEntry("1.1 Detail", depth = 2, page = 4),
                ),
            )

        assertEquals(listOf(0, 1, 2), chapters.map { it.depth })
        assertEquals(listOf("Part I", "Chapter 1", "1.1 Detail"), chapters.map { it.title })
        // 1-based outline page -> 0-based `pdfpage:N`, the bookmark convention.
        assertEquals(listOf("pdfpage:1", "pdfpage:2", "pdfpage:3"), chapters.map { it.href })
    }

    @Test
    fun `an entry with no usable page is not turned into a chapter`() {
        val chapters =
            PdfChapters.fromOutline(
                listOf(
                    PdfOutlineEntry("Nowhere", depth = 0, page = 0),
                    PdfOutlineEntry("Real", depth = 0, page = 5),
                ),
            )

        assertEquals(listOf("Real"), chapters.map { it.title })
    }

    @Test
    fun `tapping an outline row requests the page the entry points at`() =
        runTest {
            val holder = openPdf(testScheduler, this, pages = 12)
            holder.onPdfOutline(
                listOf(
                    PdfOutlineEntry("Cover", depth = 0, page = 1),
                    PdfOutlineEntry("Chapter 1", depth = 0, page = 3),
                    PdfOutlineEntry("Chapter 3", depth = 0, page = 9),
                ),
            )

            // "Chapter 3" starts on 1-based page 9: index 2 in the sheet.
            holder.goToChapter(2)
            advanceUntilIdle()

            assertEquals("one page request, 0-based index for the viewer", listOf(8), navigations)
            assertEquals(8, holder.state.value.currentPdfPage)
            assertEquals(2, holder.state.value.currentChapterIndex)
            assertEquals(
                "pdfpage:8",
                holder.state.value.chapters[2]
                    .href,
            )
        }

    @Test
    fun `outline rows keep their nesting in the sheet model`() =
        runTest {
            val holder = openPdf(testScheduler, this, pages = 12)
            holder.onPdfOutline(
                listOf(
                    PdfOutlineEntry("Part I", depth = 0, page = 2),
                    PdfOutlineEntry("Chapter 1", depth = 1, page = 3),
                    PdfOutlineEntry("Part II", depth = 0, page = 8),
                ),
            )

            assertEquals(
                listOf(0, 1, 0),
                holder.state.value.chapters
                    .map { it.depth },
            )
            assertEquals(
                "outline order is the sheet order",
                listOf("Part I", "Chapter 1", "Part II"),
                holder.state.value.chapters
                    .map { it.title },
            )
        }

    @Test
    fun `a pdf without an outline gets one row per page instead of an empty sheet`() =
        runTest {
            val holder = openPdf(testScheduler, this, pages = 4)
            holder.onPdfOutline(emptyList())

            val chapters = holder.state.value.chapters
            assertEquals(4, chapters.size)
            assertEquals(listOf("Page 1", "Page 2", "Page 3", "Page 4"), chapters.map { it.title })
            assertEquals(listOf(0, 1, 2, 3), chapters.map { it.index })
            assertEquals("a page list is flat", setOf(0), chapters.map { it.depth }.toSet())
            assertEquals("pdfpage:3", chapters[3].href)

            holder.goToChapter(3)
            advanceUntilIdle()

            assertEquals(listOf(3), navigations)
            assertEquals(3, holder.state.value.currentPdfPage)
        }

    @Test
    fun `a reported page moves the toc marker to the row that covers it`() =
        runTest {
            val holder = openPdf(testScheduler, this, pages = 12)
            holder.onPdfOutline(
                listOf(
                    PdfOutlineEntry("Cover", depth = 0, page = 1),
                    PdfOutlineEntry("Chapter 1", depth = 0, page = 3),
                    PdfOutlineEntry("Chapter 2", depth = 0, page = 9),
                ),
            )

            // 0-based 6 is 1-based page 7: inside Chapter 1 (page 3), before Chapter 2.
            holder.onPdfPageReported(pageIndex = 6, totalPages = 12)

            assertEquals(1, holder.state.value.currentChapterIndex)
        }

    @Test
    fun `an outline arriving later opens the sheet at the page being read`() =
        runTest {
            val holder = openPdf(testScheduler, this, pages = 12)
            holder.onPdfPageReported(pageIndex = 8, totalPages = 12)
            holder.onPdfOutline(
                listOf(
                    PdfOutlineEntry("Cover", depth = 0, page = 1),
                    PdfOutlineEntry("Chapter 1", depth = 0, page = 3),
                    PdfOutlineEntry("Chapter 2", depth = 0, page = 9),
                ),
            )

            assertEquals(2, holder.state.value.currentChapterIndex)
        }

    @Test
    fun `non page hrefs belong to the epub path`() {
        assertNull(PdfChapters.pageIndexFrom("chapter1.xhtml"))
        assertNull(PdfChapters.pageIndexFrom("chapter1.xhtml#s2"))
        assertNull(PdfChapters.pageIndexFrom("pdfpage:"))
        assertNull(PdfChapters.pageIndexFrom("pdfpage:-2"))
        assertEquals(4, PdfChapters.pageIndexFrom("pdfpage:4"))
        assertNull(
            PdfChapters.indexForPage(
                listOf(BookChapter(index = 0, id = "c1", title = "One", href = "chapter1.xhtml")),
                pageIndex = 3,
            ),
        )
    }

    @Test
    fun `page fallback of an unknown document is empty`() {
        assertTrue(PdfChapters.pageFallback(0).isEmpty())
        assertTrue(PdfChapters.pageFallback(-3).isEmpty())
    }

    private fun openPdf(
        scheduler: TestCoroutineScheduler,
        scope: CoroutineScope,
        pages: Int,
    ): ReaderLifecycleStateHolder {
        val holder =
            ReaderLifecycleStateHolder(
                application = mockk<Application>(relaxed = true),
                readerRepository = mockk<ReaderRepository>(relaxed = true),
                updateReadingProgressUseCase = useCase,
                readingStatsRepository = mockk<ReadingStatsRepository>(relaxed = true),
                activeUser = activeUserProviderFor(),
                scope = scope,
                onChapterChanged = {},
                onErrorEvent = {},
                onNavigateToPdfPage = { navigations += it },
                mainDispatcher = StandardTestDispatcher(scheduler),
            )
        holder.loadBook("book1", "/path/book.pdf", "pdf")
        holder.onPdfDocumentLoaded(pages)
        return holder
    }
}
