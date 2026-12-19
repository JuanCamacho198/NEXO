package com.nexo.presentation.navigation

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalContext
import kotlin.math.abs

/**
 * Decides when the floating bottom bar slides away. Only vertical scroll that a child
 * actually consumed counts, so short content never hides the bar.
 */
class BottomBarScrollState(
    private val hideThresholdPx: Float,
    private val showThresholdPx: Float,
) {
    private var scrolledAway by mutableStateOf(false)
    private var visibilityForced by mutableStateOf(false)
    private var accumulatedPx = 0f
    private var route: String? = null

    val isHidden: Boolean get() = scrolledAway && !visibilityForced

    /** [consumedY] follows the nested-scroll sign: negative while the content moves up (reading down). */
    fun onConsumedScroll(consumedY: Float) {
        if (consumedY == 0f) return
        if (accumulatedPx != 0f && (accumulatedPx < 0f) != (consumedY < 0f)) accumulatedPx = 0f
        accumulatedPx += consumedY
        if (accumulatedPx <= -hideThresholdPx) {
            scrolledAway = true
        } else if (accumulatedPx >= showThresholdPx) {
            scrolledAway = false
        }
    }

    fun onUnconsumedPullDown() {
        accumulatedPx = 0f
        scrolledAway = false
    }

    fun setForcedVisible(forced: Boolean) {
        visibilityForced = forced
        if (forced) reset()
    }

    fun onRouteChanged(newRoute: String?) {
        if (newRoute == route) return
        route = newRoute
        reset()
    }

    private fun reset() {
        accumulatedPx = 0f
        scrolledAway = false
    }

    val connection: NestedScrollConnection =
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (abs(consumed.y) > 0f) {
                    onConsumedScroll(consumed.y)
                } else if (available.y > 0f && source == NestedScrollSource.UserInput) {
                    onUnconsumedPullDown()
                }
                return Offset.Zero
            }
        }
}

@Composable
fun rememberBottomBarHideProgress(state: BottomBarScrollState): () -> Float {
    val progress = remember { Animatable(0f) }
    val hidden = state.isHidden
    LaunchedEffect(hidden) { progress.animateTo(if (hidden) 1f else 0f, tween(HIDE_ANIMATION_MS)) }
    return { progress.value }
}

@Composable
fun rememberTouchExplorationEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager }
    var enabled by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

private const val HIDE_ANIMATION_MS = 220
