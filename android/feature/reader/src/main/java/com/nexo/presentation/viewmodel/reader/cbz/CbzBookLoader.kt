package com.nexo.presentation.viewmodel.reader.cbz

import android.graphics.BitmapFactory
import android.util.Log
import com.nexo.data.cbz.CbzArchivePool
import com.nexo.data.cbz.UnsupportedRarArchiveException
import com.nexo.domain.event.NoticeTone
import com.nexo.domain.event.UiEvent
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.ReadingPosition
import com.nexo.presentation.viewmodel.reader.BookChapter
import com.nexo.presentation.viewmodel.reader.ReaderLifecycleState
import com.nexo.presentation.viewmodel.reader.lifecycle.Clearable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Loads a local `.cbz` archive on demand (without extracting to disk), restores the saved
 * page and per-comic preferences (with `ComicInfo.xml` `Manga="Yes"` auto-RTL fallback),
 * and probes page aspect ratios lazily in the background for double-page spread planning.
 */
internal class CbzBookLoader(
    private val state: MutableStateFlow<ReaderLifecycleState>,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher,
    private val prefsStore: CbzPrefsStore,
    private val onErrorEvent: (UiEvent) -> Unit,
    private val onBookLoaded: (String) -> Unit,
    private val onProgressDisplay: () -> Unit,
    private val savedCbzPage: suspend (String) -> Int = { 0 },
    private val unsupportedRarMessage: String = DEFAULT_UNSUPPORTED_RAR_MESSAGE,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Clearable {
    private var loadJob: Job? = null
    private var dimensionProbeJob: Job? = null
    private var loadedFilePath: String? = null

    fun loadCbzBook(
        bookId: String,
        filePath: String,
        startTime: Long,
    ) {
        loadJob?.cancel()
        dimensionProbeJob?.cancel()
        loadedFilePath?.takeIf { it != filePath }?.let { CbzArchivePool.evict(it) }

        loadJob =
            scope.launch(mainDispatcher) {
                try {
                    val file = File(filePath)
                    if (!file.exists()) {
                        val message = "File not found. Try importing the comic again."
                        state.update { it.copy(isLoading = false, error = message) }
                        onErrorEvent(UiEvent.ShowSnackbar(message, NoticeTone.ERROR))
                        return@launch
                    }

                    val opened =
                        withContext(ioDispatcher) {
                            val archive = CbzArchivePool.getOrOpen(filePath)
                            Triple(archive.pageCount, archive.comicInfo, file.lastModified())
                        }
                    val (pageCount, comicInfo, modifiedMs) = opened
                    if (pageCount <= 0) {
                        val message = "This CBZ file does not contain any readable images."
                        state.update { it.copy(isLoading = false, error = message) }
                        onErrorEvent(UiEvent.ShowSnackbar(message, NoticeTone.ERROR))
                        return@launch
                    }

                    loadedFilePath = filePath
                    val startPage = savedCbzPage(bookId).coerceIn(0, pageCount - 1)
                    val savedPrefs = prefsStore.load(bookId)
                    val effectivePrefs =
                        savedPrefs
                            ?: CbzBookPrefs(
                                mode = CbzReadingMode.SINGLE_PAGE,
                                direction =
                                    if (comicInfo?.isManga == true) {
                                        CbzReadingDirection.RTL
                                    } else {
                                        CbzReadingDirection.LTR
                                    },
                                separateCover = true,
                            )

                    val loadTime = System.currentTimeMillis() - startTime
                    com.nexo.debug.SentryMetrics.distribution(
                        "reader_open",
                        com.nexo.debug.SentryMetrics
                            .bucketDurationMs(loadTime),
                        mapOf(
                            "source" to "reader",
                            "engine" to "cbz",
                            "format" to BookFormat.CBZ.id,
                            "platform" to "android",
                        ),
                    )
                    Log.d(TAG, "CBZ loaded $pageCount pages in ${loadTime}ms (rtl=${effectivePrefs.isRtl})")

                    val chapters = buildCbzPageChapters(pageCount)
                    state.update {
                        it.copy(
                            bookFormat = BookFormat.CBZ,
                            chapters = chapters,
                            currentChapterIndex = startPage,
                            currentCbzPage = startPage,
                            totalCbzPages = pageCount,
                            cbzFileModifiedMs = modifiedMs,
                            cbzPrefs = effectivePrefs,
                            cbzPageDimensions = emptyMap(),
                            showCbzSettingsSheet = false,
                            isLoading = false,
                            loadTimeMs = loadTime,
                            progressPersistenceArmed = true,
                        )
                    }
                    onProgressDisplay()
                    onBookLoaded(bookId)
                    probeDimensionsInBackground(bookId, filePath, pageCount)
                } catch (e: UnsupportedRarArchiveException) {
                    Log.w(TAG, "Unsupported proprietary RAR comic archive: ${e.fileName}")
                    state.update { it.copy(isLoading = false, error = unsupportedRarMessage) }
                    onErrorEvent(UiEvent.ShowSnackbar(unsupportedRarMessage, NoticeTone.ERROR))
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to open CBZ", e)
                    val userMessage = e.message ?: "Failed to open CBZ archive"
                    state.update { it.copy(isLoading = false, error = userMessage) }
                    onErrorEvent(UiEvent.ShowSnackbar(userMessage, NoticeTone.ERROR))
                }
            }
    }

    /**
     * Reads image headers (`inJustDecodeBounds = true`, zero pixel allocation) in small batches
     * so [CbzSpreadPlanner] can detect wide splash pages (`width > height * 1.15`).
     */
    private fun probeDimensionsInBackground(
        bookId: String,
        filePath: String,
        pageCount: Int,
    ) {
        dimensionProbeJob?.cancel()
        dimensionProbeJob =
            scope.launch(ioDispatcher) {
                val archive = runCatching { CbzArchivePool.getOrOpen(filePath) }.getOrNull() ?: return@launch
                val batch = mutableMapOf<Int, CbzPageDimensions>()
                for (index in 0 until pageCount) {
                    if (!isActive) return@launch
                    val dims =
                        runCatching {
                            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            archive.openPageStream(index).use { stream ->
                                BitmapFactory.decodeStream(stream, null, opts)
                            }
                            if (opts.outWidth > 0 && opts.outHeight > 0) {
                                CbzPageDimensions(opts.outWidth, opts.outHeight)
                            } else {
                                null
                            }
                        }.getOrNull()
                    if (dims != null) {
                        batch[index] = dims
                    }
                    if (batch.size >= DIMENSION_BATCH_SIZE || index == pageCount - 1) {
                        if (batch.isNotEmpty()) {
                            val snapshot = batch.toMap()
                            batch.clear()
                            withContext(mainDispatcher) {
                                if (state.value.selectedBookId == bookId) {
                                    state.update { current ->
                                        current.copy(cbzPageDimensions = current.cbzPageDimensions + snapshot)
                                    }
                                }
                            }
                        }
                    }
                }
            }
    }

    override fun onCleared() {
        loadJob?.cancel()
        dimensionProbeJob?.cancel()
        CbzArchivePool.evict(loadedFilePath)
        loadedFilePath = null
    }

    companion object {
        private const val TAG = "CbzBookLoader"
        private const val DIMENSION_BATCH_SIZE = 16
        private const val DEFAULT_UNSUPPORTED_RAR_MESSAGE =
            "This .cbr file uses the proprietary RAR format. Convert it to .cbz or .cb7 to read it in NEXO."

        /** One TOC row per comic page, using `cbzpage:<0-based>` as its href. */
        fun buildCbzPageChapters(totalPages: Int): List<BookChapter> =
            (0 until totalPages.coerceAtLeast(0)).map { pageIndex ->
                val href = ReadingPosition.CbzPage(pageIndex).encode()
                BookChapter(
                    index = pageIndex,
                    id = href,
                    title = "Page ${pageIndex + 1}",
                    href = href,
                    depth = 0,
                )
            }
    }
}
