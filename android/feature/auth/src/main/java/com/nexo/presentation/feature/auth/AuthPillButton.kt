package com.nexo.presentation.feature.auth

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.util.lerp
import com.nexo.ui.tags.AuthTags

internal enum class AuthPillTone { ORANGE, WHITE }

private class PillPalette(
    val rim: Brush,
    val rimSheen: Brush?,
    val face: Brush,
    val faceShade: Brush?,
    val edge: Color,
    val content: Color,
    val trailing: Color,
)

private val OrangePill =
    PillPalette(
        rim =
            Brush.verticalGradient(
                0f to Color(0xFFFFA23E),
                0.12f to Color(0xFFFE952D),
                0.55f to Color(0xFFF97516),
                0.92f to Color(0xFFE65301),
                1f to Color(0xFFE85401),
            ),
        rimSheen =
            Brush.horizontalGradient(
                0f to Color(0x66FFC56E),
                0.45f to Color(0x1AFFC56E),
                0.9f to Color(0x00FFC56E),
                1f to Color(0x4DFFB35A),
            ),
        // White text needs 3:1, so the bright top tone ends above the text line.
        face =
            Brush.verticalGradient(
                0f to Color(0xFFFF7A04),
                0.34f to Color(0xFFF46800),
                0.7f to Color(0xFFF16200),
                1f to Color(0xFFEC5800),
            ),
        faceShade = Brush.horizontalGradient(0f to Color(0x59E04E00), 0.6f to Color(0x00E04E00)),
        edge = Color.Transparent,
        content = Color.White,
        trailing = Color.White,
    )

private val OrangePillDisabled =
    PillPalette(
        rim = Brush.verticalGradient(listOf(Color(0xFFFFE7D3), Color(0xFFF3C9A8))),
        rimSheen = null,
        face = Brush.verticalGradient(listOf(Color(0xFFFCDDC5), Color(0xFFF9D2B5))),
        faceShade = null,
        edge = Color.Transparent,
        content = Color(0xFF8A4513),
        trailing = Color(0xFF8A4513),
    )

private val WhitePill =
    PillPalette(
        rim =
            Brush.verticalGradient(
                0f to Color.White,
                0.5f to Color(0xFFF8F8FA),
                0.94f to Color(0xFFE6E6EC),
                1f to Color(0xFFEAE9F0),
            ),
        rimSheen = null,
        face = Brush.verticalGradient(listOf(Color(0xFFFDFDFD), Color(0xFFF8F8F9))),
        faceShade = null,
        edge = Color(0xFFEAE4E6),
        content = AuthInk,
        trailing = Color(0xFF62657A),
    )

private val WhitePillDisabled =
    PillPalette(
        rim = Brush.verticalGradient(listOf(Color(0xFFF8F5F6), Color(0xFFE9E6EA))),
        rimSheen = null,
        face = Brush.verticalGradient(listOf(Color(0xFFF4F1F2), Color(0xFFF1EEF0))),
        faceShade = null,
        edge = Color(0xFFE6E0E2),
        content = Color(0xFF59647C),
        trailing = Color(0xFF8A90A2),
    )

private val PillMinHeight = 59.dp
private val RimHorizontal = 5.5.dp
private val RimVertical = 4.5.dp
private val PressDepth = 1.5.dp
private val GlowRadius = 16.dp
private val GlowOffset = 9.dp
private val GlowColor = Color(0xFFFF9A45)
private const val GlowAlpha = 0.5f
private const val PressMs = 110

/**
 * The raised pill every filled auth action wears: an outer rim lit from above,
 * an inner face, and a warm glow underneath.
 *
 * [loading] swaps the content for a spinner but keeps the active colours, so a
 * pending action does not read as an unavailable one. It does not disable the
 * button; that stays with [enabled].
 */
