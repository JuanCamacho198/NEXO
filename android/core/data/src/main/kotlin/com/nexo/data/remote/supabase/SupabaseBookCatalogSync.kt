package com.nexo.data.remote.supabase

import android.util.Log
import com.nexo.data.local.dao.BookDao
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.BookEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.remote.drive.coverFailureError
import com.nexo.data.remote.drive.redactLogLine
import com.nexo.data.remote.sync.ApplyOutcome
import com.nexo.data.remote.sync.CatalogSyncStatus
import com.nexo.data.remote.sync.CommitOutcome
import com.nexo.data.remote.sync.OutboxCommit
import com.nexo.data.remote.sync.StorageSyncRemoteDataSource
import com.nexo.data.remote.sync.classifyImportFailure
import com.nexo.data.session.SessionManager
import com.nexo.debug.DebugLog
import com.nexo.domain.error.AppError
import com.nexo.domain.error.ErrorCategory
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.UserBookRow
import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.decodeRecord
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Processes the local outbox for BOOK entries and upserts them
 * to Supabase via [SupabaseBookCatalogDataSource].
 *
 * Also manages Realtime subscription so incoming remote catalog changes
 * (books imported from other devices) are detected.
 *
 * Includes a reconciliation pass that pushes local books missing from
 * the remote catalog — this covers books imported before the feature existed.
 *
 * Only acts when a valid Supabase session is active.
 *
 * PR 4: Added [downloadRemoteBook] for cross-device download from Drive.
 * Pass [remoteDataSource] and [localBooksDir] to enable Drive downloads.
 */
