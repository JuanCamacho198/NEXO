package com.nexo.data.audiobook

import com.nexo.data.local.dao.AudiobookTrackDao
import com.nexo.data.local.entity.AudiobookTrackEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.storage.CoverStorage
import com.nexo.domain.model.BookFormat
import com.nexo.testutil.FakeBookDao
import com.nexo.testutil.FakeSyncOutboxDao
import com.nexo.testutil.TEST_USER_ID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class LocalAudiobookImporterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeTrackDao : AudiobookTrackDao {
        val byBook = mutableMapOf<String, List<AudiobookTrackEntity>>()

        override suspend fun getTracksForBook(bookId: String): List<AudiobookTrackEntity> = byBook[bookId].orEmpty()

        override fun observeTracksForBook(bookId: String): Flow<List<AudiobookTrackEntity>> = flowOf(byBook[bookId].orEmpty())

        override suspend fun insertTracks(tracks: List<AudiobookTrackEntity>) {
            tracks.groupBy { it.bookId }.forEach { (bookId, rows) -> byBook[bookId] = byBook[bookId].orEmpty() + rows }
        }

        override suspend fun deleteTracksForBook(bookId: String) {
            byBook.remove(bookId)
        }
    }

    private class FakeCoverStorage : CoverStorage {
        var savedBytes: ByteArray? = null

        override suspend fun saveCover(
            bookId: String,
            coverBytes: ByteArray,
        ): Result<String> {
            savedBytes = coverBytes
            return Result.success("/covers/$bookId.jpg")
        }

        override suspend fun deleteCover(bookId: String): Result<Unit> = Result.success(Unit)
    }

    private fun audioFile(
        name: String,
        content: String = name,
    ): File = File(tempFolder.root, name).apply { writeText(content) }

    @Test
    fun `orderAudiobookFiles sorts chapters naturally by filename`() {
        val files = listOf(audioFile("chapter 10.mp3"), audioFile("chapter 2.mp3"), audioFile("chapter 1.mp3"))
        assertEquals(
            listOf("chapter 1.mp3", "chapter 2.mp3", "chapter 10.mp3"),
            orderAudiobookFiles(files).map { it.name },
        )
    }

    @Test
    fun `resolve metadata prefers album for book title and title metadata for track`() {
        val extracted =
            listOf(
                ExtractedAudiobookMetadata(title = "Track One", album = null, artist = "Homer"),
                ExtractedAudiobookMetadata(title = "Track Two", album = "Odyssey", artist = null),
            )
        val files = listOf(audioFile("a.mp3"), audioFile("b.mp3"))

        assertEquals("Odyssey", resolveLocalAudiobookTitle(extracted, files, fallbackTitle = "Fallback"))
        assertEquals("Fallback", resolveLocalAudiobookTitle(extracted.map { it.copy(album = null) }, files, fallbackTitle = "Fallback"))
        assertEquals("Track One", resolveLocalTrackTitle(extracted[0], "a.mp3", 0))
        assertEquals("chapter 02", resolveLocalTrackTitle(ExtractedAudiobookMetadata(), "chapter 02.mp3", 1))
        assertEquals("imported_book", resolveLocalTrackTitle(ExtractedAudiobookMetadata(), "imported_book.mp3", 2))
    }

    @Test
    fun `importAudiobook copies ordered files, extracts metadata, persists book and outbox`() =
        runTest {
            val f1 = audioFile("chapter 1.mp3", "one")
            val f2 = audioFile("chapter 2.mp3", "two")
            val f3 = audioFile("chapter 10.mp3", "ten")
            val bookDao = FakeBookDao()
            val trackDao = FakeTrackDao()
            val outbox = FakeSyncOutboxDao()
            val coverStorage = FakeCoverStorage()
            val metadata =
                mapOf(
                    "001.mp3" to ExtractedAudiobookMetadata(title = "Chapter One", album = "The Odyssey", artist = "Homer", durationMs = 1_000L, coverBytes = byteArrayOf(1, 2, 3)),
                    "002.mp3" to ExtractedAudiobookMetadata(title = null, album = "The Odyssey", durationMs = 2_000L),
                    "003.mp3" to ExtractedAudiobookMetadata(title = "Chapter Ten", album = "The Odyssey", durationMs = 3_000L),
                )
            val importer =
                LocalAudiobookImporter(
                    bookDao = bookDao,
                    trackDao = trackDao,
                    outboxDao = outbox,
                    coverStorage = coverStorage,
                    audiobooksDir = File(tempFolder.root, "audiobooks"),
                    clock = { 555L },
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    metadataExtractor = AudiobookMetadataExtractor { file -> metadata[file.name] ?: ExtractedAudiobookMetadata() },
                )

            val result = importer.importAudiobook(TEST_USER_ID, listOf(f3, f1, f2), fallbackTitle = "Ignored Fallback")

            assertTrue(result.isSuccess)
            val book = result.getOrThrow()
            assertEquals("The Odyssey", book.title)
            assertEquals("Homer", book.author)
            assertEquals(BookFormat.AUDIOBOOK.id, book.format)
            assertEquals(3, book.chapterCount)
            assertEquals(555L, book.updatedAtEpochMillis)
            assertTrue(book.coverPath.orEmpty().startsWith("/covers/"))
            assertArrayEquals(byteArrayOf(1, 2, 3), coverStorage.savedBytes)

            val bookDir = File(File(tempFolder.root, "audiobooks"), book.id)
            assertEquals(
                listOf("001.mp3", "002.mp3", "003.mp3"),
                bookDir
                    .listFiles()
                    .orEmpty()
                    .map { it.name }
                    .sorted(),
            )
            assertEquals("one", File(bookDir, "001.mp3").readText())
            assertEquals("two", File(bookDir, "002.mp3").readText())
            assertEquals("ten", File(bookDir, "003.mp3").readText())

            val tracks = trackDao.getTracksForBook(book.id).sortedBy { it.trackIndex }
            assertEquals(listOf("Chapter One", "chapter 2", "Chapter Ten"), tracks.map { it.title })
            assertEquals(listOf(1_000L, 2_000L, 3_000L), tracks.map { it.durationMs })
            assertEquals(listOf(0, 1, 2), tracks.map { it.trackIndex })
            assertTrue(tracks.all { it.localPath.orEmpty().startsWith(bookDir.absolutePath) && it.remoteUrl.orEmpty().isEmpty() })

            val queued = outbox.items
            assertEquals(1, queued.size)
            assertEquals(SyncEntityType.BOOK.name, queued.single().entityType)
            assertEquals(book.id, queued.single().entityId)
            assertEquals(TEST_USER_ID, queued.single().userId)
        }

    @Test
    fun `importAudiobook preserves m4b extension for a single file and omits cover when absent`() =
        runTest {
            val single = audioFile("Odyssey.m4b", "audio")
            val bookDao = FakeBookDao()
            val trackDao = FakeTrackDao()
            val outbox = FakeSyncOutboxDao()
            val importer =
                LocalAudiobookImporter(
                    bookDao = bookDao,
                    trackDao = trackDao,
                    outboxDao = outbox,
                    coverStorage = null,
                    audiobooksDir = File(tempFolder.root, "audiobooks"),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    metadataExtractor = AudiobookMetadataExtractor { ExtractedAudiobookMetadata(durationMs = 10_000L) },
                )

            val result = importer.importAudiobook(TEST_USER_ID, listOf(single), fallbackTitle = "Odyssey")

            assertTrue(result.isSuccess)
            val book = result.getOrThrow()
            assertEquals("Odyssey", book.title)
            assertNull(book.author)
            assertNull(book.coverPath)
            val bookDir = File(File(tempFolder.root, "audiobooks"), book.id)
            assertEquals(listOf("001.m4b"), bookDir.listFiles().orEmpty().map { it.name })
            assertEquals("Odyssey", trackDao.getTracksForBook(book.id).single().title)
        }

    @Test
    fun `importAudiobook splits m4b with embedded Nero chapters into ordered tracks`() =
        runTest {
            val m4bBytes =
                Mp4ChapterParserTest.syntheticM4b(
                    entries = listOf(0L to "Prologue", 90_000L to "Chapter 1"),
                    totalDurationMs = 240_000L,
                )
            val single = File(tempFolder.root, "Foundation.m4b").apply { writeBytes(m4bBytes) }
            val bookDao = FakeBookDao()
            val trackDao = FakeTrackDao()
            val outbox = FakeSyncOutboxDao()
            val importer =
                LocalAudiobookImporter(
                    bookDao = bookDao,
                    trackDao = trackDao,
                    outboxDao = outbox,
                    coverStorage = null,
                    audiobooksDir = File(tempFolder.root, "audiobooks"),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    metadataExtractor = AudiobookMetadataExtractor { ExtractedAudiobookMetadata(durationMs = 240_000L) },
                )

            val result = importer.importAudiobook(TEST_USER_ID, listOf(single), fallbackTitle = "Foundation")

            assertTrue(result.isSuccess)
            val book = result.getOrThrow()
            assertEquals("Foundation", book.title)
            assertEquals(2, book.chapterCount)
            val tracks = trackDao.getTracksForBook(book.id).sortedBy { it.trackIndex }
            assertEquals(2, tracks.size)
            assertEquals(listOf("Prologue", "Chapter 1"), tracks.map { it.title })
            assertEquals(listOf(0L, 90_000L), tracks.map { it.startMs })
            assertEquals(listOf(90_000L, 150_000L), tracks.map { it.durationMs })
            assertEquals(tracks[0].localPath, tracks[1].localPath)
            assertTrue(tracks[0].byteSize > 0L)
            assertEquals(0L, tracks[1].byteSize)
        }

    @Test
    fun `importAudiobook accepts extended audio formats m4a, opus, ogg, flac, and aac`() =
        runTest {
            val files =
                listOf(
                    audioFile("01.m4a", "m4a"),
                    audioFile("02.opus", "opus"),
                    audioFile("03.ogg", "ogg"),
                    audioFile("04.flac", "flac"),
                    audioFile("05.aac", "aac"),
                )
            val bookDao = FakeBookDao()
            val trackDao = FakeTrackDao()
            val outbox = FakeSyncOutboxDao()
            val importer =
                LocalAudiobookImporter(
                    bookDao = bookDao,
                    trackDao = trackDao,
                    outboxDao = outbox,
                    coverStorage = null,
                    audiobooksDir = File(tempFolder.root, "audiobooks"),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                    metadataExtractor = AudiobookMetadataExtractor { ExtractedAudiobookMetadata(durationMs = 5_000L) },
                )

            val result = importer.importAudiobook(TEST_USER_ID, files, fallbackTitle = "MultiFormat")

            assertTrue(result.isSuccess)
            val book = result.getOrThrow()
            assertEquals(5, book.chapterCount)
            val tracks = trackDao.getTracksForBook(book.id).sortedBy { it.trackIndex }
            assertEquals(5, tracks.size)
            assertTrue(tracks[0].localPath.orEmpty().endsWith(".m4a"))
            assertTrue(tracks[1].localPath.orEmpty().endsWith(".opus"))
            assertTrue(tracks[2].localPath.orEmpty().endsWith(".ogg"))
            assertTrue(tracks[3].localPath.orEmpty().endsWith(".flac"))
            assertTrue(tracks[4].localPath.orEmpty().endsWith(".aac"))
        }

    @Test
    fun `importAudiobook fails cleanly for an empty selection`() =
        runTest {
            val importer =
                LocalAudiobookImporter(
                    bookDao = FakeBookDao(),
                    trackDao = FakeTrackDao(),
                    outboxDao = FakeSyncOutboxDao(),
                    audiobooksDir = File(tempFolder.root, "audiobooks"),
                    ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                )
            val result = importer.importAudiobook(TEST_USER_ID, emptyList(), fallbackTitle = null)
            assertTrue(result.isFailure)
        }
}
