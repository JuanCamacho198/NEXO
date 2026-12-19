package com.nexo.presentation.tour

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import com.nexo.R
import com.nexo.data.repository.TourRepository
import com.nexo.debug.SentryMetrics
import com.nexo.domain.model.Book
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.usecase.DownloadAndImportBookUseCase
import com.nexo.domain.usecase.DownloadImportState
import com.nexo.ui.components.atoms.NexoDownloadOverlay
import com.nexo.ui.tour.TourBubbleAction
import com.nexo.ui.tour.TourBubbleContent
import com.nexo.ui.tour.TourOverlay
import com.nexo.ui.tour.TourTargetIds
import com.nexo.ui.tour.TourTargets
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

val LibraryTour =
    TourDefinition(
        id = "library_v1",
        steps =
            listOf(
                TourStep(TourTargetIds.IMPORT_BOOK, R.string.tour_library_v1_1_title, R.string.tour_library_v1_1_body),
                TourStep(TourTargetIds.DISCOVER_TAB, R.string.tour_library_v1_2_title, R.string.tour_library_v1_2_body),
            ),
    )

/** docs/guided-tours.md ▸ Libro de muestra: Alice for English, Bécquer for any other language. */
internal fun sampleBookFor(language: String): CatalogBook =
    if (language == "en") {
        sampleBook(id = 11, title = "Alice's Adventures in Wonderland", author = "Lewis Carroll", language = "en")
    } else {
        sampleBook(id = 53552, title = "Obras escogidas", author = "Gustavo Adolfo Bécquer", language = "es")
    }

private fun sampleBook(
    id: Int,
    title: String,
    author: String,
    language: String,
) = CatalogBook(
    id = "gutendex:$id",
    provider = "gutendex",
    title = title,
    authors = listOf(author),
    coverUrl = null,
    languages = listOf(language),
    subjects = emptyList(),
    downloadUrl = "https://www.gutenberg.org/ebooks/$id.epub3.images",
    isPublicDomain = true,
)

sealed interface SampleBookOutcome {
    data class Opened(
        val book: Book,
    ) : SampleBookOutcome

    /** The download could not reach the network. */
    data object Offline : SampleBookOutcome

    /** Anything else: an upstream error, an unreadable EPUB, an unresolved duplicate. */
    data object Failed : SampleBookOutcome
}

internal fun sampleBookOutcome(state: DownloadImportState): SampleBookOutcome =
    when (state) {
        is DownloadImportState.Success -> SampleBookOutcome.Opened(state.book)
        is DownloadImportState.Duplicate -> state.existing?.let(SampleBookOutcome::Opened) ?: SampleBookOutcome.Failed
        is DownloadImportState.Failure ->
            if (state.error == CatalogErrorCode.NETWORK_ERROR) SampleBookOutcome.Offline else SampleBookOutcome.Failed
        else -> SampleBookOutcome.Failed
    }

/** Reuses the catalog download path. */
class SampleBookLauncher(
    private val download: DownloadAndImportBookUseCase,
) {
    suspend fun import(
        userId: String,
        book: CatalogBook,
    ): SampleBookOutcome = sampleBookOutcome(download(userId, book).last())
}

/**
 * Runs `library_v1` once per account, the first time the shelf is visible. [enabled] must
 * already exclude the launch splash, onboarding and non-Library routes; dialogs, sheets and
 * menus are caught here through window focus (they take it from the activity window), which
 * pauses the tour on its current step until they close.
 */
