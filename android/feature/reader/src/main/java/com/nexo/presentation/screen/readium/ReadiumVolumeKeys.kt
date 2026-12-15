@file:OptIn(ExperimentalReadiumApi::class)

package com.nexo.presentation.screen.readium

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nexo.domain.model.ReaderSettings
import kotlinx.coroutines.launch
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.ExperimentalReadiumApi

/** Scrolls the chapter by one viewport; answers whether it moved (false at either end). */
private const val SCROLL_ONE_SCREEN_JS =
    "(function(d){var e=document.scrollingElement;var b=e.scrollTop;" +
        "e.scrollTop=b+d*window.innerHeight;return e.scrollTop!==b;})"

enum class VolumeKeyAction {
    NONE,
    NEXT_PAGE,
    PREVIOUS_PAGE,
    SCROLL_DOWN,
    SCROLL_UP,
}

/**
 * What a key does in the reader. Volume keys turn pages only while the option
 * is on and the reader is in the foreground; every other case is [VolumeKeyAction.NONE]
 * and the key keeps its system meaning.
 */
internal fun volumeKeyAction(
    enabled: Boolean,
    readerInForeground: Boolean,
    paginated: Boolean,
    keyCode: Int,
): VolumeKeyAction {
    if (!enabled || !readerInForeground) return VolumeKeyAction.NONE
    return when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_DOWN -> if (paginated) VolumeKeyAction.NEXT_PAGE else VolumeKeyAction.SCROLL_DOWN
        KeyEvent.KEYCODE_VOLUME_UP -> if (paginated) VolumeKeyAction.PREVIOUS_PAGE else VolumeKeyAction.SCROLL_UP
        else -> VolumeKeyAction.NONE
    }
}

/**
 * Routes the activity's key events to the open reader. The reader registers
 * itself while it is on screen; with nothing registered every key passes through.
 */
object ReaderVolumeKeys {
    internal class Target(
        val enabled: () -> Boolean,
        val paginated: () -> Boolean,
        val inForeground: () -> Boolean,
        val perform: (VolumeKeyAction) -> Unit,
    )

    private var target: Target? = null

    /**
     * Handles [event] when it is a reader action. Down, repeat and up are all
     * consumed so the system volume panel never shows; only the first down acts.
     */
    fun handle(event: KeyEvent): Boolean {
        val current = target ?: return false
        val action = volumeKeyAction(current.enabled(), current.inForeground(), current.paginated(), event.keyCode)
        if (action == VolumeKeyAction.NONE) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) current.perform(action)
        return true
    }

    internal fun register(target: Target) {
        this.target = target
    }

    internal fun unregister(target: Target) {
        if (this.target === target) this.target = null
    }
}

/**
 * Generic volume-key paging hook shared by the EPUB and PDF readers.
 *
 * Registers with [ReaderVolumeKeys] while [active] is true, and routes
 * volume-down/up presses to [onAction] only while [enabled] is true and the
 * reader's lifecycle is at least [Lifecycle.State.RESUMED].
 */
@Composable
fun VolumeKeyPagingEffect(
    enabled: Boolean,
    paginated: Boolean,
    active: Boolean = true,
    onAction: (VolumeKeyAction) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentEnabled by rememberUpdatedState(enabled)
    val currentPaginated by rememberUpdatedState(paginated)
    val currentOnAction by rememberUpdatedState(onAction)

    DisposableEffect(active, lifecycle) {
        if (!active) return@DisposableEffect onDispose {}
        val target =
            ReaderVolumeKeys.Target(
                enabled = { currentEnabled },
                paginated = { currentPaginated },
                inForeground = { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
                perform = { action -> currentOnAction(action) },
            )
        ReaderVolumeKeys.register(target)
        onDispose { ReaderVolumeKeys.unregister(target) }
    }
}

/**
 * Lets the volume keys turn pages (paginated) or scroll one screen (scroll mode)
 * while [ReaderSettings.volumeKeysTurnPages] is on.
 *
 * @param onKeyTurn called on every key the reader acts on, so a key turn counts
 *   as the reader's own input (for the page-turn sound)
 */
@Composable
fun VolumeKeyPagingEffect(
    navigatorFragment: EpubNavigatorFragment?,
    settings: ReaderSettings,
    pageTurner: PageTurner?,
    onKeyTurn: () -> Unit,
) {
    val turner by rememberUpdatedState(pageTurner)
    val currentOnKeyTurn by rememberUpdatedState(onKeyTurn)
    val currentFrag by rememberUpdatedState(navigatorFragment)
    val scope = rememberCoroutineScope()

    VolumeKeyPagingEffect(
        enabled = settings.volumeKeysTurnPages,
        paginated = settings.isPaginated,
        active = navigatorFragment != null,
    ) { action ->
        val frag = currentFrag ?: return@VolumeKeyPagingEffect
        currentOnKeyTurn()
        when (action) {
            VolumeKeyAction.NEXT_PAGE -> turner?.turn(forward = true)
            VolumeKeyAction.PREVIOUS_PAGE -> turner?.turn(forward = false)
            VolumeKeyAction.SCROLL_DOWN -> scope.launch { scrollOneScreen(frag, down = true) }
            VolumeKeyAction.SCROLL_UP -> scope.launch { scrollOneScreen(frag, down = false) }
            VolumeKeyAction.NONE -> Unit
        }
    }
}

/** One screen down or up; at a chapter's end it moves on to the next or previous one. */
private suspend fun scrollOneScreen(
    frag: EpubNavigatorFragment,
    down: Boolean,
) {
    val moved =
        runCatching { frag.evaluateJavascript(SCROLL_ONE_SCREEN_JS + if (down) "(1)" else "(-1)") }
            .getOrNull()
            ?.trim() == "true"
    if (!moved) {
        runCatching { if (down) frag.goForward(false) else frag.goBackward(false) }
    }
}
