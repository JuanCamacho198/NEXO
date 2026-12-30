package com.nexo.presentation.feature.bookdetail

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nexo.domain.model.ReadingStatus
import com.nexo.feature.bookdetail.R
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.rememberAnimationsEnabled
import com.nexo.ui.theme.nexoColors
import kotlinx.coroutines.launch

private val SegmentHeight = 40.dp
private val SegmentCornerRadius = 12.dp
private const val FAVORITE_POP_SCALE = 1.24f
private const val FAVORITE_UNCHECK_SCALE = 0.92f
private const val FAVORITE_UNCHECK_MS = 140
private const val FAVORITE_RING_MS = 240
private const val MILESTONE_GLOW_MS = 450

@Composable
internal fun BookStatusRow(
    manualStatus: ReadingStatus?,
    progressPercentage: Float,
    isFavorite: Boolean,
    onStatusChanged: (ReadingStatus?) -> Unit,
    onFavoriteChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val haptics = LocalHapticFeedback.current
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val animationsEnabled = rememberAnimationsEnabled()
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val state = statusSegmentState(manualStatus, progressPercentage)
    val shape = RoundedCornerShape(SegmentCornerRadius)
    val automaticLabel = stringResource(R.string.book_detail_status_automatic)

    val selectedIndex = StatusSegmentOrder.indexOf(state.selected).coerceAtLeast(0)
    val indicatorIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec =
            if (animationsEnabled) {
                spring(dampingRatio = 0.85f, stiffness = 500f)
            } else {
                tween(0)
            },
        label = "statusIndicatorIndex",
    )
    val indicatorFill by animateColorAsState(
        targetValue = if (!state.automatic) colors.accentOrange else Color.Transparent,
        animationSpec = tween(if (animationsEnabled) 180 else 0),
        label = "statusIndicatorFill",
    )
    val indicatorStroke by animateColorAsState(
        targetValue = if (state.automatic) colors.accentOrange else Color.Transparent,
        animationSpec = tween(if (animationsEnabled) 180 else 0),
        label = "statusIndicatorStroke",
    )

    var milestonePulseKey by remember { mutableIntStateOf(0) }
    val milestoneGlow = remember { Animatable(0f) }
    LaunchedEffect(milestonePulseKey) {
        if (milestonePulseKey > 0 && animationsEnabled) {
            milestoneGlow.snapTo(0f)
            milestoneGlow.animateTo(1f, tween(MILESTONE_GLOW_MS, easing = FastOutSlowInEasing))
            milestoneGlow.snapTo(0f)
        }
    }

    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .height(SegmentHeight)
                    .clip(shape)
                    .border(1.dp, colors.borderSubtle, shape)
                    .drawBehind {
                        val count = StatusSegmentOrder.size
                        if (count <= 0) return@drawBehind
                        val slotWidth = size.width / count
                        val left =
                            if (isRtl) {
                                size.width - (indicatorIndex + 1f) * slotWidth
                            } else {
                                indicatorIndex * slotWidth
                            }
                        val radius = CornerRadius(SegmentCornerRadius.toPx())
                        if (indicatorFill.alpha > 0f) {
                            drawRoundRect(
                                color = indicatorFill,
                                topLeft = Offset(left, 0f),
                                size = Size(slotWidth, size.height),
                                cornerRadius = radius,
                            )
                        }
                        if (indicatorStroke.alpha > 0f) {
                            val strokeWidth = 1.5.dp.toPx()
                            val inset = strokeWidth / 2f
                            drawRoundRect(
                                color = indicatorStroke,
                                topLeft = Offset(left + inset, inset),
                                size = Size(slotWidth - strokeWidth, size.height - strokeWidth),
                                cornerRadius = radius,
                                style = Stroke(width = strokeWidth),
                            )
                        }
                        val glow = milestoneGlow.value
                        if (glow > 0f && glow < 1f) {
                            val completedSlot = StatusSegmentOrder.indexOf(ReadingStatus.COMPLETED)
                            val cx =
                                if (isRtl) {
                                    size.width - (completedSlot + 0.5f) * slotWidth
                                } else {
                                    (completedSlot + 0.5f) * slotWidth
                                }
                            val radiusPx = (slotWidth * 0.4f) + (slotWidth * 0.9f * glow)
                            val alpha = (1f - glow) * 0.45f
                            drawCircle(
                                brush =
                                    Brush.radialGradient(
                                        colors = listOf(colors.accentOrange.copy(alpha = alpha), Color.Transparent),
                                        center = Offset(cx, size.height / 2f),
                                        radius = radiusPx.coerceAtLeast(1f),
                                    ),
                                radius = radiusPx,
                                center = Offset(cx, size.height / 2f),
                            )
                        }
                    },
        ) {
            StatusSegmentOrder.forEach { status ->
                val isSelected = status == state.selected
                val filled = isSelected && !state.automatic
                val outlined = isSelected && state.automatic
                val contentColor by animateColorAsState(
                    targetValue =
                        when {
                            filled -> colors.onAccentOrange
                            outlined -> colors.accentOrange
                            else -> colors.textSecondary
                        },
                    animationSpec = tween(if (animationsEnabled) 180 else 0),
                    label = "statusContentColor",
                )
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(SegmentHeight)
                            .clip(shape)
                            .semantics {
                                role = Role.RadioButton
                                selected = isSelected
                                if (outlined) stateDescription = automaticLabel
                            }.clickable {
                                val next = statusAfterTap(manualStatus, status)
                                if (next == ReadingStatus.COMPLETED) {
                                    milestonePulseKey++
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    uiSoundPlayer.play(UiSound.MILESTONE)
                                } else {
                                    uiSoundPlayer.play(UiSound.PILL)
                                }
                                onStatusChanged(next)
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(status.labelRes()),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = contentColor,
                        maxLines = 1,
                    )
                }
            }
        }
        FavoriteHeartButton(
            isFavorite = isFavorite,
            animationsEnabled = animationsEnabled,
            onToggle = onFavoriteChanged,
        )
    }
}