@Composable
internal fun AuthPillButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    tone: AuthPillTone = AuthPillTone.ORANGE,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: ImageVector? = null,
) {
    val raised = enabled || loading
    val palette =
        when (tone) {
            AuthPillTone.ORANGE -> if (raised) OrangePill else OrangePillDisabled
            AuthPillTone.WHITE -> if (raised) WhitePill else WhitePillDisabled
        }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val press = animateFloatAsState(if (pressed) 1f else 0f, tween(PressMs), label = "authPillPress")

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = PillMinHeight)
                .graphicsLayer { translationY = press.value * PressDepth.toPx() }
                .dropShadow(AuthPillShape) {
                    radius = GlowRadius.toPx()
                    color = GlowColor
                    offset = Offset(0f, lerp(GlowOffset.toPx(), GlowOffset.toPx() / 3, press.value))
                    alpha = if (raised) lerp(GlowAlpha, GlowAlpha / 2, press.value) else 0f
                }.pillSurface(palette)
                .clip(AuthPillShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(color = palette.content),
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides palette.content) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp).testTag(AuthTags.LOADING),
                    strokeWidth = 2.5.dp,
                    color = palette.content,
                )
            } else {
                Row(
                    modifier =
                        Modifier.padding(
                            start = 22.dp,
                            end = if (trailingIcon != null) 46.dp else 22.dp,
                            top = 12.dp,
                            bottom = 12.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (leadingIcon != null) {
                        leadingIcon()
                        Spacer(modifier = Modifier.width(16.dp))
                    }
                    Text(text = label, style = AuthText.Button, textAlign = TextAlign.Center)
                }
                if (trailingIcon != null) {
                    Icon(
                        imageVector = trailingIcon,
                        contentDescription = null,
                        tint = palette.trailing,
                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 15.dp).size(28.dp),
                    )
                }
            }
        }
    }
}

private val GlowBleedSide = 24.dp
private val GlowBleedTop = 8.dp
private val GlowBleedBottom = 24.dp

/**
 * For containers that clip or fade as a layer, such as `AnimatedVisibility`:
 * lends them room for the glow without changing the space they take. The
 * content gives it back with [glowBleedPadding].
 */
internal fun Modifier.glowBleed(): Modifier =
    layout { measurable, constraints ->
        val side = GlowBleedSide.roundToPx()
        val top = GlowBleedTop.roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = 2 * side))
        val height = placeable.height - top - GlowBleedBottom.roundToPx()
        layout((placeable.width - 2 * side).coerceAtLeast(0), height.coerceAtLeast(0)) {
            placeable.place(-side, -top)
        }
    }

internal fun Modifier.glowBleedPadding(): Modifier = padding(start = GlowBleedSide, end = GlowBleedSide, top = GlowBleedTop, bottom = GlowBleedBottom)

private fun Modifier.pillSurface(palette: PillPalette): Modifier =
    drawWithCache {
        val outer = CornerRadius(size.height / 2)
        val inset = Offset(RimHorizontal.toPx(), RimVertical.toPx())
        val faceSize = Size(size.width - inset.x * 2, size.height - inset.y * 2)
        val inner = CornerRadius(faceSize.height / 2)
        val hairline = 1.dp.toPx()
        onDrawBehind {
            drawRoundRect(palette.rim, cornerRadius = outer)
            palette.rimSheen?.let { drawRoundRect(it, cornerRadius = outer) }
            drawRoundRect(palette.face, topLeft = inset, size = faceSize, cornerRadius = inner)
            palette.faceShade?.let { drawRoundRect(it, topLeft = inset, size = faceSize, cornerRadius = inner) }
            if (palette.edge != Color.Transparent) {
                drawRoundRect(
                    palette.edge,
                    topLeft = Offset(hairline / 2, hairline / 2),
                    size = Size(size.width - hairline, size.height - hairline),
                    cornerRadius = CornerRadius((size.height - hairline) / 2),
                    style = Stroke(hairline),
                )
            }
        }
    }
