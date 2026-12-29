package com.nexo.presentation.viewmodel

import com.nexo.domain.cover.BookCoverEnricher
import com.nexo.domain.cover.FindBookCoverResult
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookCollection
import com.nexo.domain.model.ReadingProgress
import com.nexo.domain.repository.CollectionRepository
import com.nexo.domain.repository.LibraryRepository
import com.nexo.testutil.MainDispatcherRule
import com.nexo.testutil.TEST_USER_ID
import com.nexo.testutil.activeUserProviderFor
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BookDetailViewModelTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    private val library = mockk<LibraryRepository>(relaxed = true)
    private val collections = mockk<CollectionRepository>(relaxed = true)
    private val memberIds = MutableStateFlow(setOf("c1"))
    private var spine: List<String> = emptyList()
    private val reading = BookCollection(id = "c1", name = "Reading list")
    private val other = BookCollection(id = "c2", name = "Favorites")

    private fun book(
        format: String = "epub",
        chapters: Int? = 10,
        pages: Int? = 200,
        progress: Float = 0f,
    ) = Book(
        id = "b1",
        title = "Dune",
        author = null,
        coverPath = null,
        filePath = "/x",
        format = format,
        totalPages = pages,
        chapterCount = chapters,
        updatedAtEpochMillis = 1L,
        progressPercentage = progress,
    )

    private fun progress(
        percentage: Float,
        page: Int? = null,
        locator: String? = null,
    ) = ReadingProgress("p", "b1", "cfi", percentage, page, 5_000L, locator)

    private fun viewModel(
        book: Book,
        progress: ReadingProgress?,
        minutes: Long? = null,
        bookCoverEnricher: BookCoverEnricher? = null,
    ): BookDetailViewModel {
        every { library.observeBookById("b1", TEST_USER_ID) } returns flowOf(book)
        every { library.observeProgressForBook("b1", TEST_USER_ID) } returns flowOf(progress)
        every { library.observeReadingTimeByBook(TEST_USER_ID) } returns flowOf(minutes?.let { mapOf("b1" to it) } ?: emptyMap())
        every { collections.observeCollections(TEST_USER_ID) } returns flowOf(listOf(reading, other))
        every { collections.observeCollectionIdsForBook("b1", TEST_USER_ID) } returns memberIds
        return BookDetailViewModel(
            bookId = "b1",
            libraryRepository = library,
            collectionRepository = collections,
            activeUser = activeUserProviderFor(),
            spineHrefs = { spine },
            bookCoverEnricher = bookCoverEnricher,
        )
    }

    @Test
    fun zeroProgressShowsNotStarted() {
        val state = viewModel(book(), null).uiState.value
        assertEquals(ProgressBlockState.NotStarted, state.progressBlock)
    }

    @Test
    fun partialProgressWithChaptersAndTime() {
        val block = viewModel(book(), progress(40f), minutes = 135L).uiState.value.progressBlock as ProgressBlockState.Started
        assertEquals(40, block.percent)
        assertNull(block.chapter)
        assertEquals(10, block.chapterCount)
        assertEquals(135L, block.minutesRead)
        assertEquals(5_000L, block.lastReadEpochMillis)
        assertNull(block.page)
    }

    @Test
    fun unknownChaptersAreOmitted() {
        val block = viewModel(book(chapters = null), progress(40f)).uiState.value.progressBlock as ProgressBlockState.Started
        assertNull(block.chapter)
        assertNull(block.chapterCount)
        assertNull(block.minutesRead)
    }

    @Test
    fun pdfShowsRealPage() {
        val block = viewModel(book(format = "pdf", chapters = null), progress(25f, page = 51)).uiState.value.progressBlock as ProgressBlockState.Started
        assertEquals(51, block.page)
        assertEquals(200, block.totalPages)
    }

    @Test
    fun finishedBookIsAtLastChapter() {
        spine = (1..10).map { "OEBPS/ch$it.xhtml" }
        val block = viewModel(book(), progress(100f, locator = """{"href":"OEBPS/ch10.xhtml"}""")).uiState.value.progressBlock as ProgressBlockState.Started
        assertEquals(100, block.percent)
        assertEquals(10, block.chapter)
    }

    @Test
    fun bookCollectionsAreOnlyTheOnesTheBookIsIn() {
        val state = viewModel(book(), null).uiState.value
        assertEquals(listOf(reading), state.bookCollections)
        assertEquals(listOf(reading, other), state.allCollections)
    }

    @Test
    fun toggleAddsAndRemoves() {
        val vm = viewModel(book(), null)
        vm.toggleCollection(other, add = true)
        vm.toggleCollection(reading, add = false)
        coVerify { collections.addBook("c2", "b1", TEST_USER_ID) }
        coVerify { collections.removeBook("c1", "b1", TEST_USER_ID) }
    }

    @Test
    fun createFilesBookInNewCollection() {
        coEvery { collections.create("New", null, TEST_USER_ID) } returns "c9"
        viewModel(book(), null).createCollection("New")
        coVerify { collections.addBook("c9", "b1", TEST_USER_ID) }
    }

    @Test
    fun removeMarksStateRemoved() {
        coEvery { library.deleteBookLocalOnly("b1", TEST_USER_ID) } returns Result.success(Unit)
        val vm = viewModel(book(), null)
        assertFalse(vm.uiState.value.removed)
        vm.removeFromLibrary()
        assertTrue(vm.uiState.value.removed)
    }

    private fun tenChapters() = (1..10).map { "OEBPS/ch$it.xhtml" }

    @Test
    fun resolvedLocatorGivesRealChapter() {
        spine = tenChapters()
        val locator = """{"href":"OEBPS/ch7.xhtml","type":"application/xhtml+xml"}"""
        val block = viewModel(book(), progress(40f, locator = locator)).uiState.value.progressBlock as ProgressBlockState.Started
        assertEquals(7, block.chapter)
        assertEquals(10, block.chapterCount)
    }

    @Test
    fun fragmentHrefIsIgnored() {
        spine = tenChapters()
        val locator = """{"href":"OEBPS\/ch3.xhtml#sec-2"}"""
        val block = viewModel(book(), progress(40f, locator = locator)).uiState.value.progressBlock as ProgressBlockState.Started
        assertEquals(3, block.chapter)
    }

    @Test
    fun unresolvableLocatorKeepsTotalOnly() {
        spine = tenChapters()
        val locator = """{"href":"OEBPS/missing.xhtml"}"""
        val block = viewModel(book(), progress(40f, locator = locator)).uiState.value.progressBlock as ProgressBlockState.Started
        assertNull(block.chapter)
        assertEquals(10, block.chapterCount)
    }

    @Test
    fun spineSizeMismatchDoesNotGuess() {
        spine = tenChapters().take(9)
        val locator = """{"href":"OEBPS/ch2.xhtml"}"""
        val block = viewModel(book(), progress(40f, locator = locator)).uiState.value.progressBlock as ProgressBlockState.Started
        assertNull(block.chapter)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun findCoverEmitsUpdatedNotFoundAndFailedOutcomes() =
        runTest {
            val enricher = mockk<BookCoverEnricher>()
            coEvery { enricher.findAndSaveCover("b1", TEST_USER_ID, "Dune", null, null) } returnsMany
                listOf(
                    Result.success(FindBookCoverResult.Updated("/covers/b1.jpg")),
                    Result.success(FindBookCoverResult.NotFound),
                    Result.failure(IllegalStateException("network")),
                )

            val vm = viewModel(book(), null, bookCoverEnricher = enricher)
            val events = mutableListOf<BookDetailCoverEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.coverEvents.collect { events.add(it) } }

            vm.findCover()
            vm.findCover()
            vm.findCover()

            assertFalse(vm.uiState.value.isFindingCover)
            assertEquals(
                listOf(BookDetailCoverEvent.Updated, BookDetailCoverEvent.NotFound, BookDetailCoverEvent.Failed),
                events,
            )
            job.cancel()
        }
}
