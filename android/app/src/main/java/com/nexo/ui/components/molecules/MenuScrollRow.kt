package com.nexo.ui.components.molecules

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Test tag on the scrolling action region — used by the instrumented layout assertions. */
internal const val MENU_ACTIONS_TAG = "menu_actions"

/** Test tag on the menu pill itself, so the instrumented tests measure the MENU and not its host. */
internal const val MENU_PILL_TAG = "menu_pill"

/**
 * Horizontal pill row that scrolls its [actions] when they exceed the
 * available width, with an edge fade and subtle chevron affordance on each side
 * that still has content beyond it.
 *
 * Shared by [TextSelectionMenu], [FloatingContextMenu], and
 * [AudiobookSelectionMenu] so all menus get the same overflow treatment without
 * merging their action sets.
 *
 * The fade is drawn on the outer [Box] (outside `horizontalScroll`) so it stays
 * pinned to the visible viewport edges instead of scrolling off-screen with the
 * content. Each edge fade and chevron is liveness-gated on `scrollState`, so a
 * menu that fits shows neither.
 *
 * The [leading] slot stays OUTSIDE the scroll region: the palette trigger and
 * its divider are not a long list, and keeping them pinned means "appearance"
 * never scrolls out of reach while the user hunts for an action.
 *
 * @param leading Non-scrolling content pinned before the scroll region.
 * @param actions Scrolling action content.
 * @param modifier Modifier applied to the outer `Row`.
 */
@Composable
internal fun MenuScrollRow(
    leading: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    val showStartFade by remember { derivedStateOf { scrollState.value > 0 } }
    val showEndFade by remember { derivedStateOf { scrollState.value < scrollState.maxValue } }
    // Solid at the menu's own surface, transparent toward the content, so the
    // fade blends into the pill instead of drawing a band across it.
    val surfaceColor = SelectionMenuColors.Surface
    val chevronTint = SelectionMenuColors.Content.copy(alpha = CHEVRON_ALPHA)

    Row(
        modifier = modifier.testTag(MENU_PILL_TAG),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        leading()

        Box(
            modifier =
                Modifier
                    .weight(1f, fill = false)
                    .drawWithContent {
                        drawContent()
                        val fadeWidth = FADE_WIDTH.toPx()
                        if (showStartFade) {
                            drawRect(
                                brush = Brush.horizontalGradient(colors = listOf(surfaceColor, Color.Transparent)),
                                topLeft = Offset.Zero,
                                size = Size(fadeWidth, size.height),
                            )
                        }
                        if (showEndFade) {
                            drawRect(
                                brush = Brush.horizontalGradient(colors = listOf(Color.Transparent, surfaceColor)),
                                topLeft = Offset(size.width - fadeWidth, 0f),
                                size = Size(fadeWidth, size.height),
                            )
                        }
                    },
        ) {
            Row(
                modifier =
                    Modifier
                        .horizontalScroll(scrollState)
                        .testTag(MENU_ACTIONS_TAG),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start,
            ) {
                actions()
            }

            OverflowChevron(
                visible = showStartFade,
                icon = Icons.Rounded.ChevronLeft,
                tint = chevronTint,
                iconAlignment = Alignment.CenterStart,
                onClick = { scope.launch { scrollState.animateScrollBy(-SCROLL_STEP_PX) } },
                modifier = Modifier.align(Alignment.CenterStart),
            )

            OverflowChevron(
                visible = showEndFade,
                icon = Icons.Rounded.ChevronRight,
                tint = chevronTint,
                iconAlignment = Alignment.CenterEnd,
                onClick = { scope.launch { scrollState.animateScrollBy(SCROLL_STEP_PX) } },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

@Composable
private fun OverflowChevron(
    visible: Boolean,
    icon: ImageVector,
    tint: Color,
    iconAlignment: Alignment,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        Box(
            modifier =
                Modifier
                    .width(FADE_WIDTH)
                    .fillMaxHeight()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClick,
                    ),
            contentAlignment = iconAlignment,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(CHEVRON_SIZE),
            )
        }
    }
}

/** Width of each edge fade and chevron hit zone. */
private val FADE_WIDTH = 24.dp
private val CHEVRON_SIZE = 14.dp
private const val CHEVRON_ALPHA = 0.72f
private const val SCROLL_STEP_PX = 120f
