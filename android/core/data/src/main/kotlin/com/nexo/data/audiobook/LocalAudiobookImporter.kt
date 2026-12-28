package com.nexo.data.audiobook

import android.media.MediaMetadataRetriever
import com.nexo.data.local.dao.AudiobookTrackDao
import com.nexo.data.local.dao.BookDao
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.AudiobookTrackEntity
import com.nexo.data.local.entity.BookEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.storage.CoverStorage
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.ReadingState
import com.nexo.domain.model.ReadingStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class ExtractedAudiobookMetadata(
    val title: String? = null,
    val album: String? = null,
    val artist: String? = null,
    val durationMs: Long = 0L,
    val coverBytes: ByteArray? = null,
    val narrator: String? = null,
    val year: Int? = null,
    val genre: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExtractedAudiobookMetadata) return false
        return title == other.title &&
            album == other.album &&
            artist == other.artist &&
            durationMs == other.durationMs &&
            coverBytes.contentEquals(other.coverBytes) &&
            narrator == other.narrator &&
            year == other.year &&
            genre == other.genre
    }

    override fun hashCode(): Int {
        var result = title?.hashCode() ?: 0
        result = 31 * result + (album?.hashCode() ?: 0)
        result = 31 * result + (artist?.hashCode() ?: 0)
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + (coverBytes?.contentHashCode() ?: 0)
        result = 31 * result + (narrator?.hashCode() ?: 0)
        result = 31 * result + (year?.hashCode() ?: 0)
        result = 31 * result + (genre?.hashCode() ?: 0)
        return result
    }
}

fun interface AudiobookMetadataExtractor {
    fun extract(file: File): ExtractedAudiobookMetadata
}

object AndroidAudiobookMetadataExtractor : AudiobookMetadataExtractor {
    override fun extract(file: File): ExtractedAudiobookMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)

            fun meta(key: Int): String? = retriever.extractMetadata(key)?.trim()?.takeIf { it.isNotEmpty() }
            val durationMs = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val artist =
                meta(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?: meta(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                    ?: meta(MediaMetadataRetriever.METADATA_KEY_AUTHOR)
            val year = meta(MediaMetadataRetriever.METADATA_KEY_YEAR)?.let(::parseAudiobookYear)
            ExtractedAudiobookMetadata(
                title = meta(MediaMetadataRetriever.METADATA_KEY_TITLE),
                album = meta(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                artist = artist,
                durationMs = durationMs,
                coverBytes = retriever.embeddedPicture,
                narrator = meta(MediaMetadataRetriever.METADATA_KEY_COMPOSER),
                year = year,
                genre = meta(MediaMetadataRetriever.METADATA_KEY_GENRE),
            )
        } catch (_: Throwable) {
            ExtractedAudiobookMetadata()
        } finally {
            runCatching { retriever.release() }
        }
    }
}

internal fun parseAudiobookYear(raw: String): Int? =
    raw.trim().toIntOrNull()?.takeIf { it in 1000..9999 }
        ?: Regex("\\b(\\d{4})\\b")
            .find(raw)
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull()

/** Supported local audiobook extensions. */
fun isSupportedAudiobookFile(file: File): Boolean = file.extension.lowercase() in SUPPORTED_AUDIOBOOK_EXTENSIONS

private val SUPPORTED_AUDIOBOOK_EXTENSIONS = setOf("mp3", "m4b", "m4a", "opus", "ogg", "flac", "aac")
private val MP4_CHAPTER_EXTENSIONS = setOf("m4b", "m4a")
private val FOLDER_COVER_CANDIDATES =
    listOf(
        "cover.jpg",
        "cover.jpeg",
        "cover.png",
        "cover.webp",
        "folder.jpg",
        "folder.png",
        "front.jpg",
    )
private const val MAX_FOLDER_COVER_BYTES = 10L * 1024L * 1024L

/**
 * Searches the parent directory of [sourceFiles] for a local folder cover image
 * (`cover.jpg`, `cover.jpeg`, `cover.png`, `cover.webp`, `folder.jpg`, `folder.png`,
 * `front.jpg`, case-insensitive) up to [MAX_FOLDER_COVER_BYTES].
 */
fun findFolderCoverBytes(sourceFiles: List<File>): ByteArray? {
    val parentDirs =
        sourceFiles
            .mapNotNull { it.parentFile }
            .distinctBy { it.absolutePath }
    for (dir in parentDirs) {
        if (!dir.isDirectory) continue
        val filesByLowerName =
            dir
                .listFiles()
                .orEmpty()
                .filter { it.isFile && it.canRead() }
                .associateBy { it.name.lowercase() }
        for (candidate in FOLDER_COVER_CANDIDATES) {
            val match = filesByLowerName[candidate] ?: continue
            val size = match.length()
            if (size in 1L..MAX_FOLDER_COVER_BYTES) {
                val bytes = runCatching { match.readBytes() }.getOrNull()
                if (bytes != null && bytes.isNotEmpty()) return bytes
            }
        }
    }
    return null
}

