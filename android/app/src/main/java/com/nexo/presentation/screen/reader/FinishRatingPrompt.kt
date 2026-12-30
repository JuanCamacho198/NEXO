package com.nexo.presentation.screen.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.atoms.StarRating
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.rememberAnimationsEnabled
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors
import kotlinx.coroutines.launch

private const val FINISH_ENTER_START_SCALE = 0.94f
private const val FINISH_ENTER_MS = 260
private const val FINISH_GLOW_MS = 450

@Composable
fun FinishRatingPrompt(
    rating: Int?,
    onRatingChanged: (Int?) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val animationsEnabled = rememberAnimationsEnabled()
    val enterProgress = remember { Animatable(if (animationsEnabled) 0f else 1f) }
    val glowProgress = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        uiSoundPlayer.play(UiSound.MILESTONE)
        if (animationsEnabled) {
            launch {
                enterProgress.animateTo(1f, tween(FINISH_ENTER_MS, easing = FastOutSlowInEasing))
            }
            launch {
                glowProgress.snapTo(0.01f)
                glowProgress.animateTo(1f, tween(FINISH_GLOW_MS, easing = FastOutSlowInEasing))
                glowProgress.snapTo(0f)
            }
        }
    }

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .graphicsLayer {
                    val p = enterProgress.value
                    alpha = p
                    val scale = FINISH_ENTER_START_SCALE + (1f - FINISH_ENTER_START_SCALE) * p
                    scaleX = scale
                    scaleY = scale
                },
        shape = RoundedCornerShape(NexoDimens.cardCornerRadius),
        color = colors.surface,
        contentColor = colors.textPrimary,
        shadowElevation = 6.dp,
    ) {
        Column(
            modifier =
                Modifier
                    .drawBehind {
                        val glow = glowProgress.value
                        if (glow > 0f && glow < 1f) {
                            val center = Offset(size.width * 0.5f, size.height * 0.35f)
                            val maxRadius = size.maxDimension * 0.85f
                            val radius = (maxRadius * (0.2f + 0.8f * glow)).coerceAtLeast(1f)
                            val alpha = (1f - glow) * 0.28f
                            drawCircle(
                                brush =
                                    Brush.radialGradient(
                                        colors = listOf(colors.accentOrange.copy(alpha = alpha), Color.Transparent),
                                        center = center,
                                        radius = radius,
                                    ),
                                radius = radius,
                                center = center,
                            )
                        }
                    }.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.reader_finish_prompt),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = NexoIcons.Close,
                        contentDescription = stringResource(R.string.reader_finish_dismiss),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            StarRating(
                rating = rating,
                onRatingChanged = onRatingChanged,
                stateDescriptionFormat = stringResource(R.string.book_detail_rating_state),
            )
        }
    }
}
