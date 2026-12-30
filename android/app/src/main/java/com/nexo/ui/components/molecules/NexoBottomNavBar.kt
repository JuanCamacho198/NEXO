package com.nexo.ui.components.molecules

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.R
import com.nexo.presentation.navigation.NexoDestination
import com.nexo.presentation.screen.NavTags
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.theme.nexoColors

data class BottomNavItem(
    val route: String,
    @param:StringRes val labelRes: Int,
    val icon: ImageVector,
    /** Glyph shown while the tab is active; defaults to [icon] for tabs without a pair. */
    val selectedIcon: ImageVector = icon,
)

/**
 * Floating capsule navigation bar: icon+label tabs under ONE sliding selection pill.
 *
 * The capsule is an opaque `surfaceContainer` with a `borderSubtle` outline and a soft
 * shadow, inset from the screen sides and lifted off the system navigation inset. Opaque
 * on purpose: Compose shadows show through translucent surfaces. The margins around the
 * capsule are transparent and let touches through to the content behind.
 *
 * Tabs have equal weight, so a single float index drives the pill: it slides (with a
 * little overshoot, clipped to the capsule) from the old tab to the new one and is only
 * read while drawing. The selected tab uses the brand orange for its pill and icon, with
 * `onSurface` for the label (the light orange alone is too faint for small text). The
 * icon cross-fades outline to filled and bounces when its tab becomes selected, never on
 * first composition, and tapping a different tab gives a light haptic tick.
 *
 * **Behavior**: tap a tab → [onTabSelected] with its `route`. Each tab is
 * [selectable] with `Role.Tab`; the icon carries no content description so
 * TalkBack reads the label once instead of "Home, Home".
 *
 * @param destinations Ordered list of tabs to render.
 * @param currentRoute Currently active route, or `null` if no tab is active.
 * @param onTabSelected Invoked with the selected tab's `route`.
 * @param modifier Modifier applied to the outer container (margins and inset included).
 */
@Composable
fun NexoBottomNavBar(
    destinations: List<BottomNavItem>,
    currentRoute: String?,
    onTabSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
    tabModifier: (route: String) -> Modifier = { Modifier },
) {
    val haptics = LocalHapticFeedback.current
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val pillColor = nexoColors.accentOrange.copy(alpha = PillAlpha)
    val pillStrokeColor = nexoColors.accentOrange.copy(alpha = PillStrokeAlpha)
    val selectedIndex = destinations.indexOfFirst { it.route == currentRoute }
    val lastIndex = remember { floatArrayOf(0f) }
    if (selectedIndex >= 0) lastIndex[0] = selectedIndex.toFloat()
    val pillIndex by animateFloatAsState(
        targetValue = lastIndex[0],
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
        label = "navPillIndex",
    )
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = BarSideMargin, end = BarSideMargin, bottom = BarBottomGap),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(BarHeight)
                    .shadow(8.dp, CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer, CircleShape)
                    .border(1.dp, nexoColors.borderSubtle, CircleShape)
                    .clip(CircleShape)
                    .drawBehind {
                        if (selectedIndex < 0 || destinations.isEmpty()) return@drawBehind
                        val slot = size.width / destinations.size
                        val left = if (isRtl) size.width - (pillIndex + 1f) * slot else pillIndex * slot
                        val pillWidth = minOf(slot - 10.dp.toPx(), IconPillMaxWidth.toPx())
                        val pillHeight = IconPillHeight.toPx()
                        val pillLeft = left + (slot - pillWidth) / 2f
                        val pillTop = IconPillTop.toPx()
                        val radius = CornerRadius(pillHeight / 2f)
                        drawRoundRect(
                            color = pillColor,
                            topLeft = Offset(pillLeft, pillTop),
                            size = Size(pillWidth, pillHeight),
                            cornerRadius = radius,
                        )
                        drawRoundRect(
                            color = pillStrokeColor,
                            topLeft = Offset(pillLeft, pillTop),
                            size = Size(pillWidth, pillHeight),
                            cornerRadius = radius,
                            style = Stroke(width = 1.dp.toPx()),
                        )
                    },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            destinations.forEach { dest ->
                val isSelected = currentRoute == dest.route
                val navTag =
                    when (dest.route) {
                        NexoDestination.Home.route -> NavTags.HOME
                        NexoDestination.Library.route -> NavTags.LIBRARY
                        NexoDestination.Highlights.route -> NavTags.HIGHLIGHTS
                        NexoDestination.Settings.route -> NavTags.SETTINGS
                        else -> dest.route
                    }
                NexoBottomNavTab(
                    item = dest,
                    isSelected = isSelected,
                    modifier = Modifier.weight(1f).testTag(navTag).then(tabModifier(dest.route)),
                    onClick = {
                        if (!isSelected) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            uiSoundPlayer.play(UiSound.TAP)
                        }
                        onTabSelected(dest.route)
                    },
                )
            }
        }
    }
}

