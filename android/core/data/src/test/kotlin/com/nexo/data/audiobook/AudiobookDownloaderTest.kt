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
                val merged = byBook[bookId].orEmpty().associateBy { it.id }.toMutableMap()
                rows.forEach { merged[it.id] = it }
                byBook[bookId] = merged.values.sortedBy { it.trackIndex }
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
        var failOnUrl: String? = null,
        private val failAfterBytes: Int = 0,
        private val blockOnUrl: String? = null,
    ) : CatalogFileSource {
        val requestedUrls = mutableListOf<String>()

        override suspend fun download(
            url: String,
            destination: File,
            onProgress: (Long, Long?) -> Unit,
        ) {
            requestedUrls += url
            if (url == blockOnUrl) {
                destination.parentFile?.mkdirs()
                destination.writeBytes(byteArrayOf(1, 2, 3))
                onProgress(3L, null)
                awaitCancellation()
            }
            val bytes = payloads[url]
            if (url == failOnUrl) {
                if (failAfterBytes > 0 && bytes != null) {
                    destination.parentFile?.mkdirs()
                    val partial = bytes.copyOfRange(0, failAfterBytes.coerceAtMost(bytes.size))
                    destination.writeBytes(partial)
                    onProgress(partial.size.toLong(), bytes.size.toLong())
                }
                throw CatalogException(CatalogErrorCode.NETWORK_ERROR, "boom")
            }
            if (bytes == null) throw CatalogException(CatalogErrorCode.NOT_FOUND, "missing $url")
            destination.parentFile?.mkdirs()
            val existingLen = if (destination.exists()) destination.length().toInt() else 0
            if (existingLen in 1 until bytes.size) {
                // Simulate HTTP 206 Partial Content resume
                destination.appendBytes(bytes.copyOfRange(existingLen, bytes.size))
                onProgress(bytes.size.toLong(), bytes.size.toLong())
            } else {
                val half = bytes.size / 2
                destination.writeBytes(bytes.copyOfRange(0, half))
                onProgress(half.toLong(), bytes.size.toLong())
                destination.appendBytes(bytes.copyOfRange(half, bytes.size))
                onProgress(bytes.size.toLong(), bytes.size.toLong())
            }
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
    fun cancellation_preservesPartFileForResume() =
        runTest {
            val tracks = listOf(track(0, "https://cdn.test/slow.mp3", 10))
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
            assertTrue(
                "in-progress .part file should be preserved on cancel for resume",
                audiobooksDir.walkTopDown().any { it.isFile && it.name == "001.mp3.part" && it.length() == 3L },
            )
            assertFalse(
                "incomplete chapter must not be finalized as 001.mp3",
                audiobooksDir.walkTopDown().any { it.isFile && it.name == "001.mp3" },
            )
        }

    @Test
    fun failureOnChapter2_preservesChapter1AndResumesChapter2FromPart() =
        runTest {
            val bytes1 = ByteArray(12) { 1 }
            val bytes2 = byteArrayOf(10, 11, 12, 13, 14, 15, 16, 17, 18, 19)
            val tracks =
                listOf(
                    track(0, "https://cdn.test/001.mp3", bytes1.size),
                    track(1, "https://cdn.test/002.mp3", bytes2.size),
                )
            val source =
                FakeFileSource(
                    payloads = mapOf(tracks[0].remoteUrl to bytes1, tracks[1].remoteUrl to bytes2),
                    failOnUrl = tracks[1].remoteUrl,
                    failAfterBytes = 4,
                )
            val (downloader, bookDao, trackDao) = setup(source, tracks)

            // First attempt: chapter 1 completes, chapter 2 writes 4 bytes to .part and fails.
            val firstStates = downloader.download(TEST_USER_ID, catalogBook(tracks)).toList()
            val failure = firstStates.last() as AudiobookDownloadState.Failure
            assertEquals(CatalogErrorCode.NETWORK_ERROR, failure.error)

            val savedBook = bookDao.getBySourceItemId("librivox:123")!!
            val bookDir = File(tempFolder.root, "audiobooks/${savedBook.id}")
            assertTrue("chapter 1 must survive failure", File(bookDir, "001.mp3").readBytes().contentEquals(bytes1))
            assertEquals(4L, File(bookDir, "002.mp3.part").length())
            assertFalse(File(bookDir, "002.mp3").exists())

            // Second attempt: network recovers; chapter 1 must NOT be re-requested.
            source.requestedUrls.clear()
            source.failOnUrl = null
            val retryStates = downloader.download(TEST_USER_ID, catalogBook(tracks)).toList()
            val success = retryStates.last() as AudiobookDownloadState.Success
            assertEquals(savedBook.id, success.book.id)
            assertEquals(listOf(tracks[1].remoteUrl), source.requestedUrls)
            assertTrue(File(bookDir, "001.mp3").readBytes().contentEquals(bytes1))
            assertTrue(File(bookDir, "002.mp3").readBytes().contentEquals(bytes2))
            assertFalse(File(bookDir, "002.mp3.part").exists())

            val persistedTracks = trackDao.getTracksForBook(savedBook.id)
            assertEquals(2, persistedTracks.size)
            assertTrue(persistedTracks.all { !it.localPath.isNullOrBlank() })
        }

    @Test
    fun downloadChapter_downloadsSingleTrackOnDemand_andResumesFromPart() =
        runTest {
            val bytes1 = ByteArray(10) { 1 }
            val bytes2 = byteArrayOf(21, 22, 23, 24, 25, 26)
            val tracks =
                listOf(
                    track(0, "https://cdn.test/001.mp3", bytes1.size),
                    track(1, "https://cdn.test/002.mp3", bytes2.size),
                )
            val source =
                FakeFileSource(
                    payloads = mapOf(tracks[0].remoteUrl to bytes1, tracks[1].remoteUrl to bytes2),
                )
            val (downloader, _, trackDao) = setup(source, tracks)

            val book = downloader.saveForStreaming(TEST_USER_ID, catalogBook(tracks))!!
            val bookDir = File(tempFolder.root, "audiobooks/${book.id}")
            bookDir.mkdirs()
            // Pre-seed a 2-byte .part for chapter 2 to prove resume works on single-chapter download.
            File(bookDir, "002.mp3.part").writeBytes(bytes2.copyOfRange(0, 2))

            val result = downloader.downloadChapter(book.id, 1)
            assertTrue(result.isSuccess)
            assertEquals(listOf(tracks[1].remoteUrl), source.requestedUrls)
            assertTrue(File(bookDir, "002.mp3").readBytes().contentEquals(bytes2))
            assertFalse(File(bookDir, "001.mp3").exists())

            val savedTracks = trackDao.getTracksForBook(book.id)
            assertEquals("", savedTracks[0].localPath)
            assertEquals(File(bookDir, "002.mp3").absolutePath, savedTracks[1].localPath)
        }

    @Test
    fun removeOfflineAudio_deletesLocalFilesAndPreservesBookAndRemoteUrls() =
        runTest {
            val bytes1 = ByteArray(16) { 3 }
            val bytes2 = ByteArray(16) { 4 }
            val tracks =
                listOf(
                    track(0, "https://cdn.test/001.mp3", bytes1.size),
                    track(1, "https://cdn.test/002.mp3", bytes2.size),
                )
            val source =
                FakeFileSource(
                    payloads = mapOf(tracks[0].remoteUrl to bytes1, tracks[1].remoteUrl to bytes2),
                )
            val (downloader, bookDao, trackDao) = setup(source, tracks)

            val success = downloader.download(TEST_USER_ID, catalogBook(tracks)).toList().last() as AudiobookDownloadState.Success
            val bookId = success.book.id
            val bookDir = File(tempFolder.root, "audiobooks/$bookId")
            assertTrue(File(bookDir, "001.mp3").exists())
            assertTrue(File(bookDir, "002.mp3").exists())

            val removed = downloader.removeOfflineAudio(bookId)
            assertTrue(removed)
            assertFalse(File(bookDir, "001.mp3").exists())
            assertFalse(File(bookDir, "002.mp3").exists())

            // Book remains in library and all tracks retain remoteUrl for streaming.
            assertTrue(bookDao.getBySourceItemId("librivox:123") != null)
            val streamingTracks = trackDao.getTracksForBook(bookId)
            assertEquals(2, streamingTracks.size)
            assertEquals("", streamingTracks[0].localPath)
            assertEquals("", streamingTracks[1].localPath)
            assertEquals("https://cdn.test/001.mp3", streamingTracks[0].remoteUrl)
            assertEquals("https://cdn.test/002.mp3", streamingTracks[1].remoteUrl)
        }

    @Test
    fun deleteChapterDownload_removesOnlyTargetChapterAndKeepsRemoteUrl() =
        runTest {
            val bytes1 = ByteArray(16) { 5 }
            val bytes2 = ByteArray(16) { 6 }
            val tracks =
                listOf(
                    track(0, "https://cdn.test/001.mp3", bytes1.size),
                    track(1, "https://cdn.test/002.mp3", bytes2.size),
                )
            val source =
                FakeFileSource(
                    payloads = mapOf(tracks[0].remoteUrl to bytes1, tracks[1].remoteUrl to bytes2),
                )
            val (downloader, _, trackDao) = setup(source, tracks)

            val success = downloader.download(TEST_USER_ID, catalogBook(tracks)).toList().last() as AudiobookDownloadState.Success
            val bookId = success.book.id
            val bookDir = File(tempFolder.root, "audiobooks/$bookId")

            val deleted = downloader.deleteChapterDownload(bookId, 0)
            assertTrue(deleted)
            assertFalse(File(bookDir, "001.mp3").exists())
            assertTrue(File(bookDir, "002.mp3").exists())

            val updatedTracks = trackDao.getTracksForBook(bookId)
            assertEquals("", updatedTracks[0].localPath)
            assertEquals("https://cdn.test/001.mp3", updatedTracks[0].remoteUrl)
            assertEquals(File(bookDir, "002.mp3").absolutePath, updatedTracks[1].localPath)
        }
}
