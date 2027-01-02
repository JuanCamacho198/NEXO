package com.nexo.ui.components.atoms

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.theme.nexoColors
import kotlinx.coroutines.currentCoroutineContext

/** Semantic severity for a NEXO floating snackbar pill. */
enum class NexoSnackbarTone {
    INFO,
    SUCCESS,
    WARNING,
    ERROR,
}

/**
 * Rich [SnackbarVisuals] carrying an explicit [NexoSnackbarTone] so toasts and
 * in-app notices preserve their semantic icon and border accent. Plain
 * `showSnackbar(String)` calls fall back cleanly to [NexoSnackbarTone.INFO].
 */
data class NexoSnackbarVisuals(
    override val message: String,
    val tone: NexoSnackbarTone = NexoSnackbarTone.INFO,
    override val actionLabel: String? = null,
    override val withDismissAction: Boolean = false,
    override val duration: SnackbarDuration = SnackbarDuration.Short,
) : SnackbarVisuals

private val SnackbarCornerRadius = RoundedCornerShape(20.dp)
private val SnackbarMaxWidth = 560.dp
private val SnackbarElevation = 10.dp
private val IconBadgeSize = 28.dp
private val IconGlyphSize = 16.dp
private const val BADGE_BACKGROUND_ALPHA = 0.14f
private const val ACTION_PILL_BACKGROUND_ALPHA = 0.14f
private const val SEVERITY_BORDER_ALPHA = 0.32f
private const val UPWARD_DISMISS_THRESHOLD_PX = 40f

private val SuccessAccent = Color(0xFF22C55E)
private val ErrorAccent = Color(0xFFEF4444)
private val WarningAccent = Color(0xFFF59E0B)

/**
 * Identity-styled top floating capsule snackbar for NEXO.
 *
 * Features a 28dp semantic icon badge, `surfaceContainerHigh` pill with
 * subtle severity border and 10dp shadow, compact pill action, natural swipe
 * dismissal (horizontal or upward), and subtle haptics on ERROR / SUCCESS.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NexoSnackbar(
    snackbarData: SnackbarData,
    modifier: Modifier = Modifier,
    dismissContentDescription: String? = null,
) {
    val tone = (snackbarData.visuals as? NexoSnackbarVisuals)?.tone ?: NexoSnackbarTone.INFO
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(snackbarData) {
        if (tone == NexoSnackbarTone.ERROR || tone == NexoSnackbarTone.SUCCESS) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    val dismissState =
        rememberSwipeToDismissBoxState(
            confirmValueChange = { target ->
                if (target != SwipeToDismissBoxValue.Settled) {
                    snackbarData.dismiss()
                    true
                } else {
                    false
                }
            },
        )

    SwipeToDismissBox(
        state = dismissState,
        backgroundContent = {},
        modifier = modifier,
    ) {
        SnackbarSurface(
            message = snackbarData.visuals.message,
            tone = tone,
            actionLabel = snackbarData.visuals.actionLabel,
            withDismissAction = snackbarData.visuals.withDismissAction,
            onAction = snackbarData::performAction,
            onDismiss = snackbarData::dismiss,
            dismissContentDescription = dismissContentDescription,
        )
    }
}

/**
 * Stateless body of [NexoSnackbar].
 *
 * Split from the Material [SnackbarData] contract so the surface can be
 * previewed and driven directly. [NexoSnackbar] is the production entry point
 * and forwards its data here unchanged.
 */
