package com.nexo.ui.components.atoms

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.theme.nexoColors
import kotlin.math.roundToInt

/**
 * Determinate linear progress bar pre-colored to the NEXO theme.
 *
 * Implemented with a plain `Box` + `fillMaxWidth(progress)` instead of
 * Material 3's `LinearProgressIndicator`: the M3 indicator draws a small
 * residual stop at the end of the fill for fractional values (the "1% at
 * the end" artifact), and its internal drawable fights with custom
 * heights/clips. A plain fill has no such artifact and respects any
 * [Modifier] height/shape.
 *
 * The bar renders inside a [Row]; when [showPercentage] is `true` a small
 * `NN%` label is shown at the end of the track.
 *
 * @param progress Current progress in `[0f, 1f]`. Clamped internally.
 * @param modifier Modifier applied to the outer row. Default height 4dp.
 * @param height Thickness of the bar. Default `4.dp`.
 * @param showPercentage Whether to show the percentage label at the end of the track.
 */
@Composable
fun NexoProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
    showPercentage: Boolean = true,
    trackColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    indicatorColor: Color = nexoColors.accentOrange,
) {
    val clamped = progress.coerceIn(0f, 1f)
    val shape = RoundedCornerShape(height / 2)

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .height(height)
                    .clip(shape)
                    .background(trackColor),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (clamped > 0f) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth(clamped)
                            .height(height)
                            .clip(shape)
                            .background(indicatorColor),
                )
            }
        }
        if (showPercentage) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "${(clamped * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Indeterminate linear progress bar pre-colored to the NEXO theme.
 *
 * Replaces Material 3's indeterminate `LinearProgressIndicator` so there is no
 * trailing stop-indicator dot or gap artifact: a smooth rounded pill sweeps
 * cleanly across the rounded track.
 */
@Composable
fun NexoProgressBar(
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
    trackColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    indicatorColor: Color = nexoColors.accentOrange,
) {
    val shape = RoundedCornerShape(height / 2)
    val transition = rememberInfiniteTransition(label = "nexoIndeterminateProgress")
    val headFraction by transition.animateFloat(
        initialValue = -INDETERMINATE_SEGMENT_FRACTION,
        targetValue = 1f,
        animationSpec =
            infiniteRepeatable(
                animation = tween(durationMillis = INDETERMINATE_DURATION_MS, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart,
            ),
        label = "nexoIndeterminateHead",
    )

    Canvas(
        modifier =
            modifier
                .fillMaxWidth()
                .height(height)
                .clip(shape)
                .background(trackColor),
    ) {
        val segmentWidth = size.width * INDETERMINATE_SEGMENT_FRACTION
        val left = (headFraction * size.width).coerceIn(0f, size.width)
        val right = ((headFraction + INDETERMINATE_SEGMENT_FRACTION) * size.width).coerceIn(0f, size.width)
        val width = (right - left).coerceAtMost(segmentWidth)
        if (width > 0f) {
            val radius = size.height / 2f
            drawRoundRect(
                color = indicatorColor,
                topLeft = Offset(left, 0f),
                size = Size(width, size.height),
                cornerRadius = CornerRadius(radius, radius),
            )
        }
    }
}

private const val INDETERMINATE_SEGMENT_FRACTION = 0.35f
private const val INDETERMINATE_DURATION_MS = 1200

@Preview(showBackground = true)
@Composable
private fun NexoProgressBarDarkPreview() {
    NexoTheme(darkTheme = true) {
        NexoProgressBar(
            progress = 0.65f,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun NexoProgressBarLightPreview() {
    NexoTheme(darkTheme = false) {
        NexoProgressBar(
            progress = 0.65f,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
        )
    }
}
