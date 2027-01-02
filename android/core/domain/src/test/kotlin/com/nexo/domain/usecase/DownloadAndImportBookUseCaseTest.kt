package com.nexo.domain.usecase

import com.nexo.domain.model.Book
import com.nexo.domain.model.BookImportRequest
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogDownloadOption
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.CatalogFileSource
import com.nexo.domain.model.DriveFilename
import com.nexo.domain.model.DuplicateBookException
import com.nexo.domain.repository.LibraryRepository
import com.nexo.testutil.TEST_BUILTIN_GUTENDEX
import com.nexo.testutil.TEST_USER_ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Regression evidence for the download → import bridge: duplicate pre-check,
 * ordered progress, partial-file cleanup, cancellation and duplicate mapping.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadAndImportBookUseCaseTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun catalogBook(id: String = "gutendex:1342") =
        CatalogBook(
            id = id,
            provider = TEST_BUILTIN_GUTENDEX,
            title = "Pride and Prejudice",
            authors = listOf("Jane Austen"),
            coverUrl = null,
            languages = listOf("en"),
            subjects = emptyList(),
            downloadUrl = "https://www.gutenberg.org/ebooks/1342.epub",
        )

    private fun importedBook() =
        Book(
            id = "book-1",
            title = "Pride and Prejudice",
            author = "Jane Austen",
            coverPath = null,
            filePath = "/data/books/book-1.epub",
            format = "epub",
            updatedAtEpochMillis = 0L,
        )

    private class FakeDownloader(
        private val payload: ByteArray = "PK\u0003\u0004epub-bytes".toByteArray(),
        private val failAtChunk: Int? = null,
        private val hangAfterFirstChunk: Boolean = false,
    ) : CatalogFileSource {
        var invocations = 0
            private set
        val destinations = mutableListOf<File>()

        override suspend fun download(
            url: String,
            destination: File,
            onProgress: (Long, Long?) -> Unit,
        ) {
            invocations++
            destinations += destination
            destination.parentFile?.mkdirs()
            val chunkSize = 4
            var written = 0
            var chunks = 0
            while (written < payload.size) {
                chunks++
                if (failAtChunk != null && chunks > failAtChunk) {
                    throw CatalogException(CatalogErrorCode.NETWORK_ERROR, "stream failed")
                }
                val end = minOf(written + chunkSize, payload.size)
                destination.appendBytes(payload.copyOfRange(written, end))
                written = end
                onProgress(written.toLong(), payload.size.toLong())
                if (hangAfterFirstChunk && chunks == 1) awaitCancellation()
            }
        }
    }

    private fun useCase(
        downloader: CatalogFileSource,
        importUseCase: ImportEpubBookUseCase,
        repo: LibraryRepository,
        tempDir: File,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        simpleFormatPackager: SimpleFormatPackager? = null,
        zipFormatDetector: ((File) -> com.nexo.domain.model.BookFormat?)? = null,
    ) = DownloadAndImportBookUseCase(
        downloader = downloader,
        importEpubBookUseCase = importUseCase,
        libraryRepository = repo,
        tempDir = tempDir,
        booksDir = File(tempDir.parentFile, "books"),
        ioDispatcher = dispatcher,
        simpleFormatPackager = simpleFormatPackager,
        zipFormatDetector = zipFormatDetector,
    )

    @Test
    fun duplicatePreCheck_emitsDuplicate_andNeverDownloads() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = mockk<LibraryRepository>()
            coEvery { repo.findBookByTitleAndAuthor(any(), any(), any()) } returns importedBook()
            coEvery { repo.findOwned(any()) } returns null
            val downloader = FakeDownloader()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            val tempDir = tempFolder.newFolder("catalog")

            val states = useCase(downloader, importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()

            assertTrue(states.last() is DownloadImportState.Duplicate)
            assertEquals(0, downloader.invocations)
            coVerify(exactly = 0) { importUseCase.invoke(any(), any(), any()) }
        }

    @Test
    fun blankUserId_failsWithoutDownloadingOrImporting() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = mockk<LibraryRepository>()
            val downloader = FakeDownloader()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            val tempDir = tempFolder.newFolder("catalog")

            val states = useCase(downloader, importUseCase, repo, tempDir, dispatcher)("", catalogBook()).toList()

            assertTrue(states.last() is DownloadImportState.Failure)
            assertEquals(0, downloader.invocations)
            coVerify(exactly = 0) { importUseCase.invoke(any(), any(), any()) }
        }

    @Test
    fun ownedItemPreCheck_emitsDuplicate_andNeverTouchesTheNetwork() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = mockk<LibraryRepository>()
            val expectedOwned = importedBook().copy(sourceItemId = "gutendex:1342")
            // Title/author differ from the library copy: only the item id proves ownership.
            coEvery { repo.findBookByTitleAndAuthor(any(), any(), any()) } returns null
            coEvery { repo.findOwned(any()) } returns expectedOwned
            val downloader = FakeDownloader()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            val tempDir = tempFolder.newFolder("catalog")

            val states = useCase(downloader, importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()

            val duplicate = states.last() as? DownloadImportState.Duplicate
            assertTrue(duplicate != null)
            assertEquals(expectedOwned, duplicate?.existing)
            assertTrue(states.none { it is DownloadImportState.Failure })
            assertEquals(0, downloader.invocations)
            coVerify(exactly = 0) { importUseCase.invoke(any(), any(), any()) }
            coVerify { repo.findOwned("gutendex:1342") }
        }

    @Test
    fun success_emitsIdleDownloadingImportingSuccess() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = mockk<LibraryRepository>()
            coEvery { repo.findBookByTitleAndAuthor(any(), any(), any()) } returns null
            coEvery { repo.findOwned(any()) } returns null
            val downloader = FakeDownloader()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            coEvery { importUseCase.invoke(any(), any(), any()) } returns Result.success(importedBook())
            val tempDir = tempFolder.newFolder("catalog")

            val states = useCase(downloader, importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()

            assertEquals(DownloadImportState.Idle, states.first())
            assertTrue(states.getOrNull(1) is DownloadImportState.Downloading)
            assertTrue(states.any { it is DownloadImportState.Importing })
            assertTrue(states.last() is DownloadImportState.Success)
            assertTrue(
                states.indexOfFirst { it is DownloadImportState.Importing } <
                    states.indexOfLast { it is DownloadImportState.Success },
            )
        }

    @Test
    fun downloadFailure_emitsFailureWithCode_andDeletesPartFile() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = mockk<LibraryRepository>()
            coEvery { repo.findBookByTitleAndAuthor(any(), any(), any()) } returns null
            coEvery { repo.findOwned(any()) } returns null
            val downloader = FakeDownloader(failAtChunk = 1)
            val importUseCase = mockk<ImportEpubBookUseCase>()
            val tempDir = tempFolder.newFolder("catalog")

            val states = useCase(downloader, importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()

            val failure = states.last()
            assertTrue(failure is DownloadImportState.Failure)
            assertEquals(CatalogErrorCode.NETWORK_ERROR, (failure as DownloadImportState.Failure).error)
            assertTrue(tempDir.listFiles().orEmpty().none { it.name.endsWith(".part") })
            assertTrue(tempDir.listFiles().orEmpty().none { it.name.endsWith(".epub") })
            coVerify(exactly = 0) { importUseCase.invoke(any(), any(), any()) }
        }

    @Test
    fun cancellation_deletesTemp_andIsNotMappedToFailure() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = mockk<LibraryRepository>()
            coEvery { repo.findBookByTitleAndAuthor(any(), any(), any()) } returns null
            coEvery { repo.findOwned(any()) } returns null
            val downloader = FakeDownloader(hangAfterFirstChunk = true)
            val importUseCase = mockk<ImportEpubBookUseCase>()
            val tempDir = tempFolder.newFolder("catalog")

            val states = mutableListOf<DownloadImportState>()
            val job =
                launch(dispatcher) {
                    useCase(downloader, importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).collect {
                        states += it
                    }
                }
            advanceUntilIdle()
            job.cancel()
            job.join()

            assertTrue(states.none { it is DownloadImportState.Failure })
            assertTrue(tempDir.listFiles().orEmpty().none { it.name.endsWith(".part") })
            coVerify(exactly = 0) { importUseCase.invoke(any(), any(), any()) }
        }

    @Test
    fun importFailure_withDuplicateException_mapsToDuplicate() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = mockk<LibraryRepository>()
            coEvery { repo.findBookByTitleAndAuthor(any(), any(), any()) } returns null
            coEvery { repo.findOwned(any()) } returns null
            val downloader = FakeDownloader()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            coEvery { importUseCase.invoke(any(), any(), any()) } returns Result.failure(DuplicateBookException())
            val tempDir = tempFolder.newFolder("catalog")

            val states = useCase(downloader, importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()

            assertTrue(states.last() is DownloadImportState.Duplicate)
            assertTrue(states.none { it is DownloadImportState.Failure })
        }

    @Test
    fun importTimeDuplicate_returnsOwnedBook_andKeepsTheFileItPointsTo() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val libraryFile = File(File(File(tempDir.parentFile, "books"), TEST_USER_ID), "${DriveFilename.canonicalStem(catalogBook().id)}.epub")
            val owned = importedBook().copy(filePath = libraryFile.path)
            val repo = mockk<LibraryRepository>()
            coEvery { repo.findBookByTitleAndAuthor(any(), any(), any()) } returns null
            coEvery { repo.findOwned(any()) } returns null
            coEvery { repo.getBookById("book-1", TEST_USER_ID) } returns owned
            val importUseCase = mockk<ImportEpubBookUseCase>()
            coEvery { importUseCase.invoke(any(), any(), any()) } returns Result.failure(DuplicateBookException(existingBookId = "book-1"))

            val states = useCase(FakeDownloader(), importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()

            assertEquals(owned, (states.last() as DownloadImportState.Duplicate).existing)
            assertTrue(libraryFile.exists())
        }

    private fun repoWithoutTheBook(): LibraryRepository =
        mockk<LibraryRepository>().also { repo ->
            coEvery { repo.findBookByTitleAndAuthor(any(), any(), any()) } returns null
            coEvery { repo.findOwned(any()) } returns null
        }

    private fun libraryFiles(tempDir: File): List<String> = File(File(tempDir.parentFile, "books"), TEST_USER_ID).listFiles().orEmpty().map { it.name }

    @Test
    fun pdfBytes_areImportedAsPdf_whateverTheUrlSays() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            val request = slot<BookImportRequest>()
            val file = slot<File>()
            coEvery { repo.importBookFromPdf(TEST_USER_ID, capture(request), capture(file)) } returns Result.success(importedBook())
            val importUseCase = mockk<ImportEpubBookUseCase>()
            val book = catalogBook("addon:0123456789abcdef:archive:1").copy(provider = "addon:0123456789abcdef", isbn13 = "9780000000002")

            val states =
                useCase(FakeDownloader("%PDF-1.7 body".toByteArray()), importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, book).toList()

            assertTrue(states.last() is DownloadImportState.Success)
            assertEquals(listOf("${DriveFilename.canonicalStem(book.id)}.pdf"), libraryFiles(tempDir))
            assertEquals(file.captured.path, request.captured.sourcePath)
            assertEquals("Pride and Prejudice", request.captured.fallbackTitle)
            assertEquals("0123456789abcdef", request.captured.sourceAddonId)
            assertEquals(book.id, request.captured.sourceItemId)
            assertEquals("9780000000002", request.captured.isbn13)
            assertTrue(tempDir.listFiles().orEmpty().isEmpty())
            coVerify(exactly = 0) { importUseCase.invoke(any(), any(), any()) }
        }

    @Test
    fun epubBytes_areImportedAsEpub_evenFromAPdfUrl() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            coEvery { importUseCase.invoke(any(), any(), any()) } returns Result.success(importedBook())
            val book = catalogBook().copy(downloadUrl = "https://example.org/book.pdf")

            val states = useCase(FakeDownloader(), importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, book).toList()

            assertTrue(states.last() is DownloadImportState.Success)
            assertEquals(listOf("gutendex1342.epub"), libraryFiles(tempDir))
            coVerify(exactly = 0) { repo.importBookFromPdf(any(), any(), any()) }
        }

    @Test
    fun htmlPageServedAsABook_failsAsUnsupportedFormat_andLeavesNothing() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            val importUseCase = mockk<ImportEpubBookUseCase>()

            val states =
                useCase(FakeDownloader("<!DOCTYPE html><html></html>".toByteArray()), importUseCase, repo, tempDir, dispatcher)(
                    TEST_USER_ID,
                    catalogBook(),
                ).toList()

            assertEquals(DownloadImportState.Failure(error = null, unsupportedFormat = true), states.last())
            assertTrue(libraryFiles(tempDir).isEmpty())
            assertTrue(tempDir.listFiles().orEmpty().isEmpty())
            coVerify(exactly = 0) { importUseCase.invoke(any(), any(), any()) }
            coVerify(exactly = 0) { repo.importBookFromPdf(any(), any(), any()) }
        }

    @Test
    fun cbzZipBytes_areDisambiguatedAndImportedAsCbz() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            val request = slot<BookImportRequest>()
            val file = slot<File>()
            val cbzBook = importedBook().copy(format = "cbz", filePath = "/data/books/comic.cbz")
            coEvery { repo.importBookFromCbz(TEST_USER_ID, capture(request), capture(file)) } returns Result.success(cbzBook)
            val importUseCase = mockk<ImportEpubBookUseCase>()

            val states =
                useCase(
                    downloader = FakeDownloader("PK\u0003\u0004cbz-bytes".toByteArray()),
                    importUseCase = importUseCase,
                    repo = repo,
                    tempDir = tempDir,
                    dispatcher = dispatcher,
                    zipFormatDetector = { com.nexo.domain.model.BookFormat.CBZ },
                )(TEST_USER_ID, catalogBook()).toList()

            assertTrue(states.last() is DownloadImportState.Success)
            assertEquals(listOf("gutendex1342.cbz"), libraryFiles(tempDir))
            assertEquals(file.captured.path, request.captured.sourcePath)
            coVerify(exactly = 0) { importUseCase.invoke(any(), any(), any()) }
            coVerify(exactly = 0) { repo.importBookFromPdf(any(), any(), any()) }
        }

    @Test
    fun pdfImportFailure_isNotANetworkError_andLeavesNothing() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            coEvery { repo.importBookFromPdf(any(), any(), any()) } returns Result.failure(IllegalStateException("broken"))

            val states =
                useCase(FakeDownloader("%PDF-1.7".toByteArray()), mockk(), repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()

            val failure = states.last() as DownloadImportState.Failure
            assertNull(failure.error)
            assertFalse(failure.unsupportedFormat)
            assertTrue(libraryFiles(tempDir).isEmpty())
        }

    @Test
    fun pdfDuplicate_mapsToDuplicate() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            coEvery { repo.importBookFromPdf(any(), any(), any()) } returns Result.failure(DuplicateBookException())

            val states =
                useCase(FakeDownloader("%PDF-1.7".toByteArray()), mockk(), repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()

            assertTrue(states.last() is DownloadImportState.Duplicate)
            assertTrue(libraryFiles(tempDir).isEmpty())
        }

    @Test
    fun duplicatePreCheck_returnsOwnedBook() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = mockk<LibraryRepository>()
            coEvery { repo.findBookByTitleAndAuthor(any(), any(), any()) } returns importedBook()
            coEvery { repo.findOwned(any()) } returns null
            val tempDir = tempFolder.newFolder("catalog")

            val states = useCase(FakeDownloader(), mockk(), repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()

            assertEquals(importedBook(), (states.last() as DownloadImportState.Duplicate).existing)
        }

    @Test
    fun partFileName_isDeterministicPerBookId() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo = mockk<LibraryRepository>()
            coEvery { repo.findBookByTitleAndAuthor(any(), any(), any()) } returns null
            coEvery { repo.findOwned(any()) } returns null
            val downloader = FakeDownloader()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            coEvery { importUseCase.invoke(any(), any(), any()) } returns Result.success(importedBook())
            val tempDir = tempFolder.newFolder("catalog")

            useCase(downloader, importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()
            useCase(downloader, importUseCase, repo, tempDir, dispatcher)(TEST_USER_ID, catalogBook()).toList()

            val names = downloader.destinations.map { it.name }
            assertEquals(2, names.size)
            assertEquals(names[0], names[1])
            assertTrue(names[0].endsWith(".part"))
            assertTrue(names[0].startsWith("gutendex1342"))
        }

    @Test
    fun selectedTxtOption_packagesToEpubAndImportsWithProvenance() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            val request = slot<BookImportRequest>()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            coEvery { importUseCase.invoke(TEST_USER_ID, capture(request), any()) } returns Result.success(importedBook())
            var packagedFormat: String? = null
            var packagedTitle: String? = null
            val packager =
                SimpleFormatPackager { sourceFile, format, fallbackTitle, outputFile ->
                    packagedFormat = format
                    packagedTitle = fallbackTitle
                    assertTrue(sourceFile.readText().contains("Chapter 1"))
                    outputFile.writeBytes("PK\u0003\u0004packaged-epub".toByteArray())
                }
            val txtOption =
                CatalogDownloadOption(
                    format = "txt",
                    url = "https://www.gutenberg.org/ebooks/1342.txt.utf-8",
                    label = "TXT",
                    isRecommended = false,
                )
            val book = catalogBook().copy(isbn13 = "9780141439518", downloadOptions = listOf(txtOption))

            val states =
                useCase(
                    downloader = FakeDownloader("Chapter 1\n\nIt is a truth universally acknowledged.".toByteArray()),
                    importUseCase = importUseCase,
                    repo = repo,
                    tempDir = tempDir,
                    dispatcher = dispatcher,
                    simpleFormatPackager = packager,
                )(TEST_USER_ID, book, txtOption).toList()

            assertTrue(states.last() is DownloadImportState.Success)
            assertEquals("txt", packagedFormat)
            assertEquals("Pride and Prejudice", packagedTitle)
            assertEquals(listOf("gutendex1342.epub"), libraryFiles(tempDir))
            assertTrue(tempDir.listFiles().orEmpty().isEmpty())
            assertEquals("Pride and Prejudice", request.captured.fallbackTitle)
            assertEquals(book.id, request.captured.sourceItemId)
            assertEquals("9780141439518", request.captured.isbn13)
            coVerify(exactly = 0) { repo.importBookFromPdf(any(), any(), any()) }
        }

    @Test
    fun selectedHtmlOption_packagesToEpubAndImports() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            coEvery { importUseCase.invoke(TEST_USER_ID, any(), any()) } returns Result.success(importedBook())
            var packagedFormat: String? = null
            val packager =
                SimpleFormatPackager { _, format, _, outputFile ->
                    packagedFormat = format
                    outputFile.writeBytes("PK\u0003\u0004packaged-html-epub".toByteArray())
                }
            val htmlOption =
                CatalogDownloadOption(
                    format = "html",
                    url = "https://www.gutenberg.org/files/1342/1342-h/1342-h.htm",
                    label = "HTML",
                    isRecommended = false,
                )

            val states =
                useCase(
                    downloader = FakeDownloader("<!DOCTYPE html><html><body><p>Hello</p></body></html>".toByteArray()),
                    importUseCase = importUseCase,
                    repo = repo,
                    tempDir = tempDir,
                    dispatcher = dispatcher,
                    simpleFormatPackager = packager,
                )(TEST_USER_ID, catalogBook(), htmlOption).toList()

            assertTrue(states.last() is DownloadImportState.Success)
            assertEquals("html", packagedFormat)
            assertEquals(listOf("gutendex1342.epub"), libraryFiles(tempDir))
            assertTrue(tempDir.listFiles().orEmpty().isEmpty())
        }

    @Test
    fun packagingFailure_emitsFailureAndLeavesNoOrphanFiles() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            val packager =
                SimpleFormatPackager { _, _, _, _ ->
                    throw IllegalStateException("packaging exploded")
                }
            val txtOption =
                CatalogDownloadOption(
                    format = "txt",
                    url = "https://www.gutenberg.org/ebooks/1342.txt.utf-8",
                    label = "TXT",
                )

            val states =
                useCase(
                    downloader = FakeDownloader("Some text".toByteArray()),
                    importUseCase = importUseCase,
                    repo = repo,
                    tempDir = tempDir,
                    dispatcher = dispatcher,
                    simpleFormatPackager = packager,
                )(TEST_USER_ID, catalogBook(), txtOption).toList()

            val failure = states.last() as DownloadImportState.Failure
            assertNull(failure.error)
            assertFalse(failure.unsupportedFormat)
            assertTrue(libraryFiles(tempDir).isEmpty())
            assertTrue(tempDir.listFiles().orEmpty().isEmpty())
            coVerify(exactly = 0) { importUseCase.invoke(any(), any(), any()) }
        }

    @Test
    fun fb2ZipDownloadWithPkMagic_packagesViaSimpleFormatInsteadOfNativeEpub() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            coEvery { importUseCase.invoke(TEST_USER_ID, any(), any()) } returns Result.success(importedBook())
            var packagedFormat: String? = null
            val packager =
                SimpleFormatPackager { _, format, _, outputFile ->
                    packagedFormat = format
                    outputFile.writeBytes("PK\u0003\u0004packaged-fb2-epub".toByteArray())
                }
            val fb2ZipBook =
                catalogBook().copy(
                    downloadUrl = "https://example.org/books/cossacks.fb2.zip",
                )

            val states =
                useCase(
                    downloader = FakeDownloader("PK\u0003\u0004fake-fb2-zip-bytes".toByteArray()),
                    importUseCase = importUseCase,
                    repo = repo,
                    tempDir = tempDir,
                    dispatcher = dispatcher,
                    simpleFormatPackager = packager,
                )(TEST_USER_ID, fb2ZipBook).toList()

            assertTrue(states.last() is DownloadImportState.Success)
            assertEquals("fb2.zip", packagedFormat)
            assertEquals(listOf("gutendex1342.epub"), libraryFiles(tempDir))
            assertTrue(tempDir.listFiles().orEmpty().isEmpty())
        }

    @Test
    fun selectedMobiOption_packagesToEpubAndImports() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val tempDir = tempFolder.newFolder("catalog")
            val repo = repoWithoutTheBook()
            val importUseCase = mockk<ImportEpubBookUseCase>()
            coEvery { importUseCase.invoke(TEST_USER_ID, any(), any()) } returns Result.success(importedBook())
            var packagedFormat: String? = null
            val packager =
                SimpleFormatPackager { _, format, _, outputFile ->
                    packagedFormat = format
                    outputFile.writeBytes("PK\u0003\u0004packaged-mobi-epub".toByteArray())
                }
            val mobiOption =
                CatalogDownloadOption(
                    format = "mobi",
                    url = "https://example.org/books/1342.mobi",
                    label = "MOBI",
                )

            val states =
                useCase(
                    downloader = FakeDownloader("MOBI-binary-payload".toByteArray()),
                    importUseCase = importUseCase,
                    repo = repo,
                    tempDir = tempDir,
                    dispatcher = dispatcher,
                    simpleFormatPackager = packager,
                )(TEST_USER_ID, catalogBook(), mobiOption).toList()

            assertTrue(states.last() is DownloadImportState.Success)
            assertEquals("mobi", packagedFormat)
            assertEquals(listOf("gutendex1342.epub"), libraryFiles(tempDir))
            assertTrue(tempDir.listFiles().orEmpty().isEmpty())
        }
}