@Composable
internal fun SnackbarSurface(
    message: String,
    modifier: Modifier = Modifier,
    tone: NexoSnackbarTone = NexoSnackbarTone.INFO,
    actionLabel: String? = null,
    withDismissAction: Boolean = false,
    onAction: () -> Unit = {},
    onDismiss: () -> Unit = {},
    dismissContentDescription: String? = null,
) {
    var motionScale by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(Unit) {
        motionScale =
            currentCoroutineContext()[MotionDurationScale.Key]?.scaleFactor ?: 1f
    }
    val startScale = NexoSnackbarMotion.enterStartScale(motionScale)
    val colors = nexoColors
    val accent = toneAccentColor(tone, colors.accentOrange)
    val borderColor =
        if (tone == NexoSnackbarTone.INFO) {
            colors.borderSubtle
        } else {
            accent.copy(alpha = SEVERITY_BORDER_ALPHA)
        }

    var upwardDrag by remember { mutableFloatStateOf(0f) }

    Box(modifier = modifier) {
        AnimatedVisibility(
            visible = true,
            enter =
                slideInVertically(
                    animationSpec = NexoSnackbarMotion.enterSpec(),
                    initialOffsetY = { NexoSnackbarMotion.enterOffset(it, motionScale).y },
                ) +
                    fadeIn(animationSpec = NexoSnackbarMotion.enterSpec()) +
                    scaleIn(
                        initialScale = startScale,
                        animationSpec = NexoSnackbarMotion.enterSpec(),
                    ),
            exit =
                slideOutVertically(
                    animationSpec = NexoSnackbarMotion.exitSpec(),
                    targetOffsetY = { NexoSnackbarMotion.exitOffset(it, motionScale).y },
                ) +
                    fadeOut(animationSpec = NexoSnackbarMotion.exitSpec()),
        ) {
            Row(
                modifier =
                    Modifier
                        .widthIn(max = SnackbarMaxWidth)
                        .shadow(elevation = SnackbarElevation, shape = SnackbarCornerRadius)
                        .clip(SnackbarCornerRadius)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(BorderStroke(1.dp, borderColor), SnackbarCornerRadius)
                        .pointerInput(onDismiss) {
                            detectVerticalDragGestures(
                                onDragStart = { upwardDrag = 0f },
                                onDragCancel = { upwardDrag = 0f },
                                onDragEnd = {
                                    if (upwardDrag <= -UPWARD_DISMISS_THRESHOLD_PX) {
                                        onDismiss()
                                    }
                                    upwardDrag = 0f
                                },
                                onVerticalDrag = { _, dragAmount ->
                                    if (dragAmount < 0f) {
                                        upwardDrag += dragAmount
                                    }
                                },
                            )
                        }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(IconBadgeSize)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = BADGE_BACKGROUND_ALPHA)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = toneIcon(tone),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(IconGlyphSize),
                    )
                }

                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                if (actionLabel != null) {
                    Box(
                        modifier =
                            Modifier
                                .clip(CircleShape)
                                .background(accent.copy(alpha = ACTION_PILL_BACKGROUND_ALPHA))
                                .clickable(onClick = onAction)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = actionLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            maxLines = 1,
                        )
                    }
                }

                if (withDismissAction) {
                    Spacer(modifier = Modifier.width(2.dp))
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = NexoIcons.Close,
                            contentDescription = dismissContentDescription,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun toneAccentColor(
    tone: NexoSnackbarTone,
    infoAccent: Color,
): Color =
    when (tone) {
        NexoSnackbarTone.SUCCESS -> SuccessAccent
        NexoSnackbarTone.ERROR -> ErrorAccent
        NexoSnackbarTone.WARNING -> WarningAccent
        NexoSnackbarTone.INFO -> infoAccent
    }

private fun toneIcon(tone: NexoSnackbarTone): ImageVector =
    when (tone) {
        NexoSnackbarTone.SUCCESS -> Icons.Rounded.Check
        NexoSnackbarTone.ERROR -> Icons.Rounded.ErrorOutline
        NexoSnackbarTone.WARNING -> Icons.Rounded.WarningAmber
        NexoSnackbarTone.INFO -> Icons.Rounded.Info
    }

@Preview(showBackground = true)
@Composable
private fun SnackbarDarkPreview() {
    NexoTheme(darkTheme = true) {
        SnackbarPreviewScaffold()
    }
}

@Preview(showBackground = true)
@Composable
private fun SnackbarLightPreview() {
    NexoTheme(darkTheme = false) {
        SnackbarPreviewScaffold()
    }
}

@Composable
private fun SnackbarPreviewScaffold() {
    val hostState = remember { SnackbarHostState() }
    LaunchedEffect(hostState) {
        hostState.showSnackbar(
            NexoSnackbarVisuals(
                message = "Sample message",
                tone = NexoSnackbarTone.SUCCESS,
                actionLabel = "Undo",
                withDismissAction = true,
                duration = SnackbarDuration.Indefinite,
            ),
        )
    }
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(16.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        SnackbarHost(hostState = hostState) { data ->
            NexoSnackbar(snackbarData = data)
        }
    }
}
