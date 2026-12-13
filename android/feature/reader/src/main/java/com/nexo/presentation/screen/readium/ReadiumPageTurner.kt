@file:OptIn(ExperimentalReadiumApi::class)

package com.nexo.presentation.screen.readium

import android.animation.ValueAnimator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.nexo.domain.model.PageTurnAnimation
import com.nexo.domain.model.ReaderSettings
import com.nexo.domain.model.ScrollMode
import org.readium.r2.navigator.OverflowableNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

/** Each half of the fade: out to the page colour, then back in on the new page. */
private const val FADE_HALF_MS = 90L

/** Lets the engine paint the new page before it fades back in. */
private const val FADE_SETTLE_MS = 40L

internal val ReaderSettings.isPaginated: Boolean
    get() = !(scrollMode == ScrollMode.VERTICAL || verticalScroll)

/**
 * The animation a page turn actually gets: the chosen one, except in scroll
 * mode (there is no page to turn) and when the system's "Remove animations"
 * is on (animator duration scale 0), which always wins.
 */
internal fun effectivePageTurnAnimation(
    selected: PageTurnAnimation,
    paginated: Boolean,
    animatorsEnabled: Boolean,
): PageTurnAnimation = if (paginated && animatorsEnabled) selected else PageTurnAnimation.NONE

/**
 * Turns pages with the reader's chosen animation, for every turn the app
 * initiates (edge taps). Readium slides natively (`animated = true`); the fade is
 * drawn here by dimming the navigator's view around an instant turn.
 */
class PageTurner internal constructor(
    private val navigator: OverflowableNavigator,
    private val animation: () -> PageTurnAnimation,
) {
    private var fading = false

    fun turn(forward: Boolean): Boolean =
        when (animation()) {
            PageTurnAnimation.NONE -> go(forward, animated = false)
            PageTurnAnimation.SLIDE -> go(forward, animated = true)
            PageTurnAnimation.FADE -> fade(forward)
        }

    private fun go(
        forward: Boolean,
        animated: Boolean,
    ): Boolean =
        runCatching {
            if (forward) navigator.goForward(animated) else navigator.goBackward(animated)
        }.getOrDefault(false)

    private fun fade(forward: Boolean): Boolean {
        // A turn while a fade is running happens at once rather than queueing.
        if (fading) return go(forward, animated = false)
        val view = runCatching { navigator.publicationView }.getOrNull() ?: return go(forward, animated = false)
        fading = true
        view
            .animate()
            .setStartDelay(0)
            .alpha(0f)
            .setDuration(FADE_HALF_MS)
            .withEndAction {
                go(forward, animated = false)
                view
                    .animate()
                    .setStartDelay(FADE_SETTLE_MS)
                    .alpha(1f)
                    .setDuration(FADE_HALF_MS)
                    .withEndAction { fading = false }
                    .start()
            }.start()
        return true
    }
}

/**
 * Hands every turn to [turn] instead of the navigator, so Readium's own tap
 * adapter turns pages with the reader's animation.
 */
internal class TurnRoutingNavigator(
    delegate: OverflowableNavigator,
    private val turn: (forward: Boolean) -> Boolean,
) : OverflowableNavigator by delegate {
    override fun goForward(animated: Boolean): Boolean = turn(true)

    override fun goBackward(animated: Boolean): Boolean = turn(false)
}

/** The reader's [PageTurner] for [navigatorFragment], or null while it loads. */
@Composable
fun rememberPageTurner(
    navigatorFragment: EpubNavigatorFragment?,
    settings: ReaderSettings,
): PageTurner? {
    val selected by rememberUpdatedState(settings.pageTurnAnimation)
    val paginated by rememberUpdatedState(settings.isPaginated)
    return remember(navigatorFragment) {
        (navigatorFragment as? OverflowableNavigator)?.let { navigator ->
            PageTurner(navigator) {
                effectivePageTurnAnimation(selected, paginated, ValueAnimator.areAnimatorsEnabled())
            }
        }
    }
}
