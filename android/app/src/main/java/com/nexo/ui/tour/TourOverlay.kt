package com.nexo.ui.tour

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors

/** Window-space bounds of the views a tour can point at, keyed by [TourTargetIds]. */
@Stable
class TourTargets {
    private val bounds = mutableStateMapOf<String, Rect>()

    fun boundsOf(id: String): Rect? = bounds[id]

    internal fun put(
        id: String,
        rect: Rect,
    ) {
        bounds[id] = rect
    }

    internal fun remove(id: String) {
        bounds.remove(id)
    }

    private val revealers = mutableMapOf<String, suspend () -> Unit>()

    /** Scrolls anchor [id] into view through the container that registered it with [TourRevealer]. */
    suspend fun reveal(id: String) {
        revealers[id]?.invoke()
    }

    internal fun putRevealer(
        id: String,
        reveal: suspend () -> Unit,
    ) {
        revealers[id] = reveal
    }

    internal fun removeRevealer(
        id: String,
        reveal: suspend () -> Unit,
    ) {
        if (revealers[id] === reveal) revealers.remove(id)
    }
}

/**
 * Lets a lazy container bring anchor [id] on screen before a tour points at it: an item
 * scrolled out of a lazy list is not composed, so it has no bounds to highlight.
 */
@Composable
fun TourRevealer(
    id: String,
    reveal: suspend () -> Unit,
) {
    val targets = LocalTourTargets.current ?: return
    val latest by rememberUpdatedState(reveal)
    DisposableEffect(targets, id) {
        val revealer: suspend () -> Unit = { latest() }
        targets.putRevealer(id, revealer)
        onDispose { targets.removeRevealer(id, revealer) }
    }
}

object TourTargetIds {
    const val IMPORT_BOOK = "import_book"
    const val DISCOVER_TAB = "discover_tab"
    const val READER_PAGE_CENTER = "reader_page_center"
    const val READER_APPEARANCE = "reader_appearance"
    const val READER_PAGE_TEXT = "reader_page_text"
    const val READER_BOOKMARK = "reader_bookmark"
    const val READER_HIGHLIGHTS = "reader_highlights"
}

val LocalTourTargets = staticCompositionLocalOf<TourTargets?> { null }

/** Settings ▸ "Show tours again"; null where no tour host is installed (previews, tests). */
val LocalShowToursAgain = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Registers this element's bounds as tour anchor [id]; a no-op without a [LocalTourTargets]. */
fun Modifier.tourTarget(id: String): Modifier =
    composed {
        val targets = LocalTourTargets.current
        if (targets == null) {
            Modifier
        } else {
            DisposableEffect(targets, id) { onDispose { targets.remove(id) } }
            Modifier.onGloballyPositioned { targets.put(id, it.boundsInWindow()) }
        }
    }

data class TourBubbleAction(
    val label: String,
    val onClick: () -> Unit,
)

data class TourBubbleContent(
    val title: String,
    val body: String,
    val stepNumber: Int,
    val stepCount: Int,
    val isLastStep: Boolean,
    val extraAction: TourBubbleAction? = null,
)

/**
 * Dims the screen, cuts a hole around [target] (window coordinates; null = no anchor,
 * bubble centred) and shows the step bubble. Blocks touches underneath; Back = [onSkip].
 */
@Composable
fun TourOverlay(
    content: TourBubbleContent,
    target: Rect?,
    onNext: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onSkip)
    var origin by remember { mutableStateOf(Offset.Zero) }
    val scrim = MaterialTheme.colorScheme.scrim.copy(alpha = SCRIM_ALPHA)
    val ring = MaterialTheme.colorScheme.primary
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .onGloballyPositioned { origin = it.positionInWindow() }
                .semantics { paneTitle = content.title }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
    ) {
        val padPx = with(LocalDensity.current) { CUTOUT_PADDING.toPx() }
        val hole = target?.translate(-origin)?.inflate(padPx)
        Box(modifier = Modifier.fillMaxSize().drawCutout(hole = hole, scrim = scrim, ring = ring))
        BubbleLayout(hole = hole) {
            TourBubble(content = content, onNext = onNext, onSkip = onSkip)
        }
    }
}

private fun Modifier.drawCutout(
    hole: Rect?,
    scrim: Color,
    ring: Color,
): Modifier =
    drawBehind {
        drawRect(scrim)
        if (hole != null) {
            val radius = CornerRadius(CUTOUT_RADIUS.toPx())
            drawRoundRect(Color.Transparent, hole.topLeft, hole.size, radius, blendMode = BlendMode.Clear)
            drawRoundRect(ring, hole.topLeft, hole.size, radius, style = Stroke(RING_WIDTH.toPx()))
        }
    }

