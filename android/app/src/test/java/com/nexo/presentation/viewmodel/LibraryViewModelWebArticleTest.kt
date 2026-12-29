package com.nexo.presentation.viewmodel

import app.cash.turbine.test
import com.nexo.data.remote.supabase.SupabaseBookCatalogSync
import com.nexo.data.remote.sync.DriveSyncState
import com.nexo.data.remote.sync.SyncService
import com.nexo.domain.model.Book
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.usecase.GetBookProgressUseCase
import com.nexo.domain.usecase.ImportEpubBookUseCase
import com.nexo.domain.webarticle.SaveWebArticleRequest
import com.nexo.domain.webarticle.SaveWebArticleUseCase
import com.nexo.domain.webarticle.WebArticleErrorCode
import com.nexo.domain.webarticle.WebArticleException
import com.nexo.domain.webarticle.WebArticleRepository
import com.nexo.presentation.viewmodel.library.SaveWebArticleUiState
import com.nexo.testutil.FakeStringResolver
import com.nexo.testutil.MainDispatcherRule
import com.nexo.testutil.activeUserProviderFor
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelWebArticleTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun buildViewModel(
        webArticleRepository: WebArticleRepository,
        dispatcher: TestDispatcher,
        anonymous: Boolean = false,
    ): LibraryViewModel {
        val libraryRepository = mockk<LibraryRepository>(relaxed = true)
        every { libraryRepository.observeLibrary(any()) } returns flowOf(emptyList())
        every { libraryRepository.observeTotalReadingTime(any()) } returns flowOf(0L)
        every { libraryRepository.observeReadingTimeByBook(any()) } returns flowOf(emptyMap())

        val syncService = mockk<SyncService>(relaxed = true)
        every { syncService.syncState } returns MutableStateFlow(DriveSyncState.Disabled)

        val catalogSync = catalogSync()

        val activeUser =
            if (anonymous) {
                activeUserProviderFor(userId = null)
            } else {
                activeUserProviderFor()
            }

        return LibraryViewModel(
            libraryRepository = libraryRepository,
            importEpubBookUseCase = ImportEpubBookUseCase(libraryRepository),
            syncService = syncService,
            stringResolver = FakeStringResolver(),
            catalogSync = catalogSync,
            mainDispatcher = dispatcher,
            readerRepository = mockk<ReaderRepository>(relaxed = true),
            getBookProgressUseCase = mockk<GetBookProgressUseCase>(relaxed = true),
            activeUser = activeUser,
            saveWebArticleUseCase = SaveWebArticleUseCase(webArticleRepository),
        )
    }

    /**
     * Terminates [CatalogPollingHolder]'s safety-net loop on the second poll
     * so `advanceUntilIdle()` does not spin forever advancing virtual time.
     */
    private fun catalogSync(): SupabaseBookCatalogSync {
        val sync = mockk<SupabaseBookCatalogSync>(relaxed = false)
        every { sync.remoteCatalogChanges } returns MutableSharedFlow()
        var callCount = 0
        coEvery { sync.getDownloadableBooks() } answers {
            callCount++
            if (callCount >= 2) throw CancellationException("test stop")
            Result.success(emptyList())
        }
        return sync
    }

    @Test
    fun `submitSaveWebArticle saves article, closes dialog, and emits openWebArticleEvents`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val expectedBook =
                Book(
                    id = "web-book-1",
                    title = "Saved Article",
                    author = "Ada Lovelace",
                    coverPath = null,
                    filePath = "/files/books/web-book-1.epub",
                    format = "epub",
                    updatedAtEpochMillis = 1L,
                )
            var capturedRequest: SaveWebArticleRequest? = null
            val viewModel =
                buildViewModel(
                    webArticleRepository =
                        object : WebArticleRepository {
                            override suspend fun saveArticle(
                                userId: String,
                                request: SaveWebArticleRequest,
                            ): Result<Book> {
                                capturedRequest = request
                                return Result.success(expectedBook)
                            }
                        },
                    dispatcher = dispatcher,
                )

            viewModel.openWebArticleEvents.test {
                viewModel.openSaveWebArticleDialog("http://example.com/post")
                viewModel.onWebArticleIncludeImagesChanged(false)
                viewModel.submitSaveWebArticle()

                assertTrue(viewModel.webArticleState.value is SaveWebArticleUiState.Saving)
                advanceUntilIdle()

                assertEquals(SaveWebArticleUiState.Hidden, viewModel.webArticleState.value)
                assertEquals(expectedBook, awaitItem())
                assertEquals("https://example.com/post", capturedRequest?.url)
                assertEquals(false, capturedRequest?.includeImages)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `shows immediate validation error for invalid url and preserves typed failure from repository`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val viewModel =
                buildViewModel(
                    webArticleRepository =
                        object : WebArticleRepository {
                            override suspend fun saveArticle(
                                userId: String,
                                request: SaveWebArticleRequest,
                            ): Result<Book> =
                                Result.failure(
                                    WebArticleException(
                                        WebArticleErrorCode.BLOCKED_ADDRESS,
                                        "blocked",
                                    ),
                                )
                        },
                    dispatcher = dispatcher,
                )

            viewModel.openSaveWebArticleDialog()
            viewModel.onWebArticleUrlChanged("javascript:alert(1)")
            val invalidState = viewModel.webArticleState.value as SaveWebArticleUiState.Editing
            assertEquals(WebArticleErrorCode.INVALID_URL, invalidState.errorCode)

            viewModel.onWebArticleUrlChanged("https://127.0.0.1/internal")
            viewModel.submitSaveWebArticle()
            advanceUntilIdle()

            val failedState = viewModel.webArticleState.value as SaveWebArticleUiState.Editing
            assertEquals(WebArticleErrorCode.BLOCKED_ADDRESS, failedState.errorCode)
        }

    @Test
    fun `anonymous user receives ANONYMOUS_USER error without calling repository`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var called = false
            val viewModel =
                buildViewModel(
                    webArticleRepository =
                        object : WebArticleRepository {
                            override suspend fun saveArticle(
                                userId: String,
                                request: SaveWebArticleRequest,
                            ): Result<Book> {
                                called = true
                                error("should not run")
                            }
                        },
                    dispatcher = dispatcher,
                    anonymous = true,
                )

            viewModel.openSaveWebArticleDialog("https://example.com/essay")
            viewModel.submitSaveWebArticle()
            advanceUntilIdle()

            val state = viewModel.webArticleState.value as SaveWebArticleUiState.Editing
            assertEquals(WebArticleErrorCode.ANONYMOUS_USER, state.errorCode)
            assertEquals(false, called)
        }
}
