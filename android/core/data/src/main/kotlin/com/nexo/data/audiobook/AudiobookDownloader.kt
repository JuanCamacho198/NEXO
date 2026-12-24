package com.nexo.data.audiobook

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
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.CatalogFileSource
import com.nexo.domain.model.ReadingState
import com.nexo.domain.model.ReadingStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Real chapter/byte progress emitted while an audiobook downloads offline. */
data class AudiobookDownloadProgress(
    val chaptersCompleted: Int,
    val totalChapters: Int,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val fraction: Float,
)

/** Lifecycle of the offline multi-track audiobook download. */
sealed interface AudiobookDownloadState {
    data object Idle : AudiobookDownloadState

    data class Downloading(
        val progress: AudiobookDownloadProgress,
    ) : AudiobookDownloadState

    data class Success(
        val book: Book,
    ) : AudiobookDownloadState

    data class Failure(
        val error: CatalogErrorCode?,
    ) : AudiobookDownloadState
}

/**
 * Downloads every chapter of a LibriVox audiobook into
 * `<app_files>/audiobooks/<bookId>/<001>.mp3` and persists the unified library
 * row, the ordered track manifest, and the catalog sync outbox entry.
 *
 * Cancellation and failure both remove the staging directory, so a broken run
 * never leaves orphan audio behind. Files are streamed through [CatalogFileSource]
 * (the same Ktor stack used by catalog EPUB/PDF downloads).
 */