@Composable
private fun BubbleLayout(
    hole: Rect?,
    bubble: @Composable () -> Unit,
) {
    Layout(content = bubble, modifier = Modifier.fillMaxSize()) { measurables, constraints ->
        val margin = NexoDimens.spacingMd.roundToPx()
        val maxWidth = minOf(constraints.maxWidth - 2 * margin, MAX_BUBBLE_WIDTH.roundToPx())
        val placeable = measurables.first().measure(Constraints(maxWidth = maxWidth))
        val position =
            bubblePosition(
                hole = hole,
                bubbleWidth = placeable.width,
                bubbleHeight = placeable.height,
                screenWidth = constraints.maxWidth,
                screenHeight = constraints.maxHeight,
                margin = margin,
                gap = NexoDimens.spacingSm.roundToPx(),
            )
        layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(position.x, position.y) }
    }
}

data class BubblePosition(
    val x: Int,
    val y: Int,
)

/** Below the hole when it fits, else above it; centred on the hole horizontally, clamped to the screen. */
internal fun bubblePosition(
    hole: Rect?,
    bubbleWidth: Int,
    bubbleHeight: Int,
    screenWidth: Int,
    screenHeight: Int,
    margin: Int,
    gap: Int,
): BubblePosition {
    if (hole == null) return BubblePosition((screenWidth - bubbleWidth) / 2, (screenHeight - bubbleHeight) / 2)
    val maxX = (screenWidth - margin - bubbleWidth).coerceAtLeast(margin)
    val x = (hole.center.x.toInt() - bubbleWidth / 2).coerceIn(margin, maxX)
    val below = hole.bottom.toInt() + gap
    val y =
        if (below + bubbleHeight <= screenHeight - margin) {
            below
        } else {
            (hole.top.toInt() - gap - bubbleHeight).coerceAtLeast(margin)
        }
    return BubblePosition(x, y)
}

@Composable
private fun TourBubble(
    content: TourBubbleContent,
    onNext: () -> Unit,
    onSkip: () -> Unit,
) {
    val colors = nexoColors
    Surface(
        shape = MaterialTheme.shapes.large,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.borderSubtle),
        shadowElevation = BUBBLE_ELEVATION,
    ) {
        Column(modifier = Modifier.padding(NexoDimens.spacingMd).semantics { liveRegion = LiveRegionMode.Polite }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StepDots(current = content.stepNumber, count = content.stepCount)
                Spacer(Modifier.width(NexoDimens.spacingSm))
                Text(
                    text = stringResource(R.string.tour_step_of, content.stepNumber, content.stepCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary,
                )
            }
            Spacer(Modifier.height(NexoDimens.spacingSm))
            Text(
                text = content.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(NexoDimens.spacingXs))
            Text(text = content.body, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
            content.extraAction?.let { action ->
                Spacer(Modifier.height(NexoDimens.spacingMd))
                NexoButton(onClick = action.onClick, variant = NexoButtonVariant.TONAL, modifier = Modifier.fillMaxWidth()) {
                    Text(text = action.label)
                }
            }
            Spacer(Modifier.height(NexoDimens.spacingSm))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onSkip) { Text(text = stringResource(R.string.tour_skip)) }
                NexoButton(onClick = onNext) {
                    Text(text = stringResource(if (content.isLastStep) R.string.tour_done else R.string.tour_next))
                }
            }
        }
    }
}

@Composable
private fun StepDots(
    current: Int,
    count: Int,
) {
    val colors = nexoColors
    Row(
        horizontalArrangement = Arrangement.spacedBy(NexoDimens.spacingXs),
        modifier = Modifier.clearAndSetSemantics {},
    ) {
        repeat(count) { index ->
            val active = index + 1 == current
            Box(
                modifier =
                    Modifier
                        .size(if (active) DOT_ACTIVE else DOT)
                        .background(if (active) MaterialTheme.colorScheme.primary else colors.borderSubtle, CircleShape),
            )
        }
    }
}

private const val SCRIM_ALPHA = 0.6f
private val CUTOUT_PADDING = 6.dp
private val CUTOUT_RADIUS = 12.dp
private val RING_WIDTH = 2.dp
private val MAX_BUBBLE_WIDTH = 360.dp
private val BUBBLE_ELEVATION = 6.dp
private val DOT = 6.dp
private val DOT_ACTIVE = 8.dp
