package com.nexo.presentation.tour

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import com.nexo.R
import com.nexo.data.repository.TourRepository
import com.nexo.debug.SentryMetrics
import com.nexo.ui.tour.TourBubbleContent
import com.nexo.ui.tour.TourOverlay
import com.nexo.ui.tour.TourTargetIds
import com.nexo.ui.tour.TourTargets
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

val ReaderTour =
    TourDefinition(
        id = "reader_v1",
        steps =
            listOf(
                TourStep(TourTargetIds.READER_PAGE_CENTER, R.string.tour_reader_v1_1_title, R.string.tour_reader_v1_1_body),
                TourStep(TourTargetIds.READER_APPEARANCE, R.string.tour_reader_v1_2_title, R.string.tour_reader_v1_2_body),
                TourStep(TourTargetIds.READER_PAGE_TEXT, R.string.tour_reader_v1_3_title, R.string.tour_reader_v1_3_body),
                TourStep(TourTargetIds.READER_BOOKMARK, R.string.tour_reader_v1_4_title, R.string.tour_reader_v1_4_body),
            ),
    )

val FirstHighlightTip =
    TourDefinition(
        id = "tip_first_highlight_v1",
        steps =
            listOf(
                TourStep(
                    TourTargetIds.READER_HIGHLIGHTS,
                    R.string.tour_tip_first_highlight_v1_1_title,
                    R.string.tour_tip_first_highlight_v1_1_body,
                ),
            ),
    )

class ReaderTourEnvironment(
    val repository: TourRepository,
    val userId: String?,
    val enabled: Boolean,
)

/** Null where no tour host is installed (previews, tests). */
val LocalReaderTourEnvironment = staticCompositionLocalOf<ReaderTourEnvironment?> { null }

/**
 * The tour due in the reader now: `reader_v1` first, and the first-highlight tip only once
 * `reader_v1` is done and a highlight has been saved. Nothing before the content has rendered.
 */
internal fun pendingReaderTour(
    contentReady: Boolean,
    highlightSaved: Boolean,
    isCompleted: (String) -> Boolean,
): TourDefinition? =
    when {
        !contentReady -> null
        !isCompleted(ReaderTour.id) -> ReaderTour
        highlightSaved && !isCompleted(FirstHighlightTip.id) -> FirstHighlightTip
        else -> null
    }

/**
 * Runs `reader_v1` once per account the first time a book has rendered, then the
 * first-highlight tip. [enabled] must already exclude dialogs, sheets, panels and selections
 * of the reader; [onActiveChange] lets the reader keep its toolbar on screen while a step
 * points at it.
 */
@Composable
fun ReaderTourHost(
    enabled: Boolean,
    contentReady: Boolean,
    highlightSaved: Boolean,
    environment: ReaderTourEnvironment,
    targets: TourTargets,
    onActiveChange: (Boolean) -> Unit,
) {
    val repository = environment.repository
    val userId = environment.userId
    val scope = rememberCoroutineScope()
    var synced by remember(userId) { mutableStateOf(false) }
    var state by remember(userId) { mutableStateOf<TourState?>(null) }

    LaunchedEffect(userId) {
        withTimeoutOrNull(SYNC_TIMEOUT_MS) { repository.sync(userId) }
        synced = true
    }
    LaunchedEffect(enabled, synced, userId, contentReady, highlightSaved, state?.finished) {
        if (!enabled || !synced || state?.finished == false) return@LaunchedEffect
        val tour = pendingReaderTour(contentReady, highlightSaved) { repository.isCompleted(userId, it) } ?: return@LaunchedEffect
        var started = false
        try {
            onActiveChange(true)
            delay(START_DELAY_MS)
            val firstTarget = tour.steps.first().targetId
            withTimeoutOrNull(TARGET_WAIT_MS) { snapshotFlow { targets.boundsOf(firstTarget) }.first { it != null } }
            state = TourState(tour)
            started = true
        } finally {
            if (!started) onActiveChange(false)
        }
    }

    val current = state?.takeUnless { it.finished }
    val visible = current != null && enabled && LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(current != null) { onActiveChange(current != null) }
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
                ),
            target = targets.boundsOf(shown.step.targetId),
            onNext = { dispatch(TourEvent.NEXT) },
            onSkip = { dispatch(TourEvent.SKIP) },
        )
    }
}

private const val SYNC_TIMEOUT_MS = 4_000L
private const val START_DELAY_MS = 600L
private const val TARGET_WAIT_MS = 2_000L
