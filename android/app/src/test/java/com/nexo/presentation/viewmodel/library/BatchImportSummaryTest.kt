package com.nexo.presentation.viewmodel.library

import com.nexo.domain.model.Book
import com.nexo.domain.model.DrmProtectedBookException
import com.nexo.domain.model.DuplicateBookException
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.usecase.ImportEpubBookUseCase
import com.nexo.presentation.viewmodel.LibraryImportEvent
import com.nexo.testutil.activeUserProviderFor
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

@OptIn(ExperimentalCoroutinesApi::class)
class BatchImportSummaryTest {
    private val enLabels =
        BatchImportSummaryLabels(
            importedOne = "1 imported",
            importedOther = { "$it imported" },
            duplicateOne = "1 already existed",
            duplicateOther = { "$it already existed" },
            drmOne = "1 skipped (DRM)",
            drmOther = { "$it skipped (DRM)" },
            failedOne = "1 failed",
            failedOther = { "$it failed" },
        )

    private val esLabels =
        BatchImportSummaryLabels(
            importedOne = "1 importado",
            importedOther = { "$it importados" },
            duplicateOne = "1 ya existía",
            duplicateOther = { "$it ya existían" },
            drmOne = "1 con DRM omitido",
            drmOther = { "$it con DRM omitidos" },
            failedOne = "1 con error",
            failedOther = { "$it con errores" },
        )

    @Test
    fun `formatBatchImportSummary formats localized plural and singular counts and omits zeroes`() {
        assertEquals(
            "46 imported · 2 already existed · 2 skipped (DRM)",
            formatBatchImportSummary(
                BatchImportCounters(imported = 46, duplicates = 2, drmSkipped = 2, failed = 0),
                enLabels,
            ),
        )
        assertEquals(
            "46 importados · 2 ya existían · 2 con DRM omitidos",
            formatBatchImportSummary(
                BatchImportCounters(imported = 46, duplicates = 2, drmSkipped = 2, failed = 0),
                esLabels,
            ),
        )
        assertEquals(
            "1 imported · 1 already existed · 1 skipped (DRM) · 1 failed",
            formatBatchImportSummary(
                BatchImportCounters(imported = 1, duplicates = 1, drmSkipped = 1, failed = 1),
                enLabels,
            ),
        )
    }

    @Test
    fun `classifyImportError detects direct and wrapped drm and duplicate exceptions`() {
        assertEquals(BatchImportOutcome.DRM_SKIPPED, classifyImportError(DrmProtectedBookException()))
        assertEquals(
            BatchImportOutcome.DRM_SKIPPED,
            classifyImportError(RuntimeException("wrapper", DrmProtectedBookException())),
        )
        assertEquals(BatchImportOutcome.DUPLICATE, classifyImportError(DuplicateBookException("existing-id")))
        assertEquals(BatchImportOutcome.FAILED, classifyImportError(IllegalStateException("corrupt zip")))
    }

    @Test
    fun `importBatch continues past drm duplicate and failed files and emits single summary`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val repository = mockk<LibraryRepository>(relaxed = true)
            coEvery { repository.importBookFromEpub(any(), any(), any()) } returns
                Result.success(
                    Book(
                        id = "b1",
                        title = "Clean Book",
                        author = null,
                        coverPath = null,
                        filePath = "/books/clean.epub",
                        format = "epub",
                        updatedAtEpochMillis = 1L,
                    ),
                )

            val emittedEvents = mutableListOf<LibraryImportEvent>()
            val holder =
                BookImportStateHolder(
                    importEpubBookUseCase = ImportEpubBookUseCase(repository),
                    libraryRepository = repository,
                    activeUser = activeUserProviderFor(),
                    scope = this,
                    onImportEvent = { emittedEvents.add(it) },
                    mainDispatcher = dispatcher,
                )

            holder.importBatch(
                listOf(
                    { executor ->
                        executor
                            .importEpub("/books/a.epub", "A") { ByteArrayInputStream(byteArrayOf(1)) }
                            .fold(onSuccess = { BatchImportOutcome.IMPORTED }, onFailure = ::classifyImportError)
                    },
                    { throw DrmProtectedBookException() },
                    { throw DuplicateBookException("dup-1") },
                    { throw IllegalArgumentException("bad file") },
                    { executor ->
                        executor
                            .importEpub("/books/b.epub", "B") { ByteArrayInputStream(byteArrayOf(2)) }
                            .fold(onSuccess = { BatchImportOutcome.IMPORTED }, onFailure = ::classifyImportError)
                    },
                ),
            )
            advanceUntilIdle()

            assertEquals(BookImportState.Idle, holder.state.value)
            assertEquals(1, emittedEvents.size)
            assertTrue(emittedEvents.first() is LibraryImportEvent.BatchSummary)
            val summary = (emittedEvents.first() as LibraryImportEvent.BatchSummary).counters
            assertEquals(BatchImportCounters(imported = 2, duplicates = 1, drmSkipped = 1, failed = 1), summary)
        }
}
