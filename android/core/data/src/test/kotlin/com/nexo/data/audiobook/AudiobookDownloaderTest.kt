package com.nexo.data.audiobook

import com.nexo.data.local.dao.AudiobookTrackDao
import com.nexo.data.local.entity.AudiobookTrackEntity
import com.nexo.data.storage.CoverStorage
import com.nexo.domain.model.CatalogAudioTrack
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.CatalogFileSource
import com.nexo.domain.model.CatalogMediaType
import com.nexo.testutil.FakeBookDao
import com.nexo.testutil.FakeSyncOutboxDao
import com.nexo.testutil.TEST_USER_ID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AudiobookDownloaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeAudiobookTrackDao : AudiobookTrackDao {
        val byBook = mutableMapOf<String, List<AudiobookTrackEntity>>()

        override suspend fun getTracksForBook(bookId: String): List<AudiobookTrackEntity> = byBook[bookId].orEmpty()

        override fun observeTracksForBook(bookId: String): Flow<List<AudiobookTrackEntity>> = kotlinx.coroutines.flow.flowOf(byBook[bookId].orEmpty())

        override suspend fun insertTracks(tracks: List<AudiobookTrackEntity>) {
            tracks.groupBy { it.bookId }.forEach { (bookId, rows) ->
                byBook[bookId] = byBook[bookId].orEmpty() + rows
            }
        }

        override suspend fun deleteTracksForBook(bookId: String) {
            byBook.remove(bookId)
        }
    }

    private class FakeCoverStorage : CoverStorage {
        val saved = mutableMapOf<String, ByteArray>()

        override suspend fun saveCover(
            bookId: String,
            coverBytes: ByteArray,
        ): Result<String> {
            saved[bookId] = coverBytes
            return Result.success("/covers/$bookId.jpg")
        }

        override suspend fun deleteCover(bookId: String): Result<Unit> = Result.success(Unit)
    }

    private class FakeFileSource(
        private val payloads: Map<String, ByteArray>,
        private val failOnUrl: String? = null,
        private val blockOnUrl: String? = null,
    ) : CatalogFileSource {
        override suspend fun download(
            url: String,
            destination: File,
            onProgress: (Long, Long?) -> Unit,
        ) {
            if (url == failOnUrl) throw CatalogException(CatalogErrorCode.NETWORK_ERROR, "boom")
            if (url == blockOnUrl) {
                destination.parentFile?.mkdirs()
                destination.writeBytes(byteArrayOf(1, 2, 3))
                onProgress(3L, null)
                awaitCancellation()
            }
            val bytes = payloads[url] ?: throw CatalogException(CatalogErrorCode.NOT_FOUND, "missing $url")
            destination.parentFile?.mkdirs()
            val half = bytes.size / 2
            destination.writeBytes(bytes.copyOfRange(0, half))
            onProgress(half.toLong(), bytes.size.toLong())
            destination.appendBytes(bytes.copyOfRange(half, bytes.size))
            onProgress(bytes.size.toLong(), bytes.size.toLong())
        }
    }

    private fun setup(
        source: CatalogFileSource,
        tracks: List<CatalogAudioTrack>,
    ): Triple<AudiobookDownloader, FakeBookDao, FakeAudiobookTrackDao> {
        val bookDao = FakeBookDao()
        val trackDao = FakeAudiobookTrackDao()
        val outbox = FakeSyncOutboxDao()
        val coverStorage = FakeCoverStorage()
        val downloader =
            AudiobookDownloader(
                fileSource = source,
                bookDao = bookDao,
                trackDao = trackDao,
                outboxDao = outbox,
                coverStorage = coverStorage,
                audiobooksDir = File(tempFolder.root, "audiobooks"),
                clock = { 1234L },
                ioDispatcher = UnconfinedTestDispatcher(),
            )
        return Triple(downloader, bookDao, trackDao)
    }

    private fun track(
        index: Int,
        url: String,
        bytes: Int,
    ) = CatalogAudioTrack(
        index = index,
        title = "Chapter ${index + 1}",
        remoteUrl = url,
        durationMs = 60_000L,
        byteSize = bytes.toLong(),
    )

    private fun catalogBook(tracks: List<CatalogAudioTrack>) =
        CatalogBook(
            id = "librivox:123",
            provider = "builtin:librivox",
            title = "Demo Audiobook",
            authors = listOf("Jane Doe"),
            coverUrl = null,
            languages = listOf("en"),
            subjects = emptyList(),
            downloadUrl = null,
            mediaType = CatalogMediaType.AUDIOBOOK,
            durationSeconds = 120,
            chapterCount = tracks.size,
            tracks = tracks,
        )

    @Test
    fun multiTrackSuccess_persistsBookTracksAndOutbox() =
        runTest {
            val bytes1 = ByteArray(16) { 1 }
            val bytes2 = ByteArray(16) { 2 }
            val tracks =
                listOf(
                    track(0, "https://cdn.test/001.mp3", bytes1.size),
                    track(1, "https://cdn.test/002.mp3", bytes2.size),
                )
            val downloader = setup(FakeFileSource(mapOf(tracks[0].remoteUrl to bytes1, tracks[1].remoteUrl to bytes2)), tracks).first

            val states = downloader.download(TEST_USER_ID, catalogBook(tracks)).toList()
            val success = states.last() as AudiobookDownloadState.Success
            val book = success.book
            val bookDir = File(tempFolder.root, "audiobooks/${book.id}")

            assertEquals("audiobook", book.format)
            assertEquals(2, book.chapterCount)
            assertEquals(2, book.totalPages)
            assertEquals("librivox:123", book.sourceItemId)
            assertEquals(bookDir.absolutePath, book.filePath)
            assertTrue(File(bookDir, "001.mp3").exists())
            assertTrue(File(bookDir, "002.mp3").exists())
            assertTrue(File(bookDir, "001.mp3").readBytes().contentEquals(bytes1))
        }

    @Test
    fun progressReporting_emitsChapterAndByteFractions() =
        runTest {
            val bytes1 = ByteArray(10) { 1 }
            val bytes2 = ByteArray(10) { 2 }
            val tracks =
                listOf(
                    track(0, "https://cdn.test/001.mp3", bytes1.size),
                    track(1, "https://cdn.test/002.mp3", bytes2.size),
                )
            val downloader = setup(FakeFileSource(mapOf(tracks[0].remoteUrl to bytes1, tracks[1].remoteUrl to bytes2)), tracks).first

            val states = downloader.download(TEST_USER_ID, catalogBook(tracks)).toList()
            val progress = states.filterIsInstance<AudiobookDownloadState.Downloading>().map { it.progress }

            assertTrue(progress.isNotEmpty())
            assertTrue(progress.all { it.totalChapters == 2 })
            assertEquals(20L, progress.last().totalBytes)
            assertEquals(2, progress.last().chaptersCompleted)
            assertEquals(20L, progress.last().bytesDownloaded)
            assertEquals(1f, progress.last().fraction, 0.0001f)
            assertTrue(progress.any { it.chaptersCompleted == 0 && it.bytesDownloaded > 0L && it.fraction > 0f })
        }

    @Test
    fun cancellation_cleansUpPartialDirectory() =
        runTest {
            val tracks = listOf(track(0, "https://cdn.test/slow.mp3", 3))
            val base = setup(FakeFileSource(emptyMap(), blockOnUrl = tracks[0].remoteUrl), tracks)
            val bookDao = base.second
            val trackDao = base.third
            val downloader =
                AudiobookDownloader(
                    fileSource = FakeFileSource(emptyMap(), blockOnUrl = tracks[0].remoteUrl),
                    bookDao = bookDao,
                    trackDao = trackDao,
                    outboxDao = FakeSyncOutboxDao(),
                    coverStorage = FakeCoverStorage(),
                    audiobooksDir = File(tempFolder.root, "audiobooks"),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )

            var sawDownloading = false
            val job =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    downloader.download(TEST_USER_ID, catalogBook(tracks)).collect { state ->
                        if (state is AudiobookDownloadState.Downloading) sawDownloading = true
                    }
                }
            testScheduler.runCurrent()
            assertTrue("expected a downloading state before cancel", sawDownloading)
            job.cancelAndJoin()

            val audiobooksDir = File(tempFolder.root, "audiobooks")
            assertFalse("staging dir must be removed on cancel", audiobooksDir.walkTopDown().any { it.isFile })
            assertTrue(bookDao.books.isEmpty())
            assertTrue(trackDao.byBook.isEmpty())
        }

    @Test
    fun failure_mapsErrorAndCleansUpPartialFiles() =
        runTest {
            val bytes1 = ByteArray(8) { 1 }
            val tracks =
                listOf(
                    track(0, "https://cdn.test/001.mp3", bytes1.size),
                    track(1, "https://cdn.test/fail.mp3", 8),
                )
            val base = setup(FakeFileSource(mapOf(tracks[0].remoteUrl to bytes1), failOnUrl = tracks[1].remoteUrl), tracks)
            val states = base.first.download(TEST_USER_ID, catalogBook(tracks)).toList()

            val failure = states.last() as AudiobookDownloadState.Failure
            assertEquals(CatalogErrorCode.NETWORK_ERROR, failure.error)
            val audiobooksDir = File(tempFolder.root, "audiobooks")
            assertTrue("no partial files after failure", audiobooksDir.walkTopDown().none { it.isFile })
            assertTrue(base.second.books.isEmpty())
            assertTrue(base.third.byBook.isEmpty())
        }
}