class SupabaseBookCatalogSync(
    private val outboxDao: SyncOutboxDao,
    private val bookDao: BookDao,
    private val sessionManager: SessionManager,
    private val dataSource: SupabaseBookCatalogDataSource = SupabaseBookCatalogDataSource(),
    private val remoteDataSource: StorageSyncRemoteDataSource? = null,
    private val localBooksDir: File? = null,
    private val driveTokenRefresher: suspend () -> Result<String> = { Result.failure(AppError(ErrorCategory.CONFIG_ERROR, "SYNC_NO_REFRESHER", "Drive token refresher not configured.", "SupabaseBookCatalogSync")) },
    /**
     * Optional progress source used to seed a freshly-downloaded book's reading
     * state from the cloud. When a book downloaded from another device already
     * has reading progress (>0%), we mark it as "reading" with that percentage so
     * it appears under "Continue reading" immediately (instead of only after the
     * user opens it). Nullable to keep existing callers/DI wiring unchanged.
     */
    private val progressDataSource: SupabaseProgressDataSource? = null,
    /**
     * OutboxCommit helper (sync-layer-split PR-3). [processBookItem] delegates
     * ack/retry/poison persistence to it. When null, one is built over
     * [outboxDao] so every caller gets the same policy.
     */
    outboxCommit: OutboxCommit? = null,
) {
    private val outboxCommit: OutboxCommit = outboxCommit ?: OutboxCommit(outboxDao)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var processJob: Job? = null
    private var reconciliationJob: Job? = null
    private var realtimeJob: Job? = null

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _remoteCatalogChanges =
        MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Fires on every `user_books` realtime insert/update, including rows not on this device. */
    val remoteCatalogChanges: SharedFlow<Unit> = _remoteCatalogChanges.asSharedFlow()

    sealed class State {
        data object Idle : State()

        data object Running : State()

        data class Error(
            val message: String,
        ) : State()
    }

    private val dateFormat: SimpleDateFormat =
        SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            Locale.US,
        ).apply { timeZone = TimeZone.getTimeZone("UTC") }

    /**
     * Start periodic outbox processing. Processes all pending BOOK
     * outbox entries and upserts them to Supabase.
     */
    fun startProcessing() {
        if (processJob?.isActive == true) return
        _state.value = State.Idle

        processJob =
            scope.launch {
                processOutbox()
            }
    }

    private suspend fun processOutbox() {
        val session =
            sessionManager.ensureFreshSession().getOrNull() ?: run {
                DebugLog.warn(TAG, "processOutbox: no fresh session — skipping book outbox processing")
                return
            }

        _state.value = State.Running
        // Drain only this session's queue. An unscoped drain would pick up
        // another account's parked operations and push them under this user.
        val pendingItems = outboxCommit.selectPushable(outboxDao.getPendingItems(session.userId))
        DebugLog.info(TAG, "processOutbox: ${pendingItems.size} pending items for user ${session.userId}")

        for (item in pendingItems) {
            if (item.entityType == SyncEntityType.BOOK.name) {
                processBookItem(item, session.userId)
            }
        }

        _state.value = State.Idle
    }

    private suspend fun processBookItem(
        item: com.nexo.data.local.entity.SyncOutboxEntity,
        userId: String,
    ) {
        val bookId = item.entityId ?: return
        val operation =
            try {
                SyncOperation.valueOf(item.operation)
            } catch (_: IllegalArgumentException) {
                SyncOperation.UPDATE
            }

        // UPDATE short-circuit: when the local book is missing OR has no remote
        // file yet, ack-via-OutboxCommit (Ok outcome) and return. Both paths
        // were originally `outboxDao.deleteById(item.id); return` / plain
        // `return` — wrapping in Ok normalises persistence.
        if (operation != SyncOperation.DELETE) {
            val localBook = bookDao.getBookById(bookId, userId)
            if (localBook == null) {
                DebugLog.warn(TAG, "processBookItem: local book $bookId not found — deleting outbox entry")
                commitOutbox(item) { ApplyOutcome.Ok }
                return
            }
            // A locally imported book is only cloud-visible once its file
            // actually exists in Drive (remotePath is set by the Drive sync
            // push). Registering it without a remote file creates a "ghost"
            // catalog row: it appears in "Available from other devices" but
            // download fails with REMOTE_NOT_FOUND. Leave the outbox entry
            // so the Drive push (which sets remotePath) can complete first;
            // reconciliation covers stragglers. (No DAO call here — preserves
            // the pre-PR-3 "defer until Drive push" semantic.)
            if (localBook.remotePath.isNullOrBlank()) {
                DebugLog.info(TAG, "processBookItem: book $bookId has no remote file yet — deferring catalog upsert until Drive push completes")
                return
            }
            // Content-hash dedup: skip upsert if the same SHA-256 hash
            // already exists in the catalog for this user. An UPDATE of
            // the book's OWN row must proceed even when the hash is
            // unchanged (metadata edits); the cross-device CREATE dedup
            // stays intact.
            val row = localBook.toUserBookRow(userId)
            val contentHash = row.contentHash
            if (contentHash != null) {
                val existing = dataSource.getUserBookByHash(userId, contentHash)
                if (existing != null && existing.id != bookId) {
                    DebugLog.info(TAG, "processBookItem: duplicate hash ${contentHash.take(16)}… already in catalog — skipping")
                    commitOutbox(item) { ApplyOutcome.Ok }
                    return
                }
            }
            DebugLog.info(TAG, "processBookItem: pushing book '${row.title}' ($bookId) to Supabase — catalogVersion=${row.catalogVersion}, hash=${row.contentHash?.take(16)}…")

            commitOutbox(item) {
                try {
                    dataSource.upsertBook(row)
                    CatalogSyncStatus.recordSuccess(bookId)
                    DebugLog.success(TAG, "processBookItem: book '${row.title}' upserted to Supabase OK")
                    ApplyOutcome.Ok
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CatalogSyncStatus.recordFailure(bookId, classifyImportFailure(e, bookId).code)
                    DebugLog.error(TAG, "processBookItem: FAILED for book $bookId (${item.operation}) — ${e.javaClass.simpleName}: ${e.message}")
                    runCatching { Log.w(TAG, "processBookItem: failed for book $bookId", e) }
                    ApplyOutcome.Retryable(e)
                }
            }
            return
        }

        // DELETE: tombstones the remote row and acks via OutboxCommit.
        commitOutbox(item) {
            try {
                val localBook = bookDao.getBookById(bookId, userId)
                val remoteBook = dataSource.getUserBook(userId, bookId)
                val tombstone =
                    (
                        localBook?.toUserBookRow(userId) ?: remoteBook
                            ?: UserBookRow(
                                id = bookId,
                                userId = userId,
                                title = "",
                                format = "unknown",
                                importedAt = dateFormat.format(Date()),
                                updatedAt = dateFormat.format(Date()),
                            )
                    ).copy(
                        lifecycle = "deleted",
                        filePath = null,
                        catalogVersion =
                            maxOf(
                                localBook?.remoteCatalogVersion ?: 0L,
                                remoteBook?.catalogVersion ?: 0L,
                            ) + 1,
                    )
                dataSource.upsertBook(tombstone)
                CatalogSyncStatus.recordSuccess(bookId)
                ApplyOutcome.Ok
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CatalogSyncStatus.recordFailure(bookId, classifyImportFailure(e, bookId).code)
                DebugLog.error(TAG, "processBookItem: FAILED for book $bookId (${item.operation}) — ${e.javaClass.simpleName}: ${e.message}")
                runCatching { Log.w(TAG, "processBookItem: failed for book $bookId", e) }
                ApplyOutcome.Retryable(e)
            }
        }
    }

    /**
     * Adapter between [processBookItem] and [OutboxCommit], which owns the
     * ack / count / poison policy (offline failures are never counted).
     */
    private suspend fun commitOutbox(
        item: com.nexo.data.local.entity.SyncOutboxEntity,
        apply: suspend () -> ApplyOutcome,
    ) {
        val outcome = outboxCommit.commit(item, apply)
        if (outcome is CommitOutcome.Poison) {
            // Genuine, bounded error: the item exhausted its retries and was
            // pruned. Per-attempt failures stay WARN telemetry (FIX 5); only
            // this terminal state is error-level.
            DebugLog.error(
                TAG,
                "sync.outboxPoisoned entityType=${item.entityType} " +
                    "entityId=${item.entityId} error=${outcome.cause.message}",
            )
        }
    }

    /**
     * Reconciliation pass: pushes local books that are missing from
     * the remote catalog. This covers books that were imported before
     * the book catalog sync feature existed.
     *
     * Designed to be called once per session during sync bootstrap.
     */
    suspend fun reconcileLocalBooks() {
        val session =
            sessionManager.ensureFreshSession().getOrNull() ?: run {
                DebugLog.warn(TAG, "reconcileLocalBooks: no fresh session — skipping reconcile")
                return
            }
        val userId = session.userId

        // Only this account's local books are reconciled. Reading the whole table
        // and re-stamping every row with [userId] would move another account's
        // library into this one.
        val localBooks = bookDao.observeAllBooks(userId).first()
        DebugLog.info(TAG, "reconcileLocalBooks: ${localBooks.size} local books, user $userId")
        val remoteBooks =
            try {
                dataSource.listUserBooks(userId)
            } catch (e: Exception) {
                DebugLog.error(TAG, "reconcileLocalBooks: failed to list remote catalog — ${e.javaClass.simpleName}: ${e.message}")
                runCatching { Log.w(TAG, "reconcileLocalBooks: failed to list remote catalog, aborting reconcile", e) }
                return
            }
        val remoteIds = remoteBooks.map { it.id }.toSet()
        DebugLog.info(TAG, "reconcileLocalBooks: ${remoteBooks.size} remote books, ${localBooks.count { it.id !in remoteIds }} to push")

        for (book in localBooks) {
            if (book.id !in remoteIds) {
                try {
                    val row = book.toUserBookRow(userId)
                    DebugLog.info(TAG, "reconcileLocalBooks: pushing '${book.title}' (id=${book.id}) catalogVersion=${row.catalogVersion}")
                    dataSource.upsertBook(row)
                    CatalogSyncStatus.recordSuccess(book.id)
                    DebugLog.success(TAG, "reconcileLocalBooks: '${book.title}' upserted OK")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CatalogSyncStatus.recordFailure(book.id, classifyImportFailure(e, book.id).code)
                    // A single book must never crash the reconcile pass; the
                    // outbox/reconcile will retry it later.
                    DebugLog.error(TAG, "reconcileLocalBooks: FAILED to push '${book.title}' (${book.id}) — ${e.javaClass.simpleName}: ${e.message}")
                    runCatching { Log.w(TAG, "reconcileLocalBooks: failed to push book ${book.id} (${book.title})", e) }
                }
            }
        }
    }

    /**
     * Subscribe to Realtime changes on the `user_books` table
     * so new books imported from other devices are detected live.
     * PR2: hot SoT channel `catalog:uid` (<2s), gated by hasLiveSession.
     */
    fun subscribeToCatalogChanges() {
        if (realtimeJob?.isActive == true) return

        realtimeJob =
            scope.launch {
                if (sessionManager.getCurrentSession().getOrNull() == null) return@launch
                val session = sessionManager.ensureFreshSession().getOrNull() ?: return@launch

                dataSource.subscribeToCatalogChanges(session.userId).collect { action ->
                    when (action) {
                        is PostgresAction.Insert,
                        is PostgresAction.Update,
                        -> {
                            val row = action.decodeRecord<UserBookRow>()
                            applyRemoteBook(row)
                            _remoteCatalogChanges.tryEmit(Unit)
                        }
                        is PostgresAction.Delete,
                        is PostgresAction.Select,
                        -> { /* no-op */ }
                    }
                }
            }
    }

    /**
     * When a remote catalog change arrives via Realtime, apply it locally using
     * monotonic version ordering (PR5 convergence):
     * - Only the owning account's local row is considered: a remote row for a
     *   different user is ignored rather than merged into a local book that
     *   belongs to someone else.
     * - Missing local state never becomes deletion: no local row means no-op.
     * - A locally tombstoned book is never resurrected.
     * - Stale events (lower version) are ignored; equal events are idempotent.
     * - A newer explicit tombstone wins and tombstones the local book (never hard-delete).
     * - Otherwise newer metadata/cover fields are merged into the local row.
     */
    internal suspend fun applyRemoteBook(row: UserBookRow) {
        if (row.userId.isBlank()) return
        val existing = bookDao.getBookById(row.id, row.userId) ?: return
        if (existing.deletedAtEpochMillis != null) return

        if (row.catalogVersion < existing.remoteCatalogVersion) return
        if (row.catalogVersion == existing.remoteCatalogVersion) return

        if (row.lifecycle == "deleted") {
            bookDao.deleteBook(row.id, row.userId, System.currentTimeMillis())
            return
        }

        val updated =
            existing.copy(
                // Preserve a working local cover; only fill from the remote URL when
                // the local one is missing (D5: never clobber a working local cover
                // with a remote URL that may be dead).
                coverPath = if (existing.coverPath.isNullOrBlank()) row.coverUrl ?: existing.coverPath else existing.coverPath,
                // Metadata merge is one-directional (remote fills only when the local
                // value is missing); a full remote→local merge is out of scope.
                genre = existing.genre ?: row.genre,
                language = existing.language ?: row.language,
                publisher = existing.publisher ?: row.publisher,
                tags = existing.tags ?: row.tags,
                publishedDate = existing.publishedDate ?: row.publishedDate,
                remoteFileId = row.remoteFileId ?: existing.remoteFileId,
                remotePath = row.remotePath ?: row.filePath ?: existing.remotePath,
                remoteLifecycle = row.lifecycle,
                remoteCatalogVersion = row.catalogVersion,
                remoteCoverRef = row.coverObjectPath ?: existing.remoteCoverRef,
            )
        if (updated != existing) {
            bookDao.upsert(updated)
        }
    }

    /**
     * Fetch the full catalog from Supabase.
     * Returns all book rows for the current user.
     */
    suspend fun fetchCatalog(): List<UserBookRow> {
        val session = sessionManager.ensureFreshSession().getOrNull() ?: return emptyList()
        return dataSource.listUserBooks(session.userId)
    }

    /**
     * Bootstrap: run reconciliation once, then start outbox processing
     * and subscribe to Realtime changes.
     */
    suspend fun bootstrap() {
        DebugLog.info(TAG, "bootstrap: starting catalog sync bootstrap")
        reconcileLocalBooks()
        startProcessing()
        subscribeToCatalogChanges()
        DebugLog.info(TAG, "bootstrap: catalog sync bootstrap complete")
    }

    /**
     * Stop periodic processing and unsubscribe from Realtime.
     */
    suspend fun stop() {
        processJob?.cancel()
        processJob = null
        reconciliationJob?.cancel()
        reconciliationJob = null
        realtimeJob?.cancel()
        realtimeJob = null
        dataSource.unsubscribe()
        _state.value = State.Idle
    }

    /**
     * Returns the id of the currently signed-in user, or null when no session is active.
     */
    suspend fun currentUserId(): String? = sessionManager.getCurrentSession().getOrNull()?.userId

    /**
     * Returns book rows in the catalog that are NOT yet downloaded locally.
     *
     * The returned list is the RAW catalog filtered to downloadable rows — it does
     * NOT call Drive to resolve file sizes. Drive enrichment happens separately via
     * [enrichFileSizes] so the first emission is never blocked by remote latency.
     *
     * @return List of [UserBookRow] from remote devices, excluding locally-owned books,
     *         or failure if no session is active.
     */
    suspend fun getDownloadableBooks(): Result<List<UserBookRow>> {
        val session =
            sessionManager.getCurrentSession().getOrNull()
                ?: return Result.failure(
                    AppError(ErrorCategory.AUTH, "NO_SESSION", "User must sign in to see downloadable books", "SupabaseBookCatalogSync"),
                )
        val userId = session.userId
        return try {
            val catalog = dataSource.listUserBooks(userId)
            val localBooks = bookDao.observeAllBooks(userId).first()
            val localBookIds = localBooks.map { it.id }.toSet()
            // A remote book is "downloadable" when it is not deleted/unavailable and
            // not already local. Desktop uploads with lifecycle "imported"; the strict
            // `available`-only filter hid those books from the cross-device section.
            val downloadable =
                catalog.filter {
                    it.lifecycle != "deleted" &&
                        it.lifecycle != "unavailable" &&
                        it.id !in localBookIds
                }
            Result.success(downloadable)
        } catch (e: Exception) {
            Result.failure(AppError(ErrorCategory.STORAGE, "CATALOG_FETCH", "Failed to fetch downloadable books: ${e.message}", "SupabaseBookCatalogSync"))
        }
    }

    /**
     * Best-effort enrichment of [rows] with remote file sizes (Drive) for the
     * given [userId]. Rows that already have a persisted [UserBookRow.fileSize]
     * are returned unchanged; unresolvable rows keep their current value.
     *
     * The path mirrors [downloadRemoteBook]'s fallback: `books/{userId}/{bookId}.{format}`
     * so Android-imported rows (`remotePath == null`) still resolve their size.
     *
     * Runs independently of [getDownloadableBooks] so callers can emit the fast
     * catalog first and fill sizes in a separate, non-blocking pass.
     *
     * @return The input [rows] with [UserBookRow.fileSize] filled in where resolvable.
     */
    suspend fun enrichFileSizes(
        rows: List<UserBookRow>,
        userId: String,
    ): List<UserBookRow> {
        val remote = remoteDataSource ?: return rows
        return rows.map { row ->
            if (row.fileSize != null) {
                row
            } else {
                val format = row.format.ifBlank { BookFormat.EPUB.id }
                val path = row.remotePath ?: "books/$userId/${row.id}.$format"
                val size = runCatching { remote.getFileSize(path) }.getOrNull()
                if (size != null) row.copy(fileSize = size) else row
            }
        }
    }

    private fun hasPlausibleSignature(
        bytes: ByteArray,
        format: String,
    ): Boolean {
        val signature = if (format.equals(BookFormat.PDF.id, ignoreCase = true)) PDF_SIGNATURE else ZIP_SIGNATURE
        return bytes.size >= signature.size && signature.indices.all { bytes[it] == signature[it] }
    }

    /**
     * Downloads a remote book from Drive storage, saves it locally,
     * and creates a [BookEntity] so it appears in the user's library.
     *
     * Requires [remoteDataSource] and [localBooksDir] to be non-null.
     *
     * @param bookId The catalog book ID to download.
     */
    suspend fun downloadRemoteBook(bookId: String): Result<Unit> {
        val session =
            sessionManager.getCurrentSession().getOrNull()
                ?: run {
                    DebugLog.warn(TAG, "downloadRemoteBook: rejected $bookId — no session")
                    return Result.failure(
                        AppError(ErrorCategory.AUTH, "NO_SESSION", "User must sign in to download books", "SupabaseBookCatalogSync"),
                    )
                }
        val userId = session.userId

        if (remoteDataSource == null || localBooksDir == null) {
            DebugLog.warn(TAG, "downloadRemoteBook: rejected $bookId — Drive download not configured")
            return Result.failure(
                AppError(ErrorCategory.CONFIG_ERROR, "DRIVE_NOT_CONFIGURED", "Drive download not configured", "SupabaseBookCatalogSync"),
            )
        }

        // D6: never resurrect a locally DELETE-marked book.
        if (bookDao.getBookById(bookId, userId)?.deletedAtEpochMillis != null) {
            DebugLog.warn(TAG, "downloadRemoteBook: rejected $bookId — locally tombstoned")
            return Result.failure(
                AppError(ErrorCategory.NOT_FOUND, "BOOK_TOMBSTONED", "Book $bookId was deleted and cannot be downloaded again without re-importing", "SupabaseBookCatalogSync"),
            )
        }

        val catalog =
            try {
                dataSource.listUserBooks(userId)
            } catch (e: Exception) {
                return Result.failure(
                    AppError(ErrorCategory.STORAGE, "CATALOG_FETCH", "Failed to fetch catalog: ${e.message}", "SupabaseBookCatalogSync"),
                )
            }
        val row =
            catalog.firstOrNull { it.id == bookId }
                ?: run {
                    DebugLog.warn(TAG, "downloadRemoteBook: rejected $bookId — not in catalog")
                    return Result.failure(
                        AppError(ErrorCategory.NOT_FOUND, "BOOK_NOT_IN_CATALOG", "Book $bookId not found in catalog", "SupabaseBookCatalogSync"),
                    )
                }

        // Accept "imported"/"available" rows even when filePath is null (Desktop
        // Drive-hosted rows legitimately carry file_path = null); reject only
        // "deleted"/"unavailable" rows — matches the getDownloadableBooks filter.
        if (row.lifecycle == "deleted" || row.lifecycle == "unavailable") {
            DebugLog.warn(TAG, "downloadRemoteBook: rejected $bookId lifecycle=${row.lifecycle} remotePath=${row.remotePath}")
            return Result.failure(
                AppError(ErrorCategory.NOT_FOUND, if (row.lifecycle == "unavailable") "UNAVAILABLE" else "BOOK_NOT_IN_CATALOG", "Book $bookId is not available for import", "SupabaseBookCatalogSync"),
            )
        }

        val bookFormat = row.format.ifBlank { BookFormat.EPUB.id }
        val drivePath = row.remotePath ?: "books/$userId/$bookId.$bookFormat"
        // T8: the active account's own subtree, so two accounts never resolve
        // the same backing file.
        val ownerBooksDir = File(localBooksDir, userId)

        return try {
            // D4: 401/403 -> refresh token -> retry once. Refresh failure surfaces
            // an authorization-needed result instead of failing silently.
            val bytes =
                if (bookId.isNotBlank()) {
                    downloadWithRetry(drivePath)
                } else {
                    return Result.failure(
                        AppError(ErrorCategory.VALIDATION, "INVALID_BOOK_ID", "Invalid book id", "SupabaseBookCatalogSync"),
                    )
                }
            val targetFile = File(ownerBooksDir, "$bookId.$bookFormat")
            val tempFile = File(ownerBooksDir, ".${targetFile.name}.part")
            val backupFile = File(ownerBooksDir, ".${targetFile.name}.backup")

            if (!ownerBooksDir.exists()) ownerBooksDir.mkdirs()
            recoverInterruptedImport(targetFile, tempFile, backupFile)
            tempFile.writeBytes(bytes)
            val actualHash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val expectedHash =
                row.contentHash
                    ?.removePrefix("sha256:")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            if (expectedHash == null) {
                if (!hasPlausibleSignature(bytes, bookFormat)) {
                    throw AppError(ErrorCategory.VALIDATION, "CONTENT_INVALID", "Downloaded file is empty or not a valid $bookFormat", "SupabaseBookCatalogSync")
                }
            } else if (!expectedHash.matches(Regex("[0-9a-fA-F]{64}")) || actualHash != expectedHash.lowercase()) {
                throw AppError(ErrorCategory.VALIDATION, "HASH_MISMATCH", "Downloaded content does not match catalog", "SupabaseBookCatalogSync")
            }
            val storedHash = if (expectedHash == null) actualHash else row.contentHash
            val previousBook = bookDao.getBookById(bookId, userId)
            if (targetFile.exists() && !targetFile.renameTo(backupFile)) throw IOException("Import backup failed")
            try {
                bookDao.upsert(
                    BookEntity(
                        id = bookId,
                        title = row.title,
                        author = row.author,
                        format = bookFormat,
                        filePath = targetFile.absolutePath,
                        description = row.description,
                        totalPages = row.totalPages ?: 0,
                        coverPath = row.coverUrl, // D5: cover from public URL when present
                        genre = row.genre,
                        language = row.language,
                        publisher = row.publisher,
                        tags = row.tags,
                        publishedDate = row.publishedDate,
                        updatedAtEpochMillis = System.currentTimeMillis(),
                        contentHash = storedHash,
                        remoteFileId = row.remoteFileId,
                        remotePath = row.remotePath ?: row.filePath,
                        remoteLifecycle = row.lifecycle,
                        remoteCatalogVersion = row.catalogVersion,
                        remoteCoverRef = row.coverObjectPath,
                        remoteProvider = row.remoteProvider,
                        remoteProtocolVersion = row.protocolVersion?.toIntOrNull(),
                        userId = userId,
                    ),
                )
                if (!tempFile.renameTo(targetFile)) throw IOException("Atomic import rename failed")
                backupFile.delete()
            } catch (failure: Exception) {
                tempFile.delete()
                targetFile.delete()
                if (backupFile.exists()) backupFile.renameTo(targetFile)
                if (previousBook != null) bookDao.upsert(previousBook) else bookDao.deleteById(bookId, userId)
                throw failure
            }
            // Seed the "Continue reading" state from the cloud: if this book
            // already has reading progress (>0%) on another device, mark it as
            // "reading" with that percentage right away so it appears under
            // "Continue reading" instead of only after the user opens it. A
            // progress row at >=100% is handled by updateReadingProgress as
            // "completed". Best-effort — never fails the download.
            runCatching {
                val sessionId = sessionManager.getCurrentSession().getOrNull()?.userId
                if (progressDataSource != null && sessionId != null) {
                    progressDataSource.getProgress(sessionId, bookId)?.let { remote ->
                        val pct = remote.percentage
                        if (pct > 0f && pct < 100f) {
                            val updatedAt =
                                try {
                                    dateFormat.parse(remote.updatedAt)?.time ?: System.currentTimeMillis()
                                } catch (_: Exception) {
                                    System.currentTimeMillis()
                                }
                            bookDao.updateReadingProgress(bookId, sessionId, pct.toFloat(), updatedAt)
                        }
                    }
                }
            }
            DebugLog.success(TAG, "downloadRemoteBook: '$bookId' downloaded and saved OK")
            Result.success(Unit)
        } catch (e: AppError) {
            DebugLog.warn(TAG, "downloadRemoteBook: FAILED for $bookId (${e.code}) — ${e.message}")
            File(ownerBooksDir, ".$bookId.$bookFormat.part").delete()
            File(ownerBooksDir, ".$bookId.$bookFormat.backup").delete()
            if (e.category == ErrorCategory.AUTH) {
                Result.failure(
                    AppError(ErrorCategory.AUTH, "DOWNLOAD_ERROR", e.message, "SupabaseBookCatalogSync"),
                )
            } else {
                Result.failure(e)
            }
        } catch (e: IOException) {
            DebugLog.warn(TAG, "downloadRemoteBook: FAILED for $bookId (IOException) — ${e.message}")
            File(ownerBooksDir, ".$bookId.$bookFormat.part").delete()
            File(ownerBooksDir, ".$bookId.$bookFormat.backup").delete()
            Result.failure(
                AppError(ErrorCategory.STORAGE, "DOWNLOAD_FAILED", "Failed to download/save book $bookId: ${e.message}", "SupabaseBookCatalogSync"),
            )
        } catch (e: Exception) {
            DebugLog.warn(TAG, "downloadRemoteBook: FAILED for $bookId (${e.javaClass.simpleName}) — ${e.message}")
            Result.failure(
                AppError(ErrorCategory.UNKNOWN, "DOWNLOAD_ERROR", "Unexpected error downloading book $bookId: ${e.message}", "SupabaseBookCatalogSync"),
            )
        }
    }

    /**
     * Downloads [drivePath] from Drive, refreshing the access token once on
     * 401/403 and retrying (D4). Throws on final failure.
     */
    private suspend fun downloadWithRetry(drivePath: String): ByteArray {
        val firstAttempt =
            try {
                remoteDataSource?.download(drivePath)
            } catch (unauthorized: AppError) {
                if (unauthorized.category == ErrorCategory.AUTH || unauthorized.code == "GOOGLE_DRIVE_UNAUTHORIZED") {
                    val refreshed = runCatching { driveTokenRefresher() }.getOrNull()
                    if (refreshed?.isSuccess == true) {
                        remoteDataSource?.download(drivePath)
                    } else {
                        throw unauthorized
                    }
                } else {
                    throw unauthorized
                }
            } ?: throw IOException("Drive download not configured")
        return firstAttempt
    }

    private fun recoverInterruptedImport(
        target: File,
        temp: File,
        backup: File,
    ) {
        temp.delete()
        if (!target.exists() && backup.exists()) backup.renameTo(target) else backup.delete()
    }

    /**
     * Upload a cover image to Supabase Storage and return the public URL.
     * Path: covers/{userId}/{bookId}.jpg
     * Non-blocking: failure is mapped to the stable COVER_FAILED code
     * (spec REQ-07) and returns null so book import never blocks.
     */
    private suspend fun uploadCover(
        userId: String,
        bookId: String,
        coverPath: String?,
    ): String? {
        if (coverPath == null) return null
        val coverFile = File(coverPath)
        if (!coverFile.exists()) return null
        return try {
            val bytes = coverFile.readBytes()
            val path = "covers/$userId/$bookId.jpg"
            SupabaseClientProvider.client.storage.from("book-covers").upload(
                path = path,
                data = bytes,
                options = { upsert = true },
            )
            SupabaseClientProvider.client.storage
                .from("book-covers")
                .publicUrl(path)
        } catch (e: Exception) {
            // Non-blocking, but never silent: report through the ERROR surface
            // (in-memory error ring + Sentry) with the stable COVER_FAILED code.
            val failed = coverFailureError(correlationId = bookId, bookId = bookId)
            DebugLog.error(
                TAG,
                "${failed.code}: Cover upload failed for book $bookId — ${redactLogLine(e.message ?: e.javaClass.simpleName)}",
            )
            null
        }
    }

    private suspend fun BookEntity.toUserBookRow(userId: String): UserBookRow {
        val coverUrl = uploadCover(userId, id, coverPath)
        return UserBookRow(
            id = id,
            userId = userId,
            title = title,
            author = author,
            format = format,
            contentHash = contentHash,
            filePath = filePath,
            coverUrl = coverUrl,
            description = description,
            genre = genre,
            language = language,
            publisher = publisher,
            tags = tags,
            publishedDate = publishedDate,
            totalPages = totalPages,
            sourceDevice = "android",
            importedAt = dateFormat.format(Date(updatedAtEpochMillis)),
            updatedAt = dateFormat.format(Date(updatedAtEpochMillis)),
            lifecycle = remoteLifecycle,
            // The DB enforces CHECK (catalog_version > 0); a locally imported book
            // has remoteCatalogVersion = 0 until the first remote write, so clamp
            // to a valid minimum instead of violating the constraint.
            catalogVersion = remoteCatalogVersion.coerceAtLeast(1L),
            remoteProvider = "google_drive",
            remoteFileId = remoteFileId,
            remotePath = remotePath,
            coverObjectPath = remoteCoverRef,
            protocolVersion = (remoteProtocolVersion ?: 1).toString(),
            sourceAddonId = sourceAddonId,
            sourceItemId = sourceItemId,
            isbn13 = isbn13,
        )
    }

    private companion object {
        private const val TAG = "SupabaseBookCatalogSync"
        private val ZIP_SIGNATURE = "PK".toByteArray(Charsets.US_ASCII)
        private val PDF_SIGNATURE = "%PDF-".toByteArray(Charsets.US_ASCII)
    }
}
