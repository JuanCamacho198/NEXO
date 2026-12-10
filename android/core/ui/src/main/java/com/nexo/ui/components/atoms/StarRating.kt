package com.nexo.ui.components.atoms

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.AccentYellow
import com.nexo.ui.theme.NexoTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val MAX_STARS = 5
internal const val STAR_STAGGER_MS = 40L
private const val POP_UP_MS = 40
private const val POP_SCALE = 1.25f
private const val PRESSED_ROW_SCALE = 1.15f

/** Tapping the star that already holds the rating clears it. */
internal fun ratingAfterTap(
    current: Int?,
    tapped: Int,
): Int? = if (current == tapped) null else tapped

/** The star (1..5) under horizontal position [x] of a row [width] pixels wide. */
internal fun starAtPosition(
    x: Float,
    width: Float,
): Int = if (width <= 0f) 1 else ((x / width * MAX_STARS).toInt() + 1).coerceIn(1, MAX_STARS)

/** Value committed when the finger lifts: a plain tap toggles, a drag keeps where it ended. */
internal fun ratingOnRelease(
    current: Int?,
    dragged: Boolean,
    pressedStar: Int,
    endStar: Int,
): Int? = if (dragged) endStar else ratingAfterTap(current, pressedStar)

internal fun isStarFilled(
    shown: Int,
    starIndex: Int,
): Boolean = starIndex <= shown

internal fun starDelayMs(starIndex: Int): Long = (starIndex - 1) * STAR_STAGGER_MS

private fun slideTo(value: Float): Int = value.roundToInt().coerceIn(0, MAX_STARS)

@Composable
private fun rememberAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }
}

/**
 * Five whole-star rating. [rating] is 1..5 or null (unrated). Tapping star N sets N and
 * tapping the current value clears it; pressing and dragging scrubs the value and commits on
 * release. Exposed as a slider for accessibility; display-only when [onRatingChanged] is null.
 *
 * @param stateDescriptionFormat Spoken value, with the rating (0 when unrated) as `%1$d`.
 */
@Composable
fun StarRating(
    rating: Int?,
    onRatingChanged: ((Int?) -> Unit)? = null,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    stateDescriptionFormat: String = "%1\$d of 5 stars",
) {
    val animationsEnabled = rememberAnimationsEnabled()
    val haptics = LocalHapticFeedback.current
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val currentRating by rememberUpdatedState(rating)
    val currentOnChange by rememberUpdatedState(onRatingChanged)

    var displayCount by remember { mutableIntStateOf(rating ?: 0) }
    var dragValue by remember { mutableStateOf<Int?>(null) }
    var pressed by remember { mutableStateOf(false) }
    var sequencePending by remember { mutableStateOf(false) }
    val scales = remember { List(MAX_STARS) { Animatable(1f) } }

    LaunchedEffect(rating, animationsEnabled) {
        val target = rating ?: 0
        if (!animationsEnabled || !sequencePending || target == 0) {
            sequencePending = false
            displayCount = target
        } else {
            sequencePending = false
            displayCount = 0
            for (star in 1..target) {
                delay(if (star == 1) 0L else STAR_STAGGER_MS)
                displayCount = star
                launch {
                    val scale = scales[star - 1]
                    scale.animateTo(POP_SCALE, tween(POP_UP_MS))
                    scale.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessHigh / 2))
                }
            }
        }
    }

    val rowScale by animateFloatAsState(
        targetValue = if (pressed && animationsEnabled) PRESSED_ROW_SCALE else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "starRowScale",
    )
    val shown = dragValue ?: displayCount

    val gestureModifier =
        if (onRatingChanged == null) {
            Modifier
        } else {
            Modifier.pointerInput(touchSlop) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    pressed = true
                    val width = this.size.width.toFloat()
                    val pressedStar = starAtPosition(down.position.x, width)
                    var endStar = pressedStar
                    var dragged = false
                    var released = false
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            released = true
                            break
                        }
                        if (!dragged && abs(change.position.x - down.position.x) > touchSlop) dragged = true
                        if (dragged) {
                            val star = starAtPosition(change.position.x, width)
                            if (star != dragValue) {
                                dragValue = star
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            endStar = star
                            change.consume()
                        }
                    }
                    pressed = false
                    dragValue = null
                    if (released) {
                        val next = ratingOnRelease(currentRating, dragged, pressedStar, endStar)
                        sequencePending = !dragged
                        if (dragged) displayCount = next ?: 0
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnChange?.invoke(next)
                    }
                }
            }
        }

    val semanticsModifier =
        Modifier.semantics(mergeDescendants = true) {
            val value = rating ?: 0
            progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), 0f..MAX_STARS.toFloat(), MAX_STARS - 1)
            stateDescription = String.format(Locale.getDefault(), stateDescriptionFormat, value)
            if (onRatingChanged != null) {
                setProgress { requested ->
                    val next = slideTo(requested).takeIf { it > 0 }
                    sequencePending = false
                    onRatingChanged(next)
                    true
                }
            }
        }

    Row(
        modifier =
            modifier
                .then(semanticsModifier)
                .graphicsLayer {
                    scaleX = rowScale
                    scaleY = rowScale
                }.then(gestureModifier),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        (1..MAX_STARS).forEach { starIndex ->
            val filled = isStarFilled(shown, starIndex)
            Box(
                modifier =
                    Modifier
                        .size(size)
                        .graphicsLayer {
                            val scale = scales[starIndex - 1].value
                            scaleX = scale
                            scaleY = scale
                        },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (filled) NexoIcons.Star else NexoIcons.StarBorder,
                    contentDescription = null,
                    tint = if (filled) AccentYellow else MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(size),
                )
            }
        }
    }
}

// ─── Previews ─────────────────────────────────────────────────────────

@Preview(showBackground = true)
@Composable
private fun StarRatingDarkPreview() {
    NexoTheme(darkTheme = true) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StarRating(rating = 4, onRatingChanged = {})
            StarRating(rating = null, onRatingChanged = {})
            StarRating(rating = 5)
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun StarRatingLightPreview() {
    NexoTheme(darkTheme = false) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StarRating(rating = 3, onRatingChanged = {})
            StarRating(rating = null, onRatingChanged = {})
        }
    }
}
