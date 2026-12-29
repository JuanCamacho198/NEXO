package com.nexo.presentation.viewmodel.reader.interaction

import android.util.Log
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.Bookmark
import com.nexo.domain.model.ReadingPosition
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.presentation.viewmodel.CfiMigrator
import com.nexo.presentation.viewmodel.reader.BookChapter
import com.nexo.presentation.viewmodel.reader.ReaderEngine
import com.nexo.presentation.viewmodel.reader.lifecycle.Clearable
import com.nexo.presentation.viewmodel.reader.readerEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.readium.r2.shared.publication.Locator
import java.util.UUID

/** The synced location of the 0-based PDF [pageIndex]; never negative (contract `bookmark-location.json`). */
fun pdfBookmarkLocation(pageIndex: Int): String = "pdfpage:${pageIndex.coerceAtLeast(0)}"

/**
 * Bookmark observation and creation (format-sensitive cfi vs pdfpage:).
 */
internal class BookmarkManager(
    private val store: InteractionStateStore,
    private val readerRepository: ReaderRepository,
    private val activeUser: ActiveUserProvider,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : Clearable {
    companion object {
        private const val TAG = "BookmarkManager"
    }

    private var observeBookmarksJob: Job? = null

    fun observeBook(bookId: String) {
        observeBookmarksJob?.cancel()
        observeBookmarksJob =
            scope.launch(mainDispatcher) {
                readerRepository.observeBookmarks(bookId, activeUser.requireUserId()).collect { bookmarks ->
                    store.update { it.copy(bookmarks = bookmarks) }
                }
            }
    }

    fun testStopObserving() {
        observeBookmarksJob?.cancel()
    }

    fun createBookmark(
        bookId: String,
        cfiLocation: String,
        titleOrSnippet: String,
        locatorJson: String? = null,
    ) {
        scope.launch(mainDispatcher) {
            val bookmark =
                Bookmark(
                    id = UUID.randomUUID().toString(),
                    bookId = bookId,
                    cfiLocation = cfiLocation,
                    titleOrSnippet = titleOrSnippet,
                    locatorJson = locatorJson,
                    updatedAtEpochMillis = readerRepository.stampNowMillis(),
                    deletedAtEpochMillis = null,
                )
            readerRepository.upsertBookmark(bookmark, activeUser.requireUserId())
            Log.d(TAG, "Bookmark created: ${bookmark.id}")
        }
    }

    fun createBookmarkFromCurrentPosition(
        selectedBookId: String?,
        bookFormat: BookFormat?,
        currentPdfPage: Int,
        chapters: List<BookChapter>,
        currentChapterIndex: Int,
        readiumLocator: Locator? = null,
    ) {
        val bookId =
            selectedBookId ?: run {
                Log.w(TAG, "Bookmark skipped: no book selected (format=$bookFormat page=$currentPdfPage)")
                return
            }
        when (bookFormat?.readerEngine) {
            ReaderEngine.PDF_JS -> {
                val cfiLocation = ReadingPosition.PdfPage(currentPdfPage.coerceAtLeast(0)).encode()
                val titleOrSnippet = "Page ${currentPdfPage.coerceAtLeast(0) + 1}"
                createBookmark(bookId, cfiLocation, titleOrSnippet)
            }
            ReaderEngine.CBZ -> {
                val page = currentPdfPage.coerceAtLeast(0)
                val cfiLocation = ReadingPosition.CbzPage(page).encode()
                val titleOrSnippet = "Page ${page + 1}"
                createBookmark(bookId, cfiLocation, titleOrSnippet)
            }
            ReaderEngine.READIUM, null -> {
                val chapter =
                    chapters.getOrNull(currentChapterIndex) ?: run {
                        Log.w(TAG, "Bookmark skipped: no chapter at $currentChapterIndex (${chapters.size} chapters) for book $bookId")
                        return
                    }
                if (readiumLocator != null) {
                    val locatorJson = CfiMigrator.locatorToJson(readiumLocator)
                    val preciseCfi = ReadingPosition.ReadiumHref(readiumLocator.href.toString()).encode()
                    val titleOrSnippet = chapter.title.ifBlank { "Chapter ${currentChapterIndex + 1}" }
                    createBookmark(bookId = bookId, cfiLocation = preciseCfi, titleOrSnippet = titleOrSnippet, locatorJson = locatorJson)
                } else {
                    val cfiLocation = ReadingPosition.EpubCfi.ofChapter(currentChapterIndex).encode()
                    val titleOrSnippet = "Chapter ${currentChapterIndex + 1}: ${chapter.title}"
                    createBookmark(bookId, cfiLocation, titleOrSnippet)
                }
            }
        }
    }

    /** Soft delete, so the removal syncs like any other edit. */
    fun deleteBookmark(bookmarkId: String) {
        val existing = store.value.bookmarks.find { it.id == bookmarkId } ?: return
        val now = readerRepository.stampNowMillis()
        scope.launch(mainDispatcher) {
            readerRepository.upsertBookmark(
                existing.copy(deletedAtEpochMillis = now, updatedAtEpochMillis = now),
                activeUser.requireUserId(),
            )
        }
    }

    override fun onCleared() {
        observeBookmarksJob?.cancel()
    }
}
