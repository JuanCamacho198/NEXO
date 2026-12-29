package com.nexo.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.nexo.data.cbz.CbzArchive
import com.nexo.data.epub.EpubMetadata
import com.nexo.data.epub.EpubParserService
import com.nexo.data.local.dao.AudiobookTrackDao
import com.nexo.data.local.dao.BookDao
import com.nexo.data.local.dao.ReadingProgressDao
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.AudiobookTrackEntity
import com.nexo.data.local.entity.BookEntity
import com.nexo.data.local.entity.ReadingProgressEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.local.entity.legacyStatus
import com.nexo.data.metadata.FilenameMetadataParser
import com.nexo.data.metadata.IsbnExtractor
import com.nexo.data.metadata.MetadataSanitizer
import com.nexo.data.pdf.PdfParserService
import com.nexo.data.remote.addons.LibraryMetaSource
import com.nexo.data.remote.drive.coverFailureError
import com.nexo.data.storage.CoverStorage
import com.nexo.debug.DebugLog
import com.nexo.domain.model.AudiobookTrack
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.BookImportRequest
import com.nexo.domain.model.DuplicateBookException
import com.nexo.domain.model.ReadingProgress
import com.nexo.domain.model.ReadingStatus
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.sync.OutboxDrainScheduler
import com.nexo.domain.sync.SyncSettleGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.cover
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID

