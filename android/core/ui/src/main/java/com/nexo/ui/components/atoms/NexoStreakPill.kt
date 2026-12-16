package com.nexo.ui.components.atoms

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nexo.domain.streak.StreakStatus
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.pressScaleClickable
import com.nexo.ui.theme.nexoColors

/** Share of the flame colour behind a streak that is done for today. */
private const val DoneContainerAlpha = 0.16f

/**
 * The reading-streak flame, the same on Home and on every tab's bar.
 *
 * - [StreakStatus.DONE_TODAY]: a coloured flame on a soft flame-tinted pill, with the count.
 * - [StreakStatus.AT_RISK]: a grey flame with the count; today is not done yet.
 * - [StreakStatus.NONE]: a grey flame alone.
 *
 * A done flame gives one small spring "flare" the first time it appears.
 *
 * @param surfaceAlpha Opacity of the neutral pill, below 1 where it sits on a photo.
 */
@Composable
fun NexoStreakPill(
    days: Int,
    status: StreakStatus,
    contentDescription: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    height: Dp = 32.dp,
    iconSize: Dp = 18.dp,
    surfaceAlpha: Float = 1f,
) {
    val colors = nexoColors
    val done = status == StreakStatus.DONE_TODAY
    val showCount = days > 0 && status != StreakStatus.NONE
    var flared by rememberSaveable { mutableStateOf(false) }
    val flameScale = remember { Animatable(if (flared || !done) 1f else FlareStartScale) }
    LaunchedEffect(done) {
        if (done && !flared) {
            flameScale.animateTo(1f, spring(dampingRatio = FlareDamping, stiffness = FlareStiffness))
            flared = true
        }
    }
    val container = if (done) colors.streak.copy(alpha = DoneContainerAlpha) else colors.surface.copy(alpha = surfaceAlpha)
    Row(
        modifier =
            modifier
                .height(height)
                .then(
                    if (onClick != null) {
                        Modifier.pressScaleClickable(shape = CircleShape, onClickLabel = contentDescription, onClick = onClick)
                    } else {
                        Modifier
                    },
                ).background(container, CircleShape)
                .then(if (done) Modifier else Modifier.border(1.dp, colors.borderSubtle, CircleShape))
                .semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
                .padding(horizontal = if (showCount) 12.dp else (height - iconSize) / 2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = NexoIcons.Flame,
            contentDescription = null,
            tint = if (done) colors.streak else colors.textSecondary,
            modifier =
                Modifier.size(iconSize).graphicsLayer {
                    scaleX = flameScale.value
                    scaleY = flameScale.value
                },
        )
        if (showCount) {
            Text(
                text = days.toString(),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                maxLines = 1,
            )
        }
    }
}

private const val FlareStartScale = 0.6f
private const val FlareDamping = 0.35f
private const val FlareStiffness = 260f