class AudiobookDownloader(
    private val fileSource: CatalogFileSource,
    private val bookDao: BookDao,
    private val trackDao: AudiobookTrackDao,
    private val outboxDao: SyncOutboxDao,
    private val coverStorage: CoverStorage,
    private val audiobooksDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    fun download(
        userId: String,
        catalogBook: CatalogBook,
    ): Flow<AudiobookDownloadState> =
        channelFlow {
            send(AudiobookDownloadState.Idle)

            if (userId.isBlank()) {
                send(AudiobookDownloadState.Failure(CatalogErrorCode.UNAVAILABLE_DOWNLOAD))
                return@channelFlow
            }
            val tracks = catalogBook.tracks
            if (tracks.isEmpty() || tracks.any { it.remoteUrl.isBlank() }) {
                send(AudiobookDownloadState.Failure(CatalogErrorCode.UNAVAILABLE_DOWNLOAD))
                return@channelFlow
            }

            val existing = withContext(ioDispatcher) { bookDao.getBySourceItemId(catalogBook.id) }
            val bookId = existing?.id ?: UUID.randomUUID().toString()
            val finalDir = File(audiobooksDir, bookId)
            val stagingDir = File(audiobooksDir, "$bookId.part")
            val totalChapters = tracks.size
            val declaredTotalBytes = tracks.sumOf { it.byteSize.coerceAtLeast(0L) }
            var completedChapters = 0
            var completedBytes = 0L
            var renamed = false
            var committed = false

            try {
                withContext(ioDispatcher) {
                    if (stagingDir.exists()) stagingDir.deleteRecursively()
                    if (!stagingDir.mkdirs()) {
                        throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "audiobook dir unavailable")
                    }
                }
                send(
                    AudiobookDownloadState.Downloading(
                        progressOf(0, totalChapters, 0L, declaredTotalBytes),
                    ),
                )

                var currentBytes = 0L
                for ((index, track) in tracks.withIndex()) {
                    val destination = File(stagingDir, trackFileName(index))
                    var chapterBytes = 0L
                    withContext(ioDispatcher) {
                        fileSource.download(track.remoteUrl, destination) { bytesSoFar, _ ->
                            chapterBytes = bytesSoFar
                            val progress =
                                progressOf(
                                    chaptersCompleted = completedChapters,
                                    totalChapters = totalChapters,
                                    bytesDownloaded = completedBytes + bytesSoFar,
                                    totalBytes = declaredTotalBytes,
                                )
                            trySend(AudiobookDownloadState.Downloading(progress))
                        }
                    }
                    currentBytes = if (chapterBytes > 0L) chapterBytes else destination.length()
                    completedBytes += currentBytes
                    completedChapters = index + 1
                    send(
                        AudiobookDownloadState.Downloading(
                            progressOf(
                                chaptersCompleted = completedChapters,
                                totalChapters = totalChapters,
                                bytesDownloaded = completedBytes,
                                totalBytes = declaredTotalBytes,
                            ),
                        ),
                    )
                }

                val coverPath = downloadCoverIfAvailable(bookId, stagingDir, catalogBook.coverUrl)

                withContext(ioDispatcher) {
                    if (finalDir.exists()) finalDir.deleteRecursively()
                    if (!stagingDir.renameTo(finalDir)) {
                        throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "audiobook move failed")
                    }
                }
                renamed = true

                val now = clock()
                val bookEntity =
                    BookEntity(
                        id = bookId,
                        title = catalogBook.title,
                        author = catalogBook.authors.joinToString(", ").takeIf { it.isNotBlank() },
                        coverPath = coverPath,
                        filePath = finalDir.absolutePath,
                        format = BookFormat.AUDIOBOOK.id,
                        totalPages = totalChapters,
                        chapterCount = totalChapters,
                        description = catalogBook.description,
                        updatedAtEpochMillis = now,
                        readingState = existing?.readingState ?: ReadingState.TO_READ,
                        readingStatus = existing?.readingStatus,
                        language = catalogBook.languages.firstOrNull(),
                        userId = userId,
                        sourceAddonId = addonSourceIdOf(catalogBook.provider),
                        sourceItemId = catalogBook.id,
                    )
                val trackEntities =
                    tracks.mapIndexed { index, track ->
                        val localFile = File(finalDir, trackFileName(index))
                        AudiobookTrackEntity(
                            id = "$bookId:$index",
                            bookId = bookId,
                            trackIndex = index,
                            title = track.title.ifBlank { "Chapter ${index + 1}" },
                            localPath = localFile.absolutePath,
                            remoteUrl = track.remoteUrl,
                            durationMs = track.durationMs,
                            byteSize = if (track.byteSize > 0L) track.byteSize else localFile.length(),
                        )
                    }

                withContext(ioDispatcher) {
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
                }
                committed = true
                send(AudiobookDownloadState.Success(bookEntity.toDomain()))
            } catch (err: CancellationException) {
                throw err
            } catch (err: CatalogException) {
                send(AudiobookDownloadState.Failure(err.code))
            } catch (_: Throwable) {
                send(AudiobookDownloadState.Failure(CatalogErrorCode.UPSTREAM_ERROR))
            } finally {
                if (!committed) {
                    stagingDir.deleteRecursively()
                    if (renamed) finalDir.deleteRecursively()
                }
            }
        }

    /**
     * Saves an audiobook and its track manifest for instant streaming without
     * downloading audio bytes. Existing owned tracks (including offline
     * downloads) are preserved and returned as-is.
     */
    suspend fun saveForStreaming(
        userId: String,
        catalogBook: CatalogBook,
    ): Book? =
        withContext(ioDispatcher) {
            if (userId.isBlank()) return@withContext null
            val tracks = catalogBook.tracks
            if (tracks.isEmpty() || tracks.any { it.remoteUrl.isBlank() }) return@withContext null
            val existing = bookDao.getBySourceItemId(catalogBook.id)
            if (existing != null) {
                val existingTracks = trackDao.getTracksForBook(existing.id)
                if (existingTracks.isNotEmpty()) return@withContext existing.toDomain()
            }
            val bookId = existing?.id ?: UUID.randomUUID().toString()
            val now = clock()
            val bookEntity =
                BookEntity(
                    id = bookId,
                    title = catalogBook.title,
                    author = catalogBook.authors.joinToString(", ").takeIf { it.isNotBlank() },
                    coverPath = existing?.coverPath ?: catalogBook.coverUrl,
                    filePath = File(audiobooksDir, bookId).absolutePath,
                    format = BookFormat.AUDIOBOOK.id,
                    totalPages = tracks.size,
                    chapterCount = tracks.size,
                    description = catalogBook.description,
                    updatedAtEpochMillis = now,
                    readingState = existing?.readingState ?: ReadingState.TO_READ,
                    readingStatus = existing?.readingStatus,
                    language = catalogBook.languages.firstOrNull(),
                    userId = userId,
                    sourceAddonId = addonSourceIdOf(catalogBook.provider),
                    sourceItemId = catalogBook.id,
                )
            val trackEntities =
                tracks.mapIndexed { index, track ->
                    AudiobookTrackEntity(
                        id = "$bookId:$index",
                        bookId = bookId,
                        trackIndex = index,
                        title = track.title.ifBlank { "Chapter ${index + 1}" },
                        localPath = "",
                        remoteUrl = track.remoteUrl,
                        durationMs = track.durationMs,
                        byteSize = track.byteSize.coerceAtLeast(0L),
                    )
                }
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
            bookEntity.toDomain()
        }

    private suspend fun downloadCoverIfAvailable(
        bookId: String,
        stagingDir: File,
        coverUrl: String?,
    ): String? {
        if (coverUrl.isNullOrBlank()) return null
        return try {
            val tempCover = File(stagingDir, "cover.tmp")
            withContext(ioDispatcher) {
                fileSource.download(coverUrl, tempCover) { _, _ -> }
            }
            val bytes = withContext(ioDispatcher) { tempCover.readBytes() }
            withContext(ioDispatcher) { tempCover.delete() }
            coverStorage.saveCover(bookId, bytes).getOrNull()
        } catch (err: CancellationException) {
            throw err
        } catch (_: Throwable) {
            null
        }
    }

    private fun progressOf(
        chaptersCompleted: Int,
        totalChapters: Int,
        bytesDownloaded: Long,
        totalBytes: Long,
    ): AudiobookDownloadProgress {
        val fraction =
            when {
                totalBytes > 0L -> bytesDownloaded.toFloat() / totalBytes.toFloat()
                totalChapters > 0 -> chaptersCompleted.toFloat() / totalChapters.toFloat()
                else -> 0f
            }.coerceIn(0f, 1f)
        return AudiobookDownloadProgress(
            chaptersCompleted = chaptersCompleted,
            totalChapters = totalChapters,
            bytesDownloaded = bytesDownloaded,
            totalBytes = totalBytes,
            fraction = fraction,
        )
    }

    private fun trackFileName(index: Int): String = "${(index + 1).toString().padStart(3, '0')}.mp3"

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

    private companion object {
        val ADDON_ID_RE = Regex("^[0-9a-f]{16}$")

        fun addonSourceIdOf(source: String): String? =
            if (source.startsWith("addon:")) {
                source.removePrefix("addon:").takeIf { ADDON_ID_RE.matches(it) }
            } else {
                null
            }
    }
}