/**
 * A single selectable tab. The selection pill lives in the bar, so a tab only
 * animates its own icon and colours; nothing here changes the tab's size.
 */
@Composable
private fun NexoBottomNavTab(
    item: BottomNavItem,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val activeTint = nexoColors.accentOrange
    val inactiveTint = MaterialTheme.colorScheme.onSurfaceVariant
    val activeLabel = MaterialTheme.colorScheme.onSurface

    val iconTint by animateColorAsState(
        targetValue = if (isSelected) activeTint else inactiveTint,
        animationSpec = tween(200),
        label = "navIconTint",
    )
    val labelTint by animateColorAsState(
        targetValue = if (isSelected) activeLabel else inactiveTint,
        animationSpec = tween(200),
        label = "navLabelTint",
    )
    val filled by animateFloatAsState(
        targetValue = if (isSelected) 1f else 0f,
        animationSpec = tween(200),
        label = "navIconFill",
    )
    val bounce = remember { Animatable(1f) }
    val isFirstComposition = remember { booleanArrayOf(true) }
    LaunchedEffect(isSelected) {
        if (isFirstComposition[0]) {
            isFirstComposition[0] = false
            return@LaunchedEffect
        }
        if (isSelected) {
            bounce.snapTo(BounceStart)
            bounce.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium))
        }
    }

    Column(
        modifier =
            modifier
                .fillMaxHeight()
                .clip(RoundedCornerShape(16.dp))
                .selectable(
                    selected = isSelected,
                    role = Role.Tab,
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = onClick,
                ).padding(horizontal = 2.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Top,
    ) {
        Box(
            modifier =
                Modifier
                    .height(IconPillHeight)
                    .graphicsLayer {
                        scaleX = bounce.value
                        scaleY = bounce.value
                    },
            contentAlignment = Alignment.Center,
        ) {
            // The label below already names the tab; describing the icon too
            // made TalkBack announce every tab twice.
            if (item.selectedIcon === item.icon) {
                Icon(item.icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(NexoDimens.iconNavBar))
            } else {
                Icon(
                    imageVector = item.icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(NexoDimens.iconNavBar).graphicsLayer { alpha = 1f - filled },
                )
                Icon(
                    imageVector = item.selectedIcon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(NexoDimens.iconNavBar).graphicsLayer { alpha = filled },
                )
            }
        }

        Spacer(modifier = Modifier.height(3.dp))

        Text(
            text = stringResource(id = item.labelRes),
            autoSize = TextAutoSize.StepBased(minFontSize = LabelMinSize, maxFontSize = LabelMaxSize),
            color = labelTint,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private val BarHeight = 64.dp
private val BarSideMargin = 16.dp
private val BarBottomGap = 8.dp
private val IconPillHeight = 30.dp
private val IconPillMaxWidth = 52.dp
private val IconPillTop = 7.dp
private val LabelMaxSize = 11.sp
private val LabelMinSize = 9.sp
private const val PillAlpha = 0.16f
private const val PillStrokeAlpha = 0.24f
private const val BounceStart = 0.85f

private val previewDestinations =
    listOf(
        BottomNavItem(
            route = NexoDestination.Home.route,
            labelRes = R.string.nav_home,
            icon = NexoIcons.HomeOutline,
            selectedIcon = NexoIcons.Home,
        ),
        BottomNavItem(
            route = NexoDestination.Library.route,
            labelRes = R.string.nav_library,
            icon = NexoIcons.LibraryOutline,
            selectedIcon = NexoIcons.Library,
        ),
        BottomNavItem(
            route = NexoDestination.Discover.route,
            labelRes = R.string.nav_discover,
            icon = NexoIcons.DiscoverOutline,
            selectedIcon = NexoIcons.Discover,
        ),
        BottomNavItem(
            route = NexoDestination.Highlights.route,
            labelRes = R.string.nav_highlights,
            icon = NexoIcons.Highlights,
            selectedIcon = NexoIcons.HighlightsFilled,
        ),
        BottomNavItem(
            route = NexoDestination.Settings.route,
            labelRes = R.string.nav_settings,
            icon = NexoIcons.SettingsOutline,
            selectedIcon = NexoIcons.Settings,
        ),
    )

@Preview(showBackground = true, name = "Bottom nav — Dark")
@Composable
private fun NexoBottomNavBarDarkPreview() {
    NexoTheme(darkTheme = true) {
        NexoBottomNavBar(
            destinations = previewDestinations,
            currentRoute = NexoDestination.Home.route,
            onTabSelected = {},
        )
    }
}

@Preview(showBackground = true, name = "Bottom nav — Light")
@Composable
private fun NexoBottomNavBarLightPreview() {
    NexoTheme(darkTheme = false) {
        NexoBottomNavBar(
            destinations = previewDestinations,
            currentRoute = NexoDestination.Highlights.route,
            onTabSelected = {},
        )
    }
}
