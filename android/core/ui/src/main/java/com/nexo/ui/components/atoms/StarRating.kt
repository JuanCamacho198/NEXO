package com.nexo.ui.components.atoms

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
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.rememberAnimationsEnabled
import com.nexo.ui.theme.AccentYellow
import com.nexo.ui.theme.NexoTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val MAX_STARS = 5
internal const val MAX_HALF_UNITS = MAX_STARS * 2
internal const val STAR_STAGGER_MS = 40L
private const val POP_UP_MS = 40
private const val POP_SCALE = 1.25f
private const val PRESSED_ROW_SCALE = 1.15f
private const val SLIDER_STEPS = MAX_HALF_UNITS - 1

internal enum class StarFill { EMPTY, HALF, FULL }

/** Tapping the position that already holds the rating clears it. */
internal fun ratingAfterTap(
    current: Int?,
    tapped: Int,
): Int? = if (current == tapped) null else tapped

/**
 * Half-units (1..10) under horizontal position [x] of a row [width] pixels wide: the left half
 * of star N is `2N - 1` (N - 0.5 stars), the right half is `2N` (N stars).
 */
internal fun halfUnitsAtPosition(
    x: Float,
    width: Float,
): Int = if (width <= 0f) 1 else ((x / width * MAX_HALF_UNITS).toInt() + 1).coerceIn(1, MAX_HALF_UNITS)

/** Value committed when the finger lifts: a plain tap toggles, a drag keeps where it ended. */
internal fun ratingOnRelease(
    current: Int?,
    dragged: Boolean,
    pressed: Int,
    end: Int,
): Int? = if (dragged) end else ratingAfterTap(current, pressed)

internal fun starFillAt(
    shownHalfUnits: Int,
    starIndex: Int,
): StarFill =
    when {
        starIndex * 2 <= shownHalfUnits -> StarFill.FULL
        starIndex * 2 - 1 == shownHalfUnits -> StarFill.HALF
        else -> StarFill.EMPTY
    }

internal fun starDelayMs(starIndex: Int): Long = (starIndex - 1) * STAR_STAGGER_MS

private fun slideTo(stars: Float): Int = (stars * 2).roundToInt().coerceIn(0, MAX_HALF_UNITS)

/** "4,5" / "4.5" with the locale's separator; whole values drop the decimal ("4"). */
fun formatStars(
    halfUnits: Int,
    locale: Locale = Locale.getDefault(),
): String = if (halfUnits % 2 == 0) (halfUnits / 2).toString() else String.format(locale, "%.1f", halfUnits / 2.0)

/**
 * Five-star rating in half steps. [rating] is half-units 1..10 (10 = 5 stars) or null (unrated).
 * The left half of star N sets N - 0.5, the right half sets N; tapping the current value clears
 * it; pressing and dragging scrubs in 0.5 steps and commits on release. Exposed as a slider for
 * accessibility; display-only when [onRatingChanged] is null.
 *
 * @param stateDescriptionFormat Spoken value, with the stars (0 when unrated) as `%1$s`.
 */
@Composable
fun StarRating(
    rating: Int?,
    onRatingChanged: ((Int?) -> Unit)? = null,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    stateDescriptionFormat: String = "%1\$s of 5 stars",
) {
    val animationsEnabled = rememberAnimationsEnabled()
    val haptics = LocalHapticFeedback.current
    val uiSoundPlayer = LocalUiSoundPlayer.current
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
            val lastStar = (target + 1) / 2
            for (star in 1..lastStar) {
                delay(if (star == 1) 0L else STAR_STAGGER_MS)
                displayCount = minOf(star * 2, target)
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
                    val pressedValue = halfUnitsAtPosition(down.position.x, width)
                    var endValue = pressedValue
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
                            val value = halfUnitsAtPosition(change.position.x, width)
                            if (value != dragValue) {
                                dragValue = value
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            endValue = value
                            change.consume()
                        }
                    }
                    pressed = false
                    dragValue = null
                    if (released) {
                        val next = ratingOnRelease(currentRating, dragged, pressedValue, endValue)
                        sequencePending = !dragged
                        if (dragged) displayCount = next ?: 0
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (next != null) {
                            uiSoundPlayer.playStar(((next + 1) / 2).coerceIn(1, MAX_STARS))
                        } else {
                            uiSoundPlayer.play(UiSound.TOGGLE_OFF)
                        }
                        currentOnChange?.invoke(next)
                    }
                }
            }
        }

    val semanticsModifier =
        Modifier.semantics(mergeDescendants = true) {
            val value = rating ?: 0
            progressBarRangeInfo = ProgressBarRangeInfo(value / 2f, 0f..MAX_STARS.toFloat(), SLIDER_STEPS)
            stateDescription = String.format(Locale.getDefault(), stateDescriptionFormat, formatStars(value))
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
            val fill = starFillAt(shown, starIndex)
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
                    imageVector =
                        when (fill) {
                            StarFill.FULL -> NexoIcons.Star
                            StarFill.HALF -> NexoIcons.StarHalf
                            StarFill.EMPTY -> NexoIcons.StarBorder
                        },
                    contentDescription = null,
                    tint = if (fill == StarFill.EMPTY) MaterialTheme.colorScheme.outline else AccentYellow,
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
            StarRating(rating = 9, onRatingChanged = {})
            StarRating(rating = null, onRatingChanged = {})
            StarRating(rating = 10)
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun StarRatingLightPreview() {
    NexoTheme(darkTheme = false) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StarRating(rating = 5, onRatingChanged = {})
            StarRating(rating = null, onRatingChanged = {})
        }
    }
}
