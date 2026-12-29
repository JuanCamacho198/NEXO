package com.nexo.domain.repository

import com.nexo.domain.model.Book
import com.nexo.domain.model.BookImportRequest
import com.nexo.domain.model.ReadingProgress
import com.nexo.domain.model.ReadingStatus
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.io.InputStream

interface LibraryRepository {
    fun observeLibrary(userId: String): Flow<List<Book>>

    fun observeBookById(
        bookId: String,
        userId: String,
    ): Flow<Book?>

    fun observeProgressForBook(
        bookId: String,
        userId: String,
    ): Flow<ReadingProgress?>

    /** Ordered audiobook tracks for [bookId]; empty for non-audio books or unwired fakes. */
    fun observeAudiobookTracks(bookId: String): Flow<List<com.nexo.domain.model.AudiobookTrack>> = kotlinx.coroutines.flow.flowOf(emptyList())

    fun observeTotalReadingTime(userId: String): Flow<Long>

    fun observeReadingTimeByBook(userId: String): Flow<Map<String, Long>>

    suspend fun importBookFromEpub(
        userId: String,
        request: BookImportRequest,
        inputStreamProvider: suspend () -> InputStream?,
    ): Result<Book>

    suspend fun importBookFromPdf(
        userId: String,
        request: BookImportRequest,
        file: java.io.File,
    ): Result<Book>

    suspend fun importBookFromCbz(
        userId: String,
        request: BookImportRequest,
        file: File,
    ): Result<Book> = Result.failure(UnsupportedOperationException("CBZ import unavailable"))

    suspend fun deleteBook(
        bookId: String,
        userId: String,
    ): Result<Unit>

    /** Local-only delete: soft-delete locally without queuing a cloud tombstone. */
    suspend fun deleteBookLocalOnly(
        bookId: String,
        userId: String,
    ): Result<Unit>

    /** [halfUnits] is 1..10 (10 = 5 stars); null clears the rating. Stamped now and queued for sync. */
    suspend fun setRating(
        bookId: String,
        userId: String,
        halfUnits: Int?,
    )

    /** Null returns the book to automatic status (see `resolveReadingStatus`). */
    suspend fun setStatus(
        bookId: String,
        userId: String,
        status: ReadingStatus?,
    ): Result<Unit>

    suspend fun setFavorite(
        bookId: String,
        userId: String,
        favorite: Boolean,
    ): Result<Unit>

    suspend fun updateBookMetadata(
        bookId: String,
        userId: String,
        title: String,
        author: String?,
        description: String?,
        coverPath: String?,
        genre: String?,
        language: String?,
        publisher: String?,
        tags: String?,
        publishedDate: String?,
    ): Result<Unit>

    /**
     * The explicit per-book "refresh metadata" action: re-asks the metadata
     * addons for [bookId] with the response cache bypassed and writes whatever
     * they could contribute into the blanks. Returns `true` when the row changed.
     *
     * Default `false` keeps lightweight fakes and partial implementations
     * compiling; the production repository overrides it.
     */
    suspend fun refreshLibraryMetadata(
        bookId: String,
        userId: String,
    ): Result<Boolean> = Result.success(false)

    suspend fun getBookById(
        bookId: String,
        userId: String,
    ): Book?

    /**
     * Best-effort duplicate lookup used before a catalog download: returns an
     * active library book with the same title (case-insensitive) and, when
     * both sides carry an author, the same author. Returns `null` when absent.
     *
     * Default `null` keeps lightweight fakes and partial implementations
     * compiling; the production repository overrides it.
     */
    suspend fun findBookByTitleAndAuthor(
        title: String,
        author: String?,
        userId: String,
    ): Book? = null

    /**
     * Ownership lookup for addon sources: returns the active library book that
     * carries [sourceItemId] (the frozen protocol id, e.g. `gutenberg:1342`),
     * or `null` when the library does not own it yet.
     *
     * Default `null` keeps lightweight fakes and partial implementations
     * compiling; the production repository overrides it.
     */
    suspend fun findOwned(sourceItemId: String): Book? = null

    suspend fun startReading(
        bookId: String,
        userId: String,
    ): Result<Unit> = Result.success(Unit)

    suspend fun updateReadingProgress(
        bookId: String,
        userId: String,
        progress: Float,
    ): Result<Unit> = Result.success(Unit)

    suspend fun completeReading(
        bookId: String,
        userId: String,
    ): Result<Unit> = Result.success(Unit)

    /**
     * Imports local `.mp3` / `.m4b` files as one audiobook in the library.
     * Default failure keeps lightweight fakes compiling; production copies
     * files, extracts metadata, and enqueues the Supabase outbox entry.
     */
    suspend fun importLocalAudiobook(
        userId: String,
        files: List<File>,
        fallbackTitle: String? = null,
    ): Result<Book> = Result.failure(UnsupportedOperationException("Local audiobook import unavailable"))
}