@Composable
private fun FavoriteHeartButton(
    isFavorite: Boolean,
    animationsEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val colors = nexoColors
    val haptics = LocalHapticFeedback.current
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val scope = rememberCoroutineScope()
    val heartScale = remember { Animatable(1f) }
    val ringProgress = remember { Animatable(0f) }

    val tint by animateColorAsState(
        targetValue = if (isFavorite) colors.accentOrange else colors.textSecondary,
        animationSpec = tween(if (animationsEnabled) 160 else 0),
        label = "favoriteTint",
    )

    IconButton(
        onClick = {
            val next = !isFavorite
            if (next) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                uiSoundPlayer.play(UiSound.FAVORITE)
                if (animationsEnabled) {
                    scope.launch {
                        heartScale.snapTo(1f)
                        heartScale.animateTo(
                            FAVORITE_POP_SCALE,
                            tween(durationMillis = 90, easing = FastOutSlowInEasing),
                        )
                        heartScale.animateTo(
                            1f,
                            spring(dampingRatio = 0.48f, stiffness = Spring.StiffnessMediumLow),
                        )
                    }
                    scope.launch {
                        ringProgress.snapTo(0.01f)
                        ringProgress.animateTo(1f, tween(FAVORITE_RING_MS, easing = FastOutSlowInEasing))
                        ringProgress.snapTo(0f)
                    }
                }
            } else {
                uiSoundPlayer.play(UiSound.TOGGLE_OFF)
                if (animationsEnabled) {
                    scope.launch {
                        heartScale.snapTo(FAVORITE_UNCHECK_SCALE)
                        heartScale.animateTo(1f, tween(FAVORITE_UNCHECK_MS, easing = FastOutSlowInEasing))
                    }
                }
            }
            onToggle(next)
        },
        modifier = Modifier.size(SegmentHeight + 4.dp).width(SegmentHeight + 4.dp),
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val ring = ringProgress.value
            if (ring > 0f && ring < 1f) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val maxRadius = size.minDimension * 0.48f
                    val radius = maxRadius * (0.45f + 0.55f * ring)
                    val alpha = (1f - ring) * 0.55f
                    drawCircle(
                        color = colors.accentOrange.copy(alpha = alpha),
                        radius = radius,
                        style = Stroke(width = 1.8.dp.toPx() * (1f - ring * 0.5f)),
                    )
                }
            }
            Icon(
                imageVector = if (isFavorite) NexoIcons.Favorite else NexoIcons.FavoriteBorder,
                contentDescription =
                    stringResource(
                        if (isFavorite) R.string.book_detail_favorite_remove else R.string.book_detail_favorite_add,
                    ),
                tint = tint,
                modifier =
                    Modifier.graphicsLayer {
                        scaleX = heartScale.value
                        scaleY = heartScale.value
                    },
            )
        }
    }
}

private fun ReadingStatus.labelRes(): Int =
    when (this) {
        ReadingStatus.TO_READ -> R.string.book_detail_status_to_read
        ReadingStatus.READING -> R.string.book_detail_status_reading
        ReadingStatus.COMPLETED -> R.string.book_detail_status_finished
    }