// TODO: make PagingConfig config-driven (pageSize, prefetchDistance) — currently pageSize=20
// is hardcoded in RepositoryImpl. Derive from screen metrics or server page size (R13).
class LibraryRepositoryImpl(
    private val appContext: Context,
    private val bookDao: BookDao,
    private val readingStatsDao: com.nexo.data.local.dao.ReadingStatsDao,
    private val epubParserService: EpubParserService,
    private val pdfParserService: PdfParserService,
    private val coverStorage: CoverStorage,
    private val readingProgressDao: ReadingProgressDao,
    private val outboxDao: SyncOutboxDao,
    private val audiobookTrackDao: AudiobookTrackDao? = null,
    /**
     * Gates local backing-file deletion on sync having settled. Defaults to an
     * already-settled gate so non-wired callers (and tests) keep the previous
     * behavior; production wires the orchestrator-backed gate.
     */
    private val settleGate: SyncSettleGate = SyncSettleGate { true },
    /**
     * S6 scheduler seam. Nullable so tests keep the previous local-only
     * behavior; production injects the WorkManager-backed scheduler and a drain
     * is requested after a successful book outbox enqueue.
     */
    private val drainScheduler: OutboxDrainScheduler? = null,
    stampClock: () -> Long = System::currentTimeMillis,
    /**
     * Metadata-addon enrichment, resolved lazily so the repository can be built
     * before the network module. Absent ⇒ import writes exactly what the file
     * said and nothing is ever asked over the network.
     */
    private val libraryMeta: () -> LibraryMetaSource? = { null },
    private val localAudiobookImporter: com.nexo.data.audiobook.LocalAudiobookImporter? = null,
) : LibraryRepository {
    private val userState = BookUserStateWriter(bookDao, outboxDao, drainScheduler, stampClock)

    /**
     * Books whose cover backfill has already been attempted this process, so a
     * book with no recoverable cover is not re-opened on every library emission.
     */
    private val coverBackfillAttempted = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /**
     * Repo-scoped, IO-bound scope for the lazy cover backfill. Independent of
     * any single collector: if the library screen is left mid-heal, the heal
     * still completes and persists.
     */
    private val backfillScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun observeLibrary(userId: String): Flow<List<Book>> =
        combine(bookDao.observeAllBooks(userId), readingProgressDao.observeAll(userId)) { books, progresses ->
            val progressById = progresses.associateBy { it.bookId }
            books.map { entity ->
                val canonical = progressById[entity.id]
                if (canonical != null) entity.toDomainWithCanonical(canonical) else entity.toDomain()
            }
        }.onEach { books -> scheduleCoverBackfill(books, userId) }

    override fun observeBookById(
        bookId: String,
        userId: String,
    ): Flow<Book?> =
        bookDao.observeBookById(bookId, userId).combine(readingProgressDao.observeProgressForBook(bookId, userId)) { entity, canonical ->
            entity?.let { if (canonical != null) it.toDomainWithCanonical(canonical) else it.toDomain() }
        }

    override fun observeProgressForBook(
        bookId: String,
        userId: String,
    ): Flow<ReadingProgress?> = readingProgressDao.observeProgressForBook(bookId, userId).map { it?.toDomain() }

    override fun observeAudiobookTracks(bookId: String): Flow<List<AudiobookTrack>> =
        audiobookTrackDao?.observeTracksForBook(bookId)?.map { tracks -> tracks.map { it.toDomain() } }
            ?: kotlinx.coroutines.flow.flowOf(emptyList())

    override fun observeTotalReadingTime(userId: String): Flow<Long> = readingStatsDao.observeTotalMinutesReadForUser(userId).map { it ?: 0L }

    override fun observeReadingTimeByBook(userId: String): Flow<Map<String, Long>> =
        readingStatsDao.observeAllStats(userId).map { stats ->
            stats.associate { it.bookId to it.totalMinutesRead }
        }

    override suspend fun importBookFromEpub(
        userId: String,
        request: BookImportRequest,
        inputStreamProvider: suspend () -> InputStream?,
    ): Result<Book> =
        runCatching {
            val inputStream =
                inputStreamProvider()
                    ?: throw IllegalArgumentException("Unable to open EPUB stream")
            val metadata = epubParserService.extractMetadata(inputStream).getOrThrow()
            val now = System.currentTimeMillis()
            val bookId = UUID.randomUUID().toString()

            // Primary: extract cover via Readium Publication.cover()
            // Fallback: use existing OPF-based cover bytes from metadata.
            // Auto-generated simple-format fallback covers keep their generated
            // filename marker so Open Library cover enrichment stays offered.
            val coverBytes =
                if (metadata.isGeneratedCover) {
                    metadata.coverImageBytes ?: extractReadiumCover(request.sourcePath)
                } else {
                    extractReadiumCover(request.sourcePath) ?: metadata.coverImageBytes
                }

            val coverPath =
                coverBytes?.let { bytes ->
                    if (metadata.isGeneratedCover) {
                        persistGeneratedCoverNonBlocking(bookId, bytes)
                    } else {
                        persistCoverNonBlocking(bookId, bytes)
                    }
                }
            val parsedFallback = request.fallbackTitle?.let(FilenameMetadataParser::parse)
            val resolvedTitle =
                metadata.title
                    .trim()
                    .takeIf { !MetadataSanitizer.isJunkTitle(it) }
                    ?: parsedFallback?.title?.takeIf { it.isNotBlank() }
                    ?: request.fallbackTitle?.takeIf { it.isNotBlank() }
                    ?: "Untitled"
            val resolvedAuthor =
                MetadataSanitizer.normalizeAuthor(metadata.author)
                    ?: parsedFallback?.author
            val resolvedIsbn13 =
                request.isbn13
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { IsbnExtractor.normalize(it) ?: it }
                    ?: metadata.isbn13

            val book =
                Book(
                    id = bookId,
                    title = resolvedTitle,
                    author = resolvedAuthor,
                    description = metadata.description,
                    coverPath = coverPath,
                    filePath = request.sourcePath,
                    format = BookFormat.EPUB.id,
                    totalPages = metadata.estimatedPageCount,
                    chapterCount = metadata.chapterCount.takeIf { it > 0 },
                    // EPUB metadata does not expose a genre — it stays null until the
                    // user assigns one in the editor.
                    genre = null,
                    language = metadata.language,
                    publisher = metadata.publisher,
                    tags = metadata.tags.joinToString(", ").takeIf { it.isNotBlank() },
                    publishedDate = metadata.publishedDate ?: parsedFallback?.year,
                    sourceAddonId = request.sourceAddonId,
                    sourceItemId = request.sourceItemId,
                    isbn13 = resolvedIsbn13,
                    updatedAtEpochMillis = now,
                )

            val contentHash = computeSha256(request.sourcePath)
            throwIfAlreadyImported(contentHash, userId)
            bookDao.upsert(book.toEntity(userId).copy(contentHash = contentHash))
            // The row exists now, so the metadata addons can be asked about it.
            val enriched = enrichFromMetadataAddons(book, userId)
            queueBookOutboxEntry(bookId, userId)
            enriched
        }.onFailure { logImportFailure(BookFormat.EPUB, it) }

    override suspend fun importBookFromPdf(
        userId: String,
        request: BookImportRequest,
        file: java.io.File,
    ): Result<Book> =
        runCatching {
            val metadata = pdfParserService.extractMetadata(file).getOrThrow()
            val now = System.currentTimeMillis()
            val bookId = UUID.randomUUID().toString()

            val coverPath =
                metadata.coverBytes
                    ?.let { persistCoverNonBlocking(bookId, it) }
            val parsedFallback = request.fallbackTitle?.let(FilenameMetadataParser::parse)
            val resolvedTitle =
                metadata.title
                    ?.trim()
                    ?.takeIf { !MetadataSanitizer.isJunkTitle(it) }
                    ?: parsedFallback?.title?.takeIf { it.isNotBlank() }
                    ?: request.fallbackTitle?.takeIf { it.isNotBlank() }
                    ?: "Untitled"
            val resolvedAuthor =
                MetadataSanitizer.normalizeAuthor(metadata.author)
                    ?: parsedFallback?.author
            val resolvedIsbn13 =
                request.isbn13
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { IsbnExtractor.normalize(it) ?: it }
                    ?: metadata.isbn13

            val book =
                Book(
                    id = bookId,
                    title = resolvedTitle,
                    author = resolvedAuthor,
                    description = metadata.description,
                    coverPath = coverPath,
                    filePath = request.sourcePath,
                    format = BookFormat.PDF.id,
                    totalPages = metadata.pageCount,
                    language = metadata.language,
                    tags = metadata.tags.joinToString(", ").takeIf { it.isNotBlank() },
                    publishedDate = parsedFallback?.year,
                    sourceAddonId = request.sourceAddonId,
                    sourceItemId = request.sourceItemId,
                    isbn13 = resolvedIsbn13,
                    updatedAtEpochMillis = now,
                )

            val contentHash = withContext(Dispatchers.IO) { computeSha256(file.absolutePath) }
            throwIfAlreadyImported(contentHash, userId)
            bookDao.upsert(book.toEntity(userId).copy(contentHash = contentHash))
            val enriched = enrichFromMetadataAddons(book, userId)
            queueBookOutboxEntry(bookId, userId)
            enriched
        }.onFailure { logImportFailure(BookFormat.PDF, it) }

    override suspend fun importBookFromCbz(
        userId: String,
        request: BookImportRequest,
        file: File,
    ): Result<Book> =
        runCatching {
            val (pageCount, comicInfo, coverBytes) =
                withContext(Dispatchers.IO) {
                    CbzArchive.open(file).use { archive ->
                        if (archive.pageCount == 0) {
                            throw IllegalArgumentException("CBZ archive contains no supported images")
                        }
                        Triple(archive.pageCount, archive.comicInfo, archive.extractCoverBytes())
                    }
                }
            val now = System.currentTimeMillis()
            val bookId = UUID.randomUUID().toString()

            val coverPath = coverBytes?.let { persistCoverNonBlocking(bookId, it) }
            val parsedFallback = request.fallbackTitle?.let(FilenameMetadataParser::parse)
            val resolvedTitle =
                comicInfo
                    ?.displayTitle
                    ?.trim()
                    ?.takeIf { !MetadataSanitizer.isJunkTitle(it) }
                    ?: parsedFallback?.title?.takeIf { it.isNotBlank() }
                    ?: request.fallbackTitle?.takeIf { it.isNotBlank() }
                    ?: "Untitled"
            val resolvedAuthor =
                MetadataSanitizer.normalizeAuthor(comicInfo?.displayAuthor)
                    ?: parsedFallback?.author
            val resolvedIsbn13 =
                request.isbn13
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { IsbnExtractor.normalize(it) ?: it }

            val book =
                Book(
                    id = bookId,
                    title = resolvedTitle,
                    author = resolvedAuthor,
                    description = comicInfo?.summary?.takeIf { it.isNotBlank() },
                    coverPath = coverPath,
                    filePath = request.sourcePath,
                    format = BookFormat.CBZ.id,
                    totalPages = pageCount,
                    genre = comicInfo?.genre?.takeIf { it.isNotBlank() },
                    language = comicInfo?.languageIso?.takeIf { it.isNotBlank() },
                    publisher = comicInfo?.publisher?.takeIf { it.isNotBlank() },
                    publishedDate = comicInfo?.year?.toString() ?: parsedFallback?.year,
                    sourceAddonId = request.sourceAddonId,
                    sourceItemId = request.sourceItemId,
                    isbn13 = resolvedIsbn13,
                    series = comicInfo?.series?.trim()?.takeIf { it.isNotEmpty() },
                    seriesIndex = comicInfo?.number?.trim()?.toFloatOrNull(),
                    updatedAtEpochMillis = now,
                )

            val contentHash = withContext(Dispatchers.IO) { computeSha256(file.absolutePath) }
            throwIfAlreadyImported(contentHash, userId)
            bookDao.upsert(book.toEntity(userId).copy(contentHash = contentHash))
            val enriched = enrichFromMetadataAddons(book, userId)
            queueBookOutboxEntry(bookId, userId)
            enriched
        }.onFailure { logImportFailure(BookFormat.CBZ, it) }

    /**
     * Duplicate rule: identical bytes already imported are not imported
     * twice. Surfaced as DuplicateBookException so the caller can render a
     * neutral "already in library" outcome instead of a failure.
     */
    private suspend fun throwIfAlreadyImported(
        contentHash: String?,
        userId: String,
    ) {
        val existing = contentHash?.let { hash -> bookDao.observeAllBooks(userId).first().firstOrNull { it.contentHash == hash } }
        if (existing != null) throw DuplicateBookException(existingBookId = existing.id)
    }

    /** Class and origin only: the message can carry the book's path. */
    private fun logImportFailure(
        format: BookFormat,
        err: Throwable,
    ) {
        if (err is DuplicateBookException || err is CancellationException) return
        DebugLog.warn("LibraryImport", "${format.id} import failed: ${err.javaClass.name} at ${err.stackTrace.firstOrNull()}")
    }

    override suspend fun getBookById(
        bookId: String,
        userId: String,
    ): Book? = bookDao.getBookById(bookId, userId)?.toDomain()

    override suspend fun findBookByTitleAndAuthor(
        title: String,
        author: String?,
        userId: String,
    ): Book? {
        val requestedAuthor = author?.trim().orEmpty()
        return bookDao
            .observeAllBooks(userId)
            .first()
            .firstOrNull { candidate ->
                candidate.title.equals(title, ignoreCase = true) &&
                    (
                        requestedAuthor.isEmpty() ||
                            candidate.author
                                ?.trim()
                                .orEmpty()
                                .equals(requestedAuthor, ignoreCase = true)
                    )
            }?.toDomain()
    }

    override suspend fun findOwned(sourceItemId: String): Book? {
        if (sourceItemId.isBlank()) return null
        return bookDao.getBySourceItemId(sourceItemId)?.toDomain()
    }

    override suspend fun startReading(
        bookId: String,
        userId: String,
    ): Result<Unit> =
        runCatching {
            bookDao.startReading(bookId, userId, System.currentTimeMillis())
        }

    override suspend fun updateReadingProgress(
        bookId: String,
        userId: String,
        progress: Float,
    ): Result<Unit> =
        runCatching {
            val bounded = progress.coerceIn(0f, 100f)
            bookDao.updateReadingProgress(bookId, userId, bounded, System.currentTimeMillis())
        }

    override suspend fun completeReading(
        bookId: String,
        userId: String,
    ): Result<Unit> =
        runCatching {
            bookDao.completeReading(bookId, userId, System.currentTimeMillis())
        }

    override suspend fun deleteBook(
        bookId: String,
        userId: String,
    ): Result<Unit> =
        runCatching {
            // Capture the local backing path BEFORE the soft-delete — the row is
            // excluded from observeAllBooks() once deleted_at is set.
            val backingPath = bookDao.getBookById(bookId, userId)?.filePath
            // Clean up cover file first (idempotent — no-op if missing)
            coverStorage.deleteCover(bookId).getOrNull()
            val now = System.currentTimeMillis()
            bookDao.deleteBook(bookId, userId, now)
            readingStatsDao.deleteForBook(bookId, userId)
            audiobookTrackDao?.deleteTracksForBook(bookId)
            queueBookOutboxEntry(bookId, userId, SyncOperation.DELETE)
            deleteBackingFileIfSettled(backingPath, bookId, userId)
        }

    override suspend fun deleteBookLocalOnly(
        bookId: String,
        userId: String,
    ): Result<Unit> =
        runCatching {
            val backingPath = bookDao.getBookById(bookId, userId)?.filePath
            coverStorage.deleteCover(bookId).getOrNull()
            val now = System.currentTimeMillis()
            bookDao.deleteBook(bookId, userId, now)
            readingStatsDao.deleteForBook(bookId, userId)
            audiobookTrackDao?.deleteTracksForBook(bookId)
            // Local only — do NOT queue a DELETE tombstone so the Drive file is kept
            // (mirrors desktop handleHideBook). Also drop any pending DELETE for this
            // book so a previously-queued cloud delete does not resurrect.
            try {
                val pending =
                    outboxDao.getPendingItems(userId).filter {
                        it.entityType == SyncEntityType.BOOK.name && it.entityId == bookId && it.operation == SyncOperation.DELETE.name
                    }
                pending.forEach { outboxDao.deleteById(it.id, userId) }
            } catch (_: Exception) {
            }
            deleteBackingFileIfSettled(backingPath, bookId, userId)
        }

    /**
     * Deletes a book's local backing file once sync has settled. Rules:
     *  - Only regular files inside the app's internal `filesDir` are removed;
     *    SAF/`content://` imports and any external original are left untouched,
     *    and remote/Drive bytes are never touched (this is a local-only clean).
     *  - A path still referenced by another live book row is kept (dedup by path).
     *  - When the settle gate reports `false` (timeout/active sync) the file is
     *    left for the orphan sweep instead of blocking the delete.
     */
    private suspend fun deleteBackingFileIfSettled(
        filePath: String?,
        bookId: String,
        userId: String,
    ) {
        if (filePath.isNullOrBlank()) return
        val file = File(filePath)
        if (!file.exists()) return
        if (!isInsideAppFilesDir(file)) return
        if (!settleGate.awaitSettled()) return
        val referencedElsewhere =
            bookDao.observeAllBooks(userId).first().any { other ->
                other.id != bookId && other.filePath == filePath
            }
        if (referencedElsewhere) return
        if (file.isDirectory) {
            file.deleteRecursively()
        } else {
            file.delete()
        }
    }

    /** True when [file] resolves under this app's internal `filesDir`. */
    private fun isInsideAppFilesDir(file: File): Boolean =
        runCatching {
            val root = appContext.filesDir.canonicalPath
            file.canonicalPath.startsWith("$root${File.separator}")
        }.getOrDefault(false)

    override suspend fun setRating(
        bookId: String,
        userId: String,
        rating: Int?,
    ) {
        userState.setRating(bookId, userId, rating)
    }

    override suspend fun setStatus(
        bookId: String,
        userId: String,
        status: ReadingStatus?,
    ): Result<Unit> = runCatching { userState.setStatus(bookId, userId, status) }

    override suspend fun setFavorite(
        bookId: String,
        userId: String,
        favorite: Boolean,
    ): Result<Unit> = runCatching { userState.setFavorite(bookId, userId, favorite) }

    override suspend fun updateBookMetadata(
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
    ): Result<Unit> =
        runCatching {
            bookDao.updateMetadata(
                bookId = bookId,
                userId = userId,
                title = title,
                author = author,
                description = description,
                coverPath = coverPath,
                genre = genre,
                language = language,
                publisher = publisher,
                tags = tags,
                publishedDate = publishedDate,
                updatedAt = System.currentTimeMillis(),
            )
            // Queue a BOOK UPDATE so the edited metadata reaches the cloud. The
            // remotePath guard in SupabaseBookCatalogSync.processBookItem still
            // defers books without a remote file to the Drive push.
            queueBookOutboxEntry(bookId, userId, SyncOperation.UPDATE)
        }

    /**
     * The explicit per-book "refresh metadata" action: re-asks the metadata
     * addons with the response cache bypassed and writes whatever they could
     * contribute into the blanks. `false` means nothing was fillable.
     */
    override suspend fun refreshLibraryMetadata(
        bookId: String,
        userId: String,
    ): Result<Boolean> =
        runCatching {
            val book = bookDao.getBookById(bookId, userId)?.toDomain() ?: return@runCatching false
            val source = libraryMeta() ?: return@runCatching false
            val enriched = source.enrich(book, force = true) ?: return@runCatching false
            writeMergedMetadata(enriched, userId)
            queueBookOutboxEntry(bookId, userId, SyncOperation.UPDATE)
            true
        }

    /**
     * Import-time enrichment, after the row exists. Silent by contract: a failing
     * addon — or none configured at all — leaves the imported row exactly as the
     * file described it.
     */
    private suspend fun enrichFromMetadataAddons(
        book: Book,
        userId: String,
    ): Book {
        val source = libraryMeta() ?: return book
        val enriched =
            try {
                source.enrich(book)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                null
            } ?: return book
        return try {
            writeMergedMetadata(enriched, userId)
            enriched
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            book
        }
    }

    /** Only the six metadata columns move: identity, provenance and progress stay put. */
    private suspend fun writeMergedMetadata(
        book: Book,
        userId: String,
    ) {
        bookDao.updateMetadata(
            bookId = book.id,
            userId = userId,
            title = book.title,
            author = book.author,
            description = book.description,
            coverPath = book.coverPath,
            genre = book.genre,
            language = book.language,
            publisher = book.publisher,
            tags = book.tags,
            publishedDate = book.publishedDate,
            updatedAt = System.currentTimeMillis(),
        )
    }

    /**
     * Lazy cover backfill (T7). Covers resolve at import time, so a book
     * imported before the extractor learned desktop's steps 3–4 keeps an empty
     * `cover_path` forever. When the library is actually read, any EPUB book
     * whose cover is missing is healed once, in the background: the byte is
     * re-extracted, cached to disk, and the row's `cover_path` is updated.
     *
     * Deliberately NOT a bulk migration — that would open every EPUB in
     * `oebus` on upgrade, be slow and irreversible, and repair books the reader
     * never opens. This heals only what the library surfaces, is idempotent
     * (a book with a valid cover is skipped), and remembers attempts in memory
     * so a cover-less book is not re-opened on every emission.
     */
    private fun scheduleCoverBackfill(
        books: List<Book>,
        userId: String,
    ) {
        val candidates =
            books.filter { book ->
                BookFormat.fromId(book.format) == BookFormat.EPUB &&
                    book.coverPath.isNullOrBlank() &&
                    coverBackfillAttempted.add(book.id)
            }
        if (candidates.isEmpty()) return

        for (book in candidates) {
            backfillScope.launch {
                runCatching { backfillCover(book, userId) }
            }
        }
    }

    private suspend fun backfillCover(
        book: Book,
        userId: String,
    ) {
        val opfMeta = extractOpfMetadata(book.filePath)
        val isGenerated = opfMeta?.isGeneratedCover == true
        val bytes =
            if (isGenerated) {
                opfMeta?.coverImageBytes ?: extractReadiumCover(book.filePath)
            } else {
                extractReadiumCover(book.filePath) ?: opfMeta?.coverImageBytes
            } ?: return
        val coverPath =
            if (isGenerated) {
                persistGeneratedCoverNonBlocking(book.id, bytes)
            } else {
                persistCoverNonBlocking(book.id, bytes)
            } ?: return
        bookDao.updateCoverPath(bookId = book.id, userId = userId, coverPath = coverPath)
    }

    /**
     * Re-runs the EPUB OPF cover chain ([ZipEpubParserService] — steps 1–4,
     * mirroring desktop) against a stored EPUB file, returning the parsed
     * metadata (cover bytes + whether the cover was auto-generated).
     */
    private suspend fun extractOpfMetadata(filePath: String): EpubMetadata? =
        runCatching {
            val file = File(filePath)
            if (!file.exists()) return@runCatching null
            file.inputStream().use { stream ->
                epubParserService.extractMetadata(stream).getOrNull()
            }
        }.getOrNull()

    /**
     * Attempts to extract cover image bytes using Readium's [Publication.cover]
     * extension (from [CoverService]).  Falls back to returning null, letting
     * the caller use the OPF-based [EpubMetadata.coverImageBytes].
     *
     * Opens the EPUB via [PublicationOpener] (same pattern as
     * [com.nexo.presentation.viewmodel.ReaderViewModel.loadEpubBook]),
     * calls [publication.cover] which returns a [Bitmap?], then compresses
     * it to JPEG bytes.
     */
    private suspend fun extractReadiumCover(filePath: String): ByteArray? =
        runCatching {
            val file = File(filePath)
            if (!file.exists()) return@runCatching null

            val fileUri = Uri.fromFile(file).toString()
            val url = AbsoluteUrl(fileUri) ?: return@runCatching null
            val httpClient = DefaultHttpClient()
            val assetRetriever = AssetRetriever(appContext.contentResolver, httpClient)

            val asset =
                withContext(Dispatchers.IO) {
                    assetRetriever.retrieve(url)
                }.getOrNull() ?: return@runCatching null

            val parser =
                DefaultPublicationParser(
                    context = appContext,
                    httpClient = httpClient,
                    assetRetriever = assetRetriever,
                    pdfFactory = null,
                )
            val opener = PublicationOpener(parser)

            val publication =
                withContext(Dispatchers.IO) {
                    opener.open(asset, allowUserInteraction = false)
                }.getOrNull() ?: return@runCatching null

            // publication.cover() returns a Bitmap? via CoverService
            publication
                .cover()
                ?.let { bitmap ->
                    withContext(Dispatchers.IO) {
                        ByteArrayOutputStream().use { stream ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, stream)
                            stream.toByteArray()
                        }
                    }
                }
        }.getOrNull()

    /**
     * Persist a cover without ever blocking book import. A cover save
     * failure is mapped to the stable COVER_FAILED error code (REQ-07)
     * and yields a null cover path so the import proceeds with a fallback.
     */
    private suspend fun persistCoverNonBlocking(
        bookId: String,
        coverBytes: ByteArray,
    ): String? =
        coverStorage.saveCover(bookId = bookId, coverBytes = coverBytes).getOrElse {
            coverFailureError(correlationId = bookId, bookId = bookId)
            null
        }

    private suspend fun persistGeneratedCoverNonBlocking(
        bookId: String,
        coverBytes: ByteArray,
    ): String? =
        coverStorage.saveGeneratedCover(bookId = bookId, coverBytes = coverBytes).getOrElse {
            coverFailureError(correlationId = bookId, bookId = bookId)
            null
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
            status = legacyStatus(),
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

    private fun BookEntity.toDomainWithCanonical(canonical: ReadingProgressEntity): Book =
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
            status = legacyStatus(),
            manualStatus = ReadingStatus.fromWire(readingStatus),
            isFavorite = isFavorite,
            readingState = readingState,
            startedAtEpochMillis = startedAtEpochMillis,
            completedAtEpochMillis = completedAtEpochMillis,
            progressPercentage = canonical.percentage,
            progressUpdatedAtEpochMillis = canonical.updatedAtEpochMillis,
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

    private fun AudiobookTrackEntity.toDomain(): AudiobookTrack =
        AudiobookTrack(
            id = id,
            bookId = bookId,
            trackIndex = trackIndex,
            title = title,
            localPath = localPath,
            remoteUrl = remoteUrl,
            durationMs = durationMs,
            byteSize = byteSize,
        )

    override suspend fun importLocalAudiobook(
        userId: String,
        files: List<File>,
        fallbackTitle: String?,
    ): Result<Book> =
        localAudiobookImporter?.importAudiobook(userId, files, fallbackTitle)
            ?: Result.failure(UnsupportedOperationException("Local audiobook import unavailable"))

    private fun ReadingProgressEntity.toDomain(): ReadingProgress =
        ReadingProgress(
            id = id,
            bookId = bookId,
            cfiLocation = cfiLocation,
            percentage = percentage,
            currentPage = currentPage,
            updatedAtEpochMillis = updatedAtEpochMillis,
        )

    private fun Book.toEntity(userId: String): BookEntity =
        BookEntity(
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
            readingStatus = manualStatus?.wire,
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
            userId = userId,
            sourceAddonId = sourceAddonId,
            sourceItemId = sourceItemId,
            isbn13 = isbn13,
        )

    /**
     * Queue a BOOK outbox entry so the catalog sync processor
     * can push its metadata to Supabase.
     *
     * Non-blocking on failure — the reconciliation pass in
     * [SupabaseBookCatalogSync.reconcileLocalBooks] covers gaps.
     */
    private suspend fun queueBookOutboxEntry(
        bookId: String,
        userId: String,
        operation: SyncOperation = SyncOperation.CREATE,
    ) {
        val enqueued =
            try {
                outboxDao.insert(
                    SyncOutboxEntity(
                        id = UUID.randomUUID().toString(),
                        entityType = SyncEntityType.BOOK.name,
                        entityId = bookId,
                        operation = operation.name,
                        payloadJson = """{}""",
                        createdAtEpochMillis = System.currentTimeMillis(),
                        userId = userId,
                    ),
                )
                true
            } catch (_: Exception) {
                // Non-blocking — reconciliation in SupabaseBookCatalogSync covers gaps
                false
            }
        // S6: request a drain after a successful enqueue (a failed insert is
        // covered by the catalog reconciliation pass).
        if (enqueued) drainScheduler?.scheduleDrain()
    }
}