/** Natural filename order: `2.mp3` sorts before `10.mp3`. */
fun orderAudiobookFiles(files: List<File>): List<File> =
    files.sortedWith(
        Comparator { left, right ->
            val natural = naturalCompare(left.name, right.name)
            if (natural != 0) natural else left.name.compareTo(right.name, ignoreCase = true)
        },
    )

private fun naturalCompare(
    left: String,
    right: String,
): Int {
    val token = Regex("\\d+|\\D+")
    val leftParts = token.findAll(left.lowercase()).map { it.value }.toList()
    val rightParts = token.findAll(right.lowercase()).map { it.value }.toList()
    val shared = minOf(leftParts.size, rightParts.size)
    for (index in 0 until shared) {
        val l = leftParts[index]
        val r = rightParts[index]
        val bothDigits = l.all(Char::isDigit) && r.all(Char::isDigit)
        val result =
            if (bothDigits) {
                val lNumber = l.toLongOrNull() ?: Long.MAX_VALUE
                val rNumber = r.toLongOrNull() ?: Long.MAX_VALUE
                lNumber.compareTo(rNumber)
            } else {
                l.compareTo(r)
            }
        if (result != 0) return result
    }
    return leftParts.size.compareTo(rightParts.size)
}

fun fallbackAudiobookTitle(fileName: String): String = fileName.substringBeforeLast('.').trim().ifEmpty { "audiobook" }

fun resolveLocalAudiobookTitle(
    extracted: List<ExtractedAudiobookMetadata>,
    sourceFiles: List<File>,
    fallbackTitle: String?,
): String =
    extracted.firstNotNullOfOrNull { it.album?.takeIf { value -> value.isNotBlank() } }
        ?: fallbackTitle?.takeIf { it.isNotBlank() }
        ?: extracted.firstOrNull()?.title?.takeIf { it.isNotBlank() }
        ?: sourceFiles.firstOrNull()?.let { fallbackAudiobookTitle(it.name) }
        ?: "audiobook"

fun resolveLocalTrackTitle(
    metadata: ExtractedAudiobookMetadata,
    fileName: String,
    index: Int,
    bookTitle: String? = null,
): String {
    val metaTitle = metadata.title?.trim()?.takeIf { it.isNotEmpty() }
    val matchesBookOrAlbum =
        metaTitle != null &&
            (
                bookTitle?.trim()?.takeIf { it.isNotEmpty() }?.equals(metaTitle, ignoreCase = true) == true ||
                    metadata.album
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.equals(metaTitle, ignoreCase = true) == true
            )
    if (metaTitle != null && !matchesBookOrAlbum) {
        return metaTitle
    }
    return fallbackAudiobookTitle(fileName).takeIf { it.isNotBlank() && it != "audiobook" }
        ?: metaTitle
        ?: "Chapter ${index + 1}"
}

/**
 * Copies user-picked local `.mp3` / `.m4b` files into
 * `<audiobooksDir>/<bookId>/001.ext` and persists the unified library row,
 * ordered track manifest, embedded cover, and Supabase sync outbox entry.
 */
