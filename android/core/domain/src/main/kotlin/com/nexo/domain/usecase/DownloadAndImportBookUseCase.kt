package com.nexo.domain.usecase

import com.nexo.domain.model.Book
import com.nexo.domain.model.BookImportRequest
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.CatalogFileSource
import com.nexo.domain.model.DriveFilename
import com.nexo.domain.model.DuplicateBookException
import com.nexo.domain.repository.LibraryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Observable lifecycle of a catalog "download → import" run.
 *
 * [Duplicate] is deliberately NOT part of [Failure]: "already in your library"
 * is a successful, idempotent outcome the UI renders as a neutral message.
 */
sealed interface DownloadImportState {
    data object Idle : DownloadImportState

    data class Downloading(
        val bytesSoFar: Long,
        val totalBytes: Long?,
    ) : DownloadImportState

    data object Importing : DownloadImportState

    data class Success(
        val book: Book,
    ) : DownloadImportState

    /** The book already exists in the library; [existing] is that book when it could be resolved. */
    data class Duplicate(
        val message: String,
        val existing: Book? = null,
    ) : DownloadImportState

    /** [error] is the downloader's typed code, or `null` for import failures. */
    data class Failure(
        val error: CatalogErrorCode?,
    ) : DownloadImportState
}

/**
 * Downloads a catalog EPUB into internal storage, atomically renames it into
 * place and imports it into the library, exposing progress as a cold [Flow].
 *
 * Invariants:
 * - The deterministic `<sanitized-id>.part` download file is always deleted,
 *   on every exit path (success, failure, cancellation).
 * - The renamed `<sanitized-id>.epub` file is kept only when the import
 *   committed (the library references it); otherwise it is removed so a failed
 *   run never leaves an orphan.
 * - [CancellationException] is never mapped to [DownloadImportState.Failure].
 * - A duplicate detected up-front (metadata lookup) skips the network entirely;
 *   a duplicate detected at import time is still surfaced as
 *   [DownloadImportState.Duplicate], never as a failure.
 */
class DownloadAndImportBookUseCase(
    private val downloader: CatalogFileSource,
    private val importEpubBookUseCase: ImportEpubBookUseCase,
    private val libraryRepository: LibraryRepository,
    private val tempDir: File,
    private val booksDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend operator fun invoke(
        userId: String,
        book: CatalogBook,
    ): Flow<DownloadImportState> =
        channelFlow {
            send(DownloadImportState.Idle)

            if (userId.isBlank()) {
                send(DownloadImportState.Failure(CatalogErrorCode.UNAVAILABLE_DOWNLOAD))
                return@channelFlow
            }

            val url = book.downloadUrl
            if (url.isNullOrBlank()) {
                send(DownloadImportState.Failure(CatalogErrorCode.UNAVAILABLE_DOWNLOAD))
                return@channelFlow
            }

            // Ownership pre-check: the frozen protocol id proves ownership even
            // when the addon rewrote the title or author metadata.
            val owned =
                withContext(ioDispatcher) {
                    libraryRepository.findOwned(book.id)
                }
            if (owned != null) {
                send(DownloadImportState.Duplicate(DUPLICATE_MESSAGE))
                return@channelFlow
            }

            // Cheap pre-check: never touch the network for a book already owned.
            val existing =
                withContext(ioDispatcher) {
                    libraryRepository.findBookByTitleAndAuthor(book.title, book.authors.firstOrNull(), userId)
                }
            if (existing != null) {
                send(DownloadImportState.Duplicate(DUPLICATE_MESSAGE, existing))
                return@channelFlow
            }

            tempDir.mkdirs()
            // T8: the account's own subtree, so two accounts downloading a book
            // with the same id never resolve the same file.
            val ownerBooksDir = File(booksDir, userId)
            ownerBooksDir.mkdirs()
            val key = DriveFilename.canonicalStem(book.id)
            val partFile = File(tempDir, "$key.part")
            val stagedFile = File(tempDir, "$key.epub")
            val finalFile = File(ownerBooksDir, "$key.epub")
            var committed = false

            try {
                // Deterministic name: a leftover partial from a previous attempt is
                // overwritten, never appended to.
                partFile.delete()
                send(DownloadImportState.Downloading(0L, null))
                downloader.download(url, partFile) { bytesSoFar, totalBytes ->
                    trySend(DownloadImportState.Downloading(bytesSoFar, totalBytes))
                }

                // Atomic same-volume move inside the cache staging dir, then a
                // second same-volume move into the durable `filesDir/books/{userId}`
                // tree (WU6, FR-03): staging is disposable, the library file is not.
                if (stagedFile.exists()) stagedFile.delete()
                if (!partFile.renameTo(stagedFile)) {
                    throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "atomic rename failed")
                }
                if (finalFile.exists()) finalFile.delete()
                if (!stagedFile.renameTo(finalFile)) {
                    throw CatalogException(CatalogErrorCode.UPSTREAM_ERROR, "library move failed")
                }

                send(DownloadImportState.Importing)
                val result =
                    importEpubBookUseCase(
                        userId = userId,
                        request =
                            BookImportRequest(
                                sourcePath = finalFile.path,
                                fallbackTitle = book.title,
                                // Provenance: the addon id is null for first-party
                                // catalog sources, the item id is always the
                                // namespaced catalog id used by the pre-checks.
                                sourceAddonId = addonSourceIdOf(book.provider),
                                sourceItemId = book.id,
                                isbn13 = book.isbn13,
                            ),
                        inputStreamProvider = { finalFile.inputStream() },
                    )
                result.fold(
                    onSuccess = { imported ->
                        committed = true
                        send(DownloadImportState.Success(imported))
                    },
                    onFailure = { error ->
                        if (error is DuplicateBookException) {
                            val owned = error.existingBookId?.let { id -> withContext(ioDispatcher) { libraryRepository.getBookById(id, userId) } }
                            // Identical bytes at the path the owned book already points to: deleting
                            // them in `finally` would leave that book without its file.
                            if (owned?.filePath == finalFile.path) committed = true
                            send(DownloadImportState.Duplicate(DUPLICATE_MESSAGE, owned))
                        } else {
                            send(DownloadImportState.Failure(null))
                        }
                    },
                )
            } catch (err: CancellationException) {
                throw err
            } catch (err: CatalogException) {
                send(DownloadImportState.Failure(err.code))
            } catch (err: Throwable) {
                send(DownloadImportState.Failure(null))
            } finally {
                partFile.delete()
                stagedFile.delete()
                if (!committed) finalFile.delete()
            }
        }

    private companion object {
        const val DUPLICATE_MESSAGE = "Book already in the library"

        private val ADDON_ID_RE = Regex("^[0-9a-f]{16}$")

        /** Mirrors CatalogSources.addonIdOf without depending on :core:data. */
        fun addonSourceIdOf(source: String): String? =
            if (source.startsWith("addon:")) {
                source.removePrefix("addon:").takeIf { ADDON_ID_RE.matches(it) }
            } else {
                null
            }
    }
}
