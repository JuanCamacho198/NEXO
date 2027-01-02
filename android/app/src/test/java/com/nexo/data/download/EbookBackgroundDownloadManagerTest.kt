package com.nexo.data.download

import com.nexo.domain.model.Book
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.usecase.DownloadImportState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EbookBackgroundDownloadManagerTest {
    private val sampleCatalogBook =
        CatalogBook(
            id = "gutenberg-1727",
            title = "The Odyssey",
            authors = listOf("Homer"),
            coverUrl = null,
            languages = listOf("en"),
            subjects = emptyList(),
            provider = "gutendex",
            downloadUrl = "https://example.invalid/odyssey.epub",
        )

    private val importedBook =
        Book(
            id = "local-1",
            title = "The Odyssey",
            author = "Homer",
            filePath = "/tmp/odyssey.epub",
            coverPath = null,
            updatedAtEpochMillis = 1_000L,
            format = "EPUB",
        )

    @Test
    fun `catalog download continues after observer cancels and publishes progress then ready notification`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val notifier = RecordingNotifier()
            val managerScope = TestScope(StandardTestDispatcher(testScheduler))
            val manager =
                EbookBackgroundDownloadManager(
                    catalogDownloadFlow = { _, _, _ ->
                        flow {
                            emit(DownloadImportState.Downloading(500L, 1_000L))
                            gate.await()
                            emit(DownloadImportState.Importing)
                            emit(DownloadImportState.Success(importedBook))
                        }
                    },
                    cloudDownloadAction = { Result.success(Unit) },
                    notifier = notifier,
                    scope = managerScope,
                )

            manager.enqueueCatalogDownload("user-1", sampleCatalogBook)

            // Simulate a UI observer subscribing and then leaving the screen / closing the sheet.
            val uiObserverJob =
                launch {
                    manager.observeCatalogDownload(sampleCatalogBook.id).collect {}
                }
            managerScope.advanceUntilIdle()
            uiObserverJob.cancel()

            // Complete the download after the UI observer is gone.
            gate.complete(Unit)
            managerScope.advanceUntilIdle()

            val finalState = manager.observeCatalogDownload(sampleCatalogBook.id).first()
            assertTrue("Expected Success, got $finalState", finalState is DownloadImportState.Success)
            assertTrue(notifier.progressEvents.any { it.bookId == sampleCatalogBook.id && it.bytes == 500L })
            assertTrue(notifier.progressEvents.any { it.bookId == sampleCatalogBook.id && it.importing })
            assertEquals(listOf(sampleCatalogBook.id to "The Odyssey"), notifier.completed)
        }

    @Test
    fun `catalog download failure updates state and posts failed notification`() =
        runTest {
            val notifier = RecordingNotifier()
            val managerScope = TestScope(StandardTestDispatcher(testScheduler))
            val manager =
                EbookBackgroundDownloadManager(
                    catalogDownloadFlow = { _, _, _ ->
                        flow {
                            emit(DownloadImportState.Failure(CatalogErrorCode.NETWORK_ERROR))
                        }
                    },
                    cloudDownloadAction = { Result.success(Unit) },
                    notifier = notifier,
                    scope = managerScope,
                )

            manager.enqueueCatalogDownload("user-1", sampleCatalogBook)
            managerScope.advanceUntilIdle()

            val state = manager.observeCatalogDownload(sampleCatalogBook.id).first()
            assertEquals(DownloadImportState.Failure(CatalogErrorCode.NETWORK_ERROR), state)
            assertEquals(listOf(sampleCatalogBook.id to "The Odyssey"), notifier.failed)
        }

    @Test
    fun `cancelCatalogDownload stops job, cancels notification, and resets state to Idle`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val notifier = RecordingNotifier()
            val managerScope = TestScope(StandardTestDispatcher(testScheduler))
            val manager =
                EbookBackgroundDownloadManager(
                    catalogDownloadFlow = { _, _, _ ->
                        flow {
                            emit(DownloadImportState.Downloading(100L, 1_000L))
                            gate.await()
                            emit(DownloadImportState.Success(importedBook))
                        }
                    },
                    cloudDownloadAction = { Result.success(Unit) },
                    notifier = notifier,
                    scope = managerScope,
                )

            manager.enqueueCatalogDownload("user-1", sampleCatalogBook)
            managerScope.advanceUntilIdle()

            manager.cancelCatalogDownload(sampleCatalogBook.id)
            managerScope.advanceUntilIdle()

            assertEquals(DownloadImportState.Idle, manager.observeCatalogDownload(sampleCatalogBook.id).first())
            assertEquals(listOf(sampleCatalogBook.id), notifier.cancelled)
            assertTrue(notifier.completed.isEmpty())
        }

    @Test
    fun `cloud book download publishes progress and completed or failed notification`() =
        runTest {
            val notifier = RecordingNotifier()
            val managerScope = TestScope(StandardTestDispatcher(testScheduler))
            var shouldSucceed = true
            val manager =
                EbookBackgroundDownloadManager(
                    catalogDownloadFlow = { _, _, _ -> flow {} },
                    cloudDownloadAction = {
                        if (shouldSucceed) Result.success(Unit) else Result.failure(IllegalStateException("offline"))
                    },
                    notifier = notifier,
                    scope = managerScope,
                )

            manager.enqueueCloudBookDownload("cloud-1", "Dune")
            managerScope.advanceUntilIdle()

            assertEquals(CloudBookDownloadState.Success("Dune"), manager.cloudDownloads.value["cloud-1"])
            assertEquals(listOf("cloud-1" to "Dune"), notifier.completed)

            shouldSucceed = false
            manager.enqueueCloudBookDownload("cloud-2", "Foundation")
            managerScope.advanceUntilIdle()

            val err = manager.cloudDownloads.value["cloud-2"]
            assertTrue(err is CloudBookDownloadState.Error)
            assertEquals(listOf("cloud-2" to "Foundation"), notifier.failed)
        }

    private data class ProgressEvent(
        val bookId: String,
        val title: String,
        val bytes: Long,
        val total: Long?,
        val importing: Boolean,
    )

    private class RecordingNotifier : EbookDownloadNotifier {
        val progressEvents = mutableListOf<ProgressEvent>()
        val completed = mutableListOf<Pair<String, String>>()
        val failed = mutableListOf<Pair<String, String>>()
        val cancelled = mutableListOf<String>()

        override fun showProgress(
            bookId: String,
            title: String,
            bytesDownloaded: Long,
            totalBytes: Long?,
            importing: Boolean,
        ) {
            progressEvents += ProgressEvent(bookId, title, bytesDownloaded, totalBytes, importing)
        }

        override fun showCompleted(
            bookId: String,
            title: String,
        ) {
            completed += bookId to title
        }

        override fun showFailed(
            bookId: String,
            title: String,
        ) {
            failed += bookId to title
        }

        override fun cancel(bookId: String) {
            cancelled += bookId
        }
    }
}