@Composable
fun LibraryTourHost(
    enabled: Boolean,
    userId: String?,
    repository: TourRepository,
    targets: TourTargets,
    sampleBooks: SampleBookLauncher,
    onOpenBook: (Book) -> Unit,
    onActiveChange: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var synced by remember(userId) { mutableStateOf(false) }
    var state by remember(userId) { mutableStateOf<TourState?>(null) }

    LaunchedEffect(userId) {
        withTimeoutOrNull(SYNC_TIMEOUT_MS) { repository.sync(userId) }
        synced = true
    }
    LaunchedEffect(enabled, synced, userId) {
        if (!enabled || !synced || state?.finished == false || repository.isCompleted(userId, LibraryTour.id)) return@LaunchedEffect
        delay(START_DELAY_MS)
        val firstTarget = LibraryTour.steps.first().targetId
        withTimeoutOrNull(TARGET_WAIT_MS) {
            targets.reveal(firstTarget)
            snapshotFlow { targets.boundsOf(firstTarget) }.first { it != null }
        }
        state = TourState(LibraryTour)
    }

    val current = state?.takeUnless { it.finished }
    val activeChange by rememberUpdatedState(onActiveChange)
    val tourActive = current != null && enabled
    DisposableEffect(tourActive) {
        activeChange(tourActive)
        onDispose { activeChange(false) }
    }
    val visible = current != null && enabled && LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(visible, current?.stepIndex) {
        if (visible && current != null) current.viewedMetric().let { SentryMetrics.count(it.name, it.tags) }
    }

    fun dispatch(event: TourEvent) {
        val (next, metric) = state?.reduce(event) ?: return
        state = next
        metric?.let { SentryMetrics.count(it.name, it.tags) }
        if (next.finished) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) { repository.markCompleted(userId, next.tour.id) }
        }
    }

    val sampleBook = rememberSampleBookOpener(sampleBooks, userId, onOpenBook)
    val sampleAction =
        sampleBook.takeIf { userId != null }?.let { opener ->
            TourBubbleAction(stringResource(R.string.tour_sample_book_cta)) {
                dispatch(TourEvent.SAMPLE_BOOK)
                opener.open()
            }
        }

    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
        val shown = current ?: return@AnimatedVisibility
        TourOverlay(
            content =
                TourBubbleContent(
                    title = stringResource(shown.step.titleRes),
                    body = stringResource(shown.step.bodyRes),
                    stepNumber = shown.stepNumber,
                    stepCount = shown.tour.steps.size,
                    isLastStep = shown.isLastStep,
                    extraAction = sampleAction.takeIf { shown.stepIndex == 0 },
                ),
            target = targets.boundsOf(shown.step.targetId),
            onNext = { dispatch(TourEvent.NEXT) },
            onSkip = { dispatch(TourEvent.SKIP) },
        )
    }
    SampleBookDownloadOverlay(sampleBook)
}

class SampleBookOpener(
    val downloadingTitle: String?,
    val open: () -> Unit,
)

/** Downloads the language-matched sample book and opens it, toasting offline and failure. */
@Composable
fun rememberSampleBookOpener(
    sampleBooks: SampleBookLauncher,
    userId: String?,
    onOpenBook: (Book) -> Unit,
): SampleBookOpener {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloadingTitle by remember { mutableStateOf<String?>(null) }
    val offlineText = stringResource(R.string.tour_sample_book_offline)
    val failedText = stringResource(R.string.tour_sample_book_failed)
    val language = LocalConfiguration.current.locales[0].language
    val currentOnOpenBook by rememberUpdatedState(onOpenBook)
    return SampleBookOpener(downloadingTitle) {
        val owner = userId ?: return@SampleBookOpener
        if (downloadingTitle != null) return@SampleBookOpener
        val book = sampleBookFor(language)
        downloadingTitle = book.title
        scope.launch {
            val outcome = sampleBooks.import(owner, book)
            downloadingTitle = null
            when (outcome) {
                is SampleBookOutcome.Opened -> currentOnOpenBook(outcome.book)
                SampleBookOutcome.Offline -> Toast.makeText(context, offlineText, Toast.LENGTH_LONG).show()
                SampleBookOutcome.Failed -> Toast.makeText(context, failedText, Toast.LENGTH_LONG).show()
            }
        }
    }
}

@Composable
fun SampleBookDownloadOverlay(opener: SampleBookOpener) {
    opener.downloadingTitle?.let { NexoDownloadOverlay(bookTitle = it, coverUrl = null, isCompleted = false, visible = true) }
}

private const val SYNC_TIMEOUT_MS = 4_000L
private const val START_DELAY_MS = 600L
private const val TARGET_WAIT_MS = 2_000L
