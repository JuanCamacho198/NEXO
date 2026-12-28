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
 * Downloads chapters of a catalog audiobook into
 * `<app_files>/audiobooks/<bookId>/<001>.mp3` and persists the unified library
 * row, the ordered track manifest, and the catalog sync outbox entry.
 *
 * Each chapter streams into `<001>.mp3.part` and renames atomically on
 * completion. Completed chapters and in-progress `.part` files are preserved
 * across failures so retries skip finished chapters and resume partial ones
 * via HTTP Range. Supports single-chapter downloads and freeing offline audio
 * while keeping `remoteUrl` for streaming playback.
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
            val totalChapters = tracks.size

            try {
                withContext(ioDispatcher) {
                    if (!finalDir.exists() && !finalDir.mkdirs()) {
                        throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "audiobook dir unavailable")
                    }
                }

                // Persist the book & track manifest up-front so retries always
                // resolve the same bookId and preserve already-downloaded chapters.
                val nowStart = clock()
                val existingTracksByIndex =
                    withContext(ioDispatcher) {
                        trackDao.getTracksForBook(bookId).associateBy { it.trackIndex }
                    }
                val initialTrackEntities =
                    tracks
                        .mapIndexed { index, track ->
                            val localFile = File(finalDir, trackFileName(index))
                            val hasCompleteFile = localFile.exists() && localFile.length() > 0L
                            val existingTrack = existingTracksByIndex[index]
                            AudiobookTrackEntity(
                                id = "$bookId:$index",
                                bookId = bookId,
                                trackIndex = index,
                                title = track.title.ifBlank { existingTrack?.title ?: "Chapter ${index + 1}" },
                                localPath = if (hasCompleteFile) localFile.absolutePath else "",
                                remoteUrl = track.remoteUrl,
                                durationMs = track.durationMs,
                                byteSize =
                                    when {
                                        track.byteSize > 0L -> track.byteSize
                                        hasCompleteFile -> localFile.length()
                                        else -> existingTrack?.byteSize ?: 0L
                                    },
                            )
                        }.toMutableList()

                val baseBookEntity =
                    BookEntity(
                        id = bookId,
                        title = catalogBook.title,
                        author = catalogBook.authors.joinToString(", ").takeIf { it.isNotBlank() },
                        coverPath = existing?.coverPath ?: catalogBook.coverUrl,
                        filePath = finalDir.absolutePath,
                        format = BookFormat.AUDIOBOOK.id,
                        totalPages = totalChapters,
                        chapterCount = totalChapters,
                        description = catalogBook.description,
                        updatedAtEpochMillis = nowStart,
                        readingState = existing?.readingState ?: ReadingState.TO_READ,
                        readingStatus = existing?.readingStatus,
                        language = catalogBook.languages.firstOrNull(),
                        userId = userId,
                        sourceAddonId = addonSourceIdOf(catalogBook.provider),
                        sourceItemId = catalogBook.id,
                    )

                withContext(ioDispatcher) {
                    bookDao.upsert(baseBookEntity)
                    trackDao.replaceTracksForBook(bookId, initialTrackEntities)
                }

                val alreadyCompleted =
                    tracks.indices
                        .filter { index ->
                            val f = File(finalDir, trackFileName(index))
                            f.exists() && f.length() > 0L
                        }.toSet()
                val declaredTotalBytes =
                    tracks
                        .mapIndexed { index, track ->
                            val declared = track.byteSize.coerceAtLeast(0L)
                            if (declared > 0L) {
                                declared
                            } else if (index in alreadyCompleted) {
                                File(finalDir, trackFileName(index)).length()
                            } else {
                                0L
                            }
                        }.sum()

                var completedChapters = alreadyCompleted.size
                var completedBytes =
                    alreadyCompleted.sumOf { index -> File(finalDir, trackFileName(index)).length() }

                send(
                    AudiobookDownloadState.Downloading(
                        progressOf(completedChapters, totalChapters, completedBytes, declaredTotalBytes),
                    ),
                )

                for ((index, track) in tracks.withIndex()) {
                    if (index in alreadyCompleted) continue

                    val finalFile = File(finalDir, trackFileName(index))
                    val partFile = File(finalDir, trackPartFileName(index))
                    var chapterBytes = 0L
                    withContext(ioDispatcher) {
                        fileSource.download(track.remoteUrl, partFile) { bytesSoFar, _ ->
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
                        if (finalFile.exists()) finalFile.delete()
                        if (!partFile.renameTo(finalFile)) {
                            throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "audiobook move failed")
                        }
                    }
                    val actualBytes = finalFile.length().takeIf { it > 0L } ?: chapterBytes
                    completedBytes += actualBytes
                    completedChapters += 1

                    initialTrackEntities[index] =
                        initialTrackEntities[index].copy(
                            localPath = finalFile.absolutePath,
                            byteSize = if (track.byteSize > 0L) track.byteSize else actualBytes,
                        )
                    withContext(ioDispatcher) {
                        trackDao.replaceTracksForBook(bookId, initialTrackEntities.toList())
                    }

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

                val coverPath =
                    downloadCoverIfAvailable(bookId, finalDir, catalogBook.coverUrl)
                        ?: baseBookEntity.coverPath

                val now = clock()
                val finalBookEntity =
                    baseBookEntity.copy(
                        coverPath = coverPath,
                        updatedAtEpochMillis = now,
                    )

                withContext(ioDispatcher) {
                    bookDao.upsert(finalBookEntity)
                    trackDao.replaceTracksForBook(bookId, initialTrackEntities.toList())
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
                send(AudiobookDownloadState.Success(finalBookEntity.toDomain()))
            } catch (err: CancellationException) {
                throw err
            } catch (err: CatalogException) {
                send(AudiobookDownloadState.Failure(err.code))
            } catch (_: Throwable) {
                send(AudiobookDownloadState.Failure(CatalogErrorCode.UPSTREAM_ERROR))
            }
        }

    /**
     * Downloads a single chapter on demand for an existing audiobook in the
     * library. Skips the network if the chapter is already on disk with size > 0,
     * and resumes from `.part` via HTTP Range if a prior attempt was interrupted.
     */
    suspend fun downloadChapter(
        bookId: String,
        trackIndex: Int,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): Result<AudiobookTrackEntity> =
        withContext(ioDispatcher) {
            try {
                if (bookId.isBlank() || trackIndex < 0) {
                    return@withContext Result.failure(
                        CatalogException(CatalogErrorCode.UNAVAILABLE_DOWNLOAD, "invalid chapter request"),
                    )
                }
                val tracks = trackDao.getTracksForBook(bookId)
                val targetIndex = tracks.indexOfFirst { it.trackIndex == trackIndex }
                if (targetIndex == -1) {
                    return@withContext Result.failure(
                        CatalogException(CatalogErrorCode.NOT_FOUND, "chapter $trackIndex not found"),
                    )
                }
                val target = tracks[targetIndex]
                val remoteUrl =
                    target.remoteUrl?.takeIf { it.isNotBlank() }
                        ?: return@withContext Result.failure(
                            CatalogException(CatalogErrorCode.UNAVAILABLE_DOWNLOAD, "chapter has no remoteUrl"),
                        )

                val finalDir = File(audiobooksDir, bookId)
                if (!finalDir.exists() && !finalDir.mkdirs()) {
                    return@withContext Result.failure(
                        CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "audiobook dir unavailable"),
                    )
                }
                val finalFile = File(finalDir, trackFileName(trackIndex))
                val partFile = File(finalDir, trackPartFileName(trackIndex))

                if (!finalFile.exists() || finalFile.length() == 0L) {
                    fileSource.download(remoteUrl, partFile, onProgress)
                    if (finalFile.exists()) finalFile.delete()
                    if (!partFile.renameTo(finalFile)) {
                        return@withContext Result.failure(
                            CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "audiobook move failed"),
                        )
                    }
                } else {
                    val existingSize = finalFile.length()
                    onProgress(existingSize, existingSize)
                }

                val updatedTrack =
                    target.copy(
                        localPath = finalFile.absolutePath,
                        byteSize = if (target.byteSize > 0L) target.byteSize else finalFile.length(),
                    )
                val updatedTracks =
                    tracks.map { if (it.trackIndex == trackIndex) updatedTrack else it }
                trackDao.replaceTracksForBook(bookId, updatedTracks)
                Result.success(updatedTrack)
            } catch (err: CancellationException) {
                throw err
            } catch (err: CatalogException) {
                Result.failure(err)
            } catch (err: Throwable) {
                Result.failure(CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "chapter download failed"))
            }
        }

    /**
     * Deletes all local audio files (and `.part` files) for [bookId] while
     * keeping the book in the library and preserving `remoteUrl` on every track
     * so playback can continue via streaming.
     *
     * Local-only tracks (with no `remoteUrl`) are left untouched.
     */
    suspend fun removeOfflineAudio(bookId: String): Boolean =
        withContext(ioDispatcher) {
            if (bookId.isBlank()) return@withContext false
            val tracks = trackDao.getTracksForBook(bookId)
            val finalDir = File(audiobooksDir, bookId)
            var changed = false

            val updatedTracks =
                tracks.map { track ->
                    if (track.remoteUrl.isNullOrBlank()) {
                        track
                    } else {
                        if (deleteTrackFiles(finalDir, track.trackIndex, track.localPath)) {
                            changed = true
                        }
                        if (!track.localPath.isNullOrBlank()) {
                            changed = true
                            track.copy(localPath = "")
                        } else {
                            track
                        }
                    }
                }

            if (tracks.isEmpty() && finalDir.exists()) {
                finalDir.listFiles()?.forEach { file ->
                    if (file.isFile && (file.name.endsWith(".mp3") || file.name.endsWith(".mp3.part"))) {
                        if (file.delete()) changed = true
                    }
                }
            }

            if (finalDir.exists() && finalDir.listFiles().isNullOrEmpty()) {
                finalDir.delete()
            }

            if (tracks.isNotEmpty() && changed) {
                trackDao.replaceTracksForBook(bookId, updatedTracks)
            }
            changed
        }

    /**
     * Deletes the local audio file (and any `.part` file) for a single chapter
     * while keeping its `remoteUrl` intact so it can still be streamed.
     */
    suspend fun deleteChapterDownload(
        bookId: String,
        trackIndex: Int,
    ): Boolean =
        withContext(ioDispatcher) {
            if (bookId.isBlank() || trackIndex < 0) return@withContext false
            val tracks = trackDao.getTracksForBook(bookId)
            val target = tracks.firstOrNull { it.trackIndex == trackIndex } ?: return@withContext false
            if (target.remoteUrl.isNullOrBlank()) return@withContext false

            val finalDir = File(audiobooksDir, bookId)
            var changed = deleteTrackFiles(finalDir, trackIndex, target.localPath)
            if (!target.localPath.isNullOrBlank()) {
                changed = true
            }
            if (finalDir.exists() && finalDir.listFiles().isNullOrEmpty()) {
                finalDir.delete()
            }
            if (changed) {
                val updatedTracks =
                    tracks.map { if (it.trackIndex == trackIndex) it.copy(localPath = "") else it }
                trackDao.replaceTracksForBook(bookId, updatedTracks)
            }
            changed
        }

    private fun deleteTrackFiles(
        finalDir: File,
        trackIndex: Int,
        localPath: String?,
    ): Boolean {
        var deleted = false
        if (!localPath.isNullOrBlank()) {
            val storedFile = File(localPath)
            if (storedFile.exists() && storedFile.delete()) deleted = true
            val storedPart = File("$localPath.part")
            if (storedPart.exists() && storedPart.delete()) deleted = true
        }
        val expectedFile = File(finalDir, trackFileName(trackIndex))
        if (expectedFile.exists() && expectedFile.delete()) deleted = true
        val expectedPart = File(finalDir, trackPartFileName(trackIndex))
        if (expectedPart.exists() && expectedPart.delete()) deleted = true
        return deleted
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

    private fun trackPartFileName(index: Int): String = "${trackFileName(index)}.part"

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