class LocalAudiobookImporter(
    private val bookDao: BookDao,
    private val trackDao: AudiobookTrackDao,
    private val outboxDao: SyncOutboxDao,
    private val coverStorage: CoverStorage? = null,
    private val audiobooksDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val metadataExtractor: AudiobookMetadataExtractor? = null,
) {
    suspend fun importAudiobook(
        userId: String,
        sourceFiles: List<File>,
        fallbackTitle: String? = null,
    ): Result<Book> =
        withContext(ioDispatcher) {
            if (userId.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("User is required to import an audiobook"))
            }
            val ordered = orderAudiobookFiles(sourceFiles.filter { it.exists() && isSupportedAudiobookFile(it) })
            if (ordered.isEmpty()) {
                return@withContext Result.failure(
                    IllegalArgumentException(
                        "No supported audiobook files (.mp3, .m4b, .m4a, .opus, .ogg, .flac, .aac) were selected",
                    ),
                )
            }
            val bookId = UUID.randomUUID().toString()
            val finalDir = File(audiobooksDir, bookId)
            try {
                if (!finalDir.mkdirs()) error("Audiobook directory unavailable")
                val extractor = metadataExtractor ?: AndroidAudiobookMetadataExtractor
                val prepared =
                    ordered.mapIndexed { index, source ->
                        val extension = source.extension.lowercase().takeIf { it in SUPPORTED_AUDIOBOOK_EXTENSIONS } ?: "mp3"
                        val destination = File(finalDir, "${(index + 1).toString().padStart(3, '0')}.$extension")
                        source.copyTo(destination, overwrite = true)
                        val metadata = extractor.extract(destination)
                        Triple(source, destination, metadata)
                    }
                val now = clock()
                val coverBytes =
                    prepared.firstNotNullOfOrNull { it.third.coverBytes }
                        ?: findFolderCoverBytes(ordered)
                val coverPath =
                    coverBytes?.let { bytes -> coverStorage?.saveCover(bookId, bytes)?.getOrNull() }
                val bookTitle =
                    resolveLocalAudiobookTitle(
                        extracted = prepared.map { it.third },
                        sourceFiles = ordered,
                        fallbackTitle = fallbackTitle,
                    )
                val author =
                    prepared
                        .mapNotNull { it.third.artist?.takeIf { value -> value.isNotBlank() } }
                        .firstOrNull()
                val genre =
                    prepared
                        .mapNotNull { it.third.genre?.takeIf { value -> value.isNotBlank() } }
                        .firstOrNull()
                val publishedDate =
                    prepared
                        .firstNotNullOfOrNull { it.third.year }
                        ?.toString()
                val trackEntities = mutableListOf<AudiobookTrackEntity>()
                var nextTrackIndex = 0
                prepared.forEachIndexed { fileIndex, (source, destination, metadata) ->
                    val ext = destination.extension.lowercase()
                    val chapters =
                        if (ext in MP4_CHAPTER_EXTENSIONS) {
                            Mp4ChapterParser.parse(destination, fallbackTotalDurationMs = metadata.durationMs)
                        } else {
                            emptyList()
                        }
                    if (chapters.isNotEmpty()) {
                        chapters.forEachIndexed { chapterIndex, chapter ->
                            trackEntities.add(
                                AudiobookTrackEntity(
                                    id = "$bookId:$nextTrackIndex",
                                    bookId = bookId,
                                    trackIndex = nextTrackIndex,
                                    title = chapter.title,
                                    localPath = destination.absolutePath,
                                    remoteUrl = "",
                                    startMs = chapter.startMs,
                                    durationMs = chapter.durationMs,
                                    byteSize = if (chapterIndex == 0) destination.length() else 0L,
                                ),
                            )
                            nextTrackIndex += 1
                        }
                    } else {
                        trackEntities.add(
                            AudiobookTrackEntity(
                                id = "$bookId:$nextTrackIndex",
                                bookId = bookId,
                                trackIndex = nextTrackIndex,
                                title = resolveLocalTrackTitle(metadata, source.name, fileIndex, bookTitle = bookTitle),
                                localPath = destination.absolutePath,
                                remoteUrl = "",
                                startMs = 0L,
                                durationMs = metadata.durationMs,
                                byteSize = destination.length(),
                            ),
                        )
                        nextTrackIndex += 1
                    }
                }
                val bookEntity =
                    BookEntity(
                        id = bookId,
                        title = bookTitle,
                        author = author,
                        coverPath = coverPath,
                        filePath = finalDir.absolutePath,
                        format = BookFormat.AUDIOBOOK.id,
                        totalPages = trackEntities.size,
                        chapterCount = trackEntities.size,
                        updatedAtEpochMillis = now,
                        readingState = ReadingState.TO_READ,
                        genre = genre,
                        publishedDate = publishedDate,
                        userId = userId,
                    )
                bookDao.upsert(bookEntity)
                trackDao.replaceTracksForBook(bookId, trackEntities)
                outboxDao.insert(
                    SyncOutboxEntity(
                        id = UUID.randomUUID().toString(),
                        entityType = SyncEntityType.BOOK.name,
                        entityId = bookId,
                        operation = SyncOperation.CREATE.name,
                        payloadJson = "{}",
                        createdAtEpochMillis = now,
                        userId = userId,
                    ),
                )
                Result.success(bookEntity.toDomain())
            } catch (err: Throwable) {
                finalDir.deleteRecursively()
                Result.failure(err)
            }
        }
}

private fun BookEntity.toDomain(): Book =
    Book(
        id = id,
        title = title,
        author = author,
        description = description,
        coverPath = coverPath,
        filePath = filePath,
        format = format,
        totalPages = totalPages,
        chapterCount = chapterCount,
        userRating = userRating,
        updatedAtEpochMillis = updatedAtEpochMillis,
        status = readingStatus,
        manualStatus = ReadingStatus.fromWire(readingStatus),
        isFavorite = isFavorite,
        readingState = readingState,
        startedAtEpochMillis = startedAtEpochMillis,
        completedAtEpochMillis = completedAtEpochMillis,
        progressUpdatedAtEpochMillis = progressUpdatedAtEpochMillis,
        stateVersion = stateVersion,
        genre = genre,
        language = language,
        publisher = publisher,
        tags = tags,
        publishedDate = publishedDate,
        sourceAddonId = sourceAddonId,
        sourceItemId = sourceItemId,
        isbn13 = isbn13,
    )
