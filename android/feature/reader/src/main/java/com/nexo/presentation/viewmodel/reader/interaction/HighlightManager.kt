package com.nexo.presentation.viewmodel.reader.interaction

import android.util.Log
import com.nexo.debug.DebugLog
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.Highlight
import com.nexo.domain.model.HighlightColor
import com.nexo.domain.model.HighlightRect
import com.nexo.domain.model.ReadingPosition
import com.nexo.domain.repository.ReaderRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.presentation.viewmodel.CfiMigrator
import com.nexo.presentation.viewmodel.reader.PdfSelectionAnchor
import com.nexo.presentation.viewmodel.reader.ReaderEngine
import com.nexo.presentation.viewmodel.reader.ReaderSelectionState
import com.nexo.presentation.viewmodel.reader.lifecycle.Clearable
import com.nexo.presentation.viewmodel.reader.readerEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.readium.r2.shared.publication.Locator
import java.util.UUID

/**
 * Highlights CRUD and observation. Owns cancellable observeHighlights Job.
 * Locator fallback: (_state.selectionState as? New)?.locator ?: param preserved verbatim.
 */
internal class HighlightManager(
    private val store: InteractionStateStore,
    private val selectionManager: SelectionManager,
    private val readerRepository: ReaderRepository,
    private val activeUser: ActiveUserProvider,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : Clearable {
    companion object {
        private const val TAG = "HighlightManager"
    }

    private var observeHighlightsJob: Job? = null
    private var observeBookmarksJobRef: Job? = null // not used here; bookmarks in BookmarkManager

    fun observeBook(bookId: String) {
        DebugLog.info(TAG, "observeBook called for bookId=$bookId")
        observeHighlightsJob?.cancel()
        observeHighlightsJob =
            scope.launch(mainDispatcher) {
                DebugLog.info(TAG, "observeHighlights collect started for bookId=$bookId")
                readerRepository.observeHighlights(bookId, activeUser.requireUserId()).collect { highlights ->
                    DebugLog.info(TAG, "observeHighlights emitted ${highlights.size} highlights")
                    store.update { it.copy(highlights = highlights) }
                }
            }
    }

    fun testStopObserving() {
        observeHighlightsJob?.cancel()
    }

    fun createHighlight(
        bookId: String,
        cfiRange: String,
        textContent: String,
        note: String? = null,
        color: String = HighlightColor.YELLOW.hex,
        locatorJson: String? = null,
        page: Int? = null,
        rects: List<HighlightRect>? = null,
    ) {
        scope.launch(mainDispatcher) {
            val highlight =
                Highlight(
                    id = UUID.randomUUID().toString(),
                    bookId = bookId,
                    cfiRange = cfiRange,
                    textContent = textContent,
                    note = note,
                    color = color,
                    updatedAtEpochMillis = readerRepository.stampNowMillis(),
                    deletedAtEpochMillis = null,
                    locatorJson = locatorJson,
                    page = page,
                    rects = rects,
                )
            readerRepository.upsertHighlight(highlight, activeUser.requireUserId())
            Log.d(TAG, "Highlight created: ${highlight.id}")
        }
    }

    fun onReadiumHighlightColorSelected(
        color: String,
        selectedBookId: String?,
        readiumSelectionLocator: Locator?,
        selectedText: String?,
        bookFormat: BookFormat?,
        currentPdfPage: Int,
        currentChapterIndex: Int,
    ) {
        // Recolouring a tapped highlight needs neither a book id nor a locator:
        // checking those first made it return early, because a tapped highlight
        // has no selection locator and nothing ever writes the session one.
        val activeId = selectionManager.activeHighlightId()
        DebugLog.info(TAG, "Color selected: $color for id=${activeId ?: "<new>"}")
        if (activeId != null) {
            onReadiumUpdateHighlightColor(activeId, color)
            selectionManager.dismissMenuAndClearSelection()
            return
        }
        val bookId = selectedBookId ?: return
        val newSelection = store.value.selectionState as? ReaderSelectionState.New
        val pdfAnchor = newSelection?.pdfAnchor
        if (pdfAnchor != null) {
            // A PDF selection carries no locator, so every fallback below would drop it.
            createPdfHighlight(
                bookId = bookId,
                anchor = pdfAnchor,
                text = selectedText ?: store.value.selectedText ?: return,
                color = color,
            )
            DebugLog.info(TAG, "Color selected: $color for PDF page ${pdfAnchor.pageNumber}, menu closed")
            selectionManager.dismissMenuAndClearSelection()
            return
        }
        val locator =
            newSelection?.locator
                ?: readiumSelectionLocator
                ?: return
        val text = selectedText ?: store.value.selectedText ?: return
        val locatorJson = CfiMigrator.locatorToJson(locator)
        createHighlight(
            bookId = bookId,
            cfiRange = ReadingPosition.ReadiumHref(locator.href.toString()).encode(),
            textContent = text,
            color = color,
            locatorJson = locatorJson,
        )
        DebugLog.info(TAG, "Color selected: $color, menu closed")
        selectionManager.dismissMenuAndClearSelection()
    }

    /** Persists a highlight for a PDF selection; the assembly lives in [pdfHighlight]. */
    private fun createPdfHighlight(
        bookId: String,
        anchor: PdfSelectionAnchor,
        text: String,
        color: String,
    ) {
        val highlight = pdfHighlight(bookId = bookId, anchor = anchor, text = text, color = color, updatedAtEpochMillis = readerRepository.stampNowMillis())
        scope.launch(mainDispatcher) { readerRepository.upsertHighlight(highlight, activeUser.requireUserId()) }
        Log.d(TAG, "Highlight created: ${highlight.id}")
    }

    fun onReadiumDeleteHighlight(highlightId: String) {
        val existing = store.value.highlights.find { it.id == highlightId } ?: return
        val stamp = readerRepository.stampNowMillis()
        val updated = existing.copy(deletedAtEpochMillis = stamp, updatedAtEpochMillis = stamp)
        scope.launch(mainDispatcher) { readerRepository.upsertHighlight(updated, activeUser.requireUserId()) }
        selectionManager.dismissMenuAndClearSelection()
    }

    fun onReadiumUpdateHighlightColor(
        highlightId: String,
        color: String,
    ) {
        val existing = store.value.highlights.find { it.id == highlightId } ?: return
        val updated = existing.copy(color = color, updatedAtEpochMillis = readerRepository.stampNowMillis())
        scope.launch(mainDispatcher) { readerRepository.upsertHighlight(updated, activeUser.requireUserId()) }
    }

    fun onSelectHighlightColor(
        color: String,
        selectedBookId: String?,
        readiumSelectionLocator: Locator?,
        selectedText: String?,
        bookFormat: BookFormat?,
        currentPdfPage: Int,
        currentChapterIndex: Int,
    ) {
        val activeId = selectionManager.activeHighlightId()
        if (activeId != null) {
            onReadiumUpdateHighlightColor(activeId, color)
        } else {
            val bookId = selectedBookId ?: return
            val text = selectedText ?: return
            val cfiRange =
                when (bookFormat?.readerEngine) {
                    ReaderEngine.PDF_JS -> ReadingPosition.PdfPage(currentPdfPage)
                    ReaderEngine.CBZ -> ReadingPosition.CbzPage(currentPdfPage)
                    ReaderEngine.READIUM, null -> ReadingPosition.EpubCfi.ofChapter(currentChapterIndex)
                }.encode()
            createHighlight(bookId = bookId, cfiRange = cfiRange, textContent = text, color = color)
        }
        selectionManager.dismissMenuAndClearSelection()
    }

    override fun onCleared() {
        observeHighlightsJob?.cancel()
    }
}
