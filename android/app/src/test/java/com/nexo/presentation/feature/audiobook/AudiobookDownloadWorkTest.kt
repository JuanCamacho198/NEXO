package com.nexo.presentation.feature.audiobook

import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.nexo.data.audiobook.AudiobookDownloadProgress
import com.nexo.data.audiobook.AudiobookDownloadState
import com.nexo.domain.model.Book
import com.nexo.domain.model.CatalogAudioTrack
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogMediaType
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudiobookDownloadWorkTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun payloadStore() = AudiobookDownloadPayloadStore(tempFolder.newFolder("audiobook_downloads"))

    private fun catalogBook() =
        CatalogBook(
            id = "librivox:123",
            provider = "builtin:librivox",
            title = "Audiobook Demo",
            authors = listOf("Author A"),
            coverUrl = null,
            languages = listOf("en"),
            subjects = emptyList(),
            downloadUrl = null,
            mediaType = CatalogMediaType.AUDIOBOOK,
            tracks =
                listOf(
                    CatalogAudioTrack(
                        index = 0,
                        title = "Chapter 1",
                        remoteUrl = "https://cdn.test/001.mp3",
                        durationMs = 60_000L,
                        byteSize = 100L,
                    ),
                ),
        )

    private fun workbook() =
        Book(
            id = "local-audiobook-1",
            title = "Audiobook Demo",
            author = "Author A",
            coverPath = "/covers/demo.jpg",
            filePath = "/data/audiobooks/local-audiobook-1",
            format = "audiobook",
            chapterCount = 2,
            updatedAtEpochMillis = 1_000L,
            description = "Demo",
            language = "en",
            sourceItemId = "librivox:123",
            sourceAddonId = null,
        )

    private fun workInfo(
        state: WorkInfo.State,
        progress: Data = Data.EMPTY,
        output: Data = Data.EMPTY,
    ): WorkInfo =
        mockk<WorkInfo>().also {
            every { it.state } returns state
            every { it.progress } returns progress
            every { it.outputData } returns output
        }

    private fun largeCatalogBook() =
        catalogBook().copy(
            tracks =
                (0 until 128).map { index ->
                    CatalogAudioTrack(
                        index = index,
                        title = "Chapter ${index + 1} - The Long Chapter Title",
                        remoteUrl = "https://archive.org/download/count-of-monte-cristo/Chapter_${index + 1}_long_name.mp3",
                        durationMs = 30 * 60_000L,
                        byteSize = 1_000_000L,
                    )
                },
        )

    @Test
    fun `enqueue stores large catalog book payload outside work manager input data`() {
        val book = largeCatalogBook()
        val workName = AudiobookDownloadWork.uniqueWorkName(book.id)
        val store = payloadStore()
        val workManager = mockk<WorkManager>(relaxed = true)
        val manager = WorkManagerAudiobookDownloadManager(mockk(relaxed = true), workManager, store)
        val request = slot<OneTimeWorkRequest>()
        every {
            workManager.enqueueUniqueWork(any<String>(), any<ExistingWorkPolicy>(), capture(request))
        } returns mockk(relaxed = true)

        assertTrue(AudiobookDownloadWork.encodeCatalogBook(book).length > 10_240)
        manager.enqueue("user-1", book)

        verify { workManager.enqueueUniqueWork(workName, ExistingWorkPolicy.REPLACE, any<OneTimeWorkRequest>()) }
        assertTrue(request.isCaptured)
        assertEquals(book, store.loadByWorkName(workName))
    }

    @Test
    fun `input data round-trips catalog book via payload store and keeps only small fields inline`() {
        val book = catalogBook()
        val workName = AudiobookDownloadWork.uniqueWorkName(book.id)
        val store = payloadStore()
        val payloadKey = store.save(workName, book)
        val data =
            AudiobookDownloadWork.inputData(
                userId = "user-1",
                catalogBookId = book.id,
                title = book.title,
                workName = workName,
                payloadKey = payloadKey,
            )

        assertEquals("user-1", data.getString(AudiobookDownloadWork.KEY_USER_ID))
        assertEquals(book.id, data.getString(AudiobookDownloadWork.KEY_CATALOG_BOOK_ID))
        assertEquals(book.title, data.getString(AudiobookDownloadWork.KEY_TITLE))
        assertEquals(workName, data.getString(AudiobookDownloadWork.KEY_WORK_NAME))
        assertEquals(payloadKey, data.getString(AudiobookDownloadWork.KEY_CATALOG_BOOK_PAYLOAD))
        assertEquals(book, store.load(payloadKey))
        assertEquals(book, AudiobookDownloadWork.decodeCatalogBook(AudiobookDownloadWork.encodeCatalogBook(book)))
    }

    @Test
    fun `cancel cancels the unique work and removes the stored payload`() {
        val book = catalogBook()
        val workName = AudiobookDownloadWork.uniqueWorkName(book.id)
        val store = payloadStore()
        store.save(workName, book)
        val workManager = mockk<WorkManager>(relaxed = true)
        every { workManager.cancelUniqueWork(any()) } returns mockk(relaxed = true)
        val manager = WorkManagerAudiobookDownloadManager(mockk(relaxed = true), workManager, store)

        manager.cancel("librivox:123")

        verify { workManager.cancelUniqueWork(workName) }
        assertNull(store.loadByWorkName(workName))
    }

    @Test
    fun `running work maps its progress to downloading`() {
        val progress = AudiobookDownloadProgress(1, 4, 250L, 1_000L, 0.25f)
        val state =
            AudiobookDownloadWork.mapWorkInfo(
                workInfo(WorkInfo.State.RUNNING, progress = AudiobookDownloadWork.progressData(progress)),
            )

        assertEquals(AudiobookDownloadState.Downloading(progress), state)
    }

    @Test
    fun `enqueued work without progress maps to zeroed downloading`() {
        val state = AudiobookDownloadWork.mapWorkInfo(workInfo(WorkInfo.State.ENQUEUED))

        assertEquals(
            AudiobookDownloadState.Downloading(AudiobookDownloadProgress(0, 0, 0L, 0L, 0f)),
            state,
        )
    }

    @Test
    fun `succeeded work maps its output book to success`() {
        val book = workbook()
        val state =
            AudiobookDownloadWork.mapWorkInfo(
                workInfo(WorkInfo.State.SUCCEEDED, output = AudiobookDownloadWork.successData(book)),
            )

        assertEquals(AudiobookDownloadState.Success(book), state)
    }

    @Test
    fun `failed and cancelled work map to failure code and idle`() {
        val failed =
            AudiobookDownloadWork.mapWorkInfo(
                workInfo(
                    WorkInfo.State.FAILED,
                    output = AudiobookDownloadWork.failureData(CatalogErrorCode.NETWORK_ERROR),
                ),
            )
        assertEquals(AudiobookDownloadState.Failure(CatalogErrorCode.NETWORK_ERROR), failed)

        val cancelled = AudiobookDownloadWork.mapWorkInfo(workInfo(WorkInfo.State.CANCELLED))
        assertEquals(AudiobookDownloadState.Idle, cancelled)

        assertNull(AudiobookDownloadWork.decodeCatalogBook("not-json"))
        assertEquals(AudiobookDownloadState.Idle, AudiobookDownloadWork.mapWorkInfo(null))
    }
}
