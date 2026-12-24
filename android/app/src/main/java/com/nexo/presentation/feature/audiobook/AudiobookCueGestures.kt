package com.nexo.presentation.feature.audiobook

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

private enum class CuePressOutcome { TAP, LONG_PRESS, ABORT }

/**
 * Tap-to-seek and long-press/drag word selection on one transcript cue.
 *
 * A short tap calls [onTap] (seek). Holding for the platform long-press timeout
 * selects the word under the finger and keeps extending it by whole words until
 * release. Movement before the timeout is left unconsumed so the surrounding
 * scrollable still receives vertical drags.
 */

/**
 * Fires once per pointer gesture as soon as the finger moves beyond touch slop,
 * without consuming the event so the wrapped scrollable still drags normally.
 */
internal fun Modifier.detectUserScrollDrag(onUserScroll: () -> Unit): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val touchSlop = viewConfiguration.touchSlop
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                val dx = abs(change.position.x - down.position.x)
                val dy = abs(change.position.y - down.position.y)
                if (dx > touchSlop || dy > touchSlop) {
                    onUserScroll()
                    break
                }
            }
        }
    }

internal fun Modifier.cueSelectionGestures(
    key: Any?,
    layoutProvider: () -> TextLayoutResult?,
    onTap: () -> Unit,
    onSelectWord: (start: Int, end: Int) -> Unit,
    onExtendSelection: (anchorStart: Int, anchorEnd: Int, start: Int, end: Int) -> Unit,
): Modifier =
    pointerInput(key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val outcome =
                withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    val touchSlop = viewConfiguration.touchSlop
                    while (true) {
                        val event = awaitPointerEvent()
                        val change =
                            event.changes.firstOrNull { it.id == down.id }
                                ?: return@withTimeoutOrNull CuePressOutcome.ABORT
                        if (!change.pressed) return@withTimeoutOrNull CuePressOutcome.TAP
                        if (change.isConsumed) return@withTimeoutOrNull CuePressOutcome.ABORT
                        val movedX = abs(change.position.x - down.position.x)
                        val movedY = abs(change.position.y - down.position.y)
                        if (movedX > touchSlop || movedY > touchSlop) {
                            return@withTimeoutOrNull CuePressOutcome.ABORT
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    CuePressOutcome.ABORT
                } ?: CuePressOutcome.LONG_PRESS

            when (outcome) {
                CuePressOutcome.TAP -> onTap()
                CuePressOutcome.ABORT -> Unit
                CuePressOutcome.LONG_PRESS -> {
                    val layout = layoutProvider() ?: return@awaitEachGesture
                    val anchorOffset = layout.getOffsetForPosition(down.position)
                    val anchorWord = layout.getWordBoundary(anchorOffset)
                    onSelectWord(anchorWord.start, anchorWord.end)
                    var lastStart = anchorWord.start
                    var lastEnd = anchorWord.end
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val offset = layout.getOffsetForPosition(change.position)
                        val word = layout.getWordBoundary(offset)
                        val extendBackwards = offset < anchorWord.start
                        val start = if (extendBackwards) word.start else anchorWord.start
                        val end = if (extendBackwards) anchorWord.end else word.end
                        if (start != lastStart || end != lastEnd) {
                            lastStart = start
                            lastEnd = end
                            onExtendSelection(anchorWord.start, anchorWord.end, start, end)
                        }
                        change.consume()
                    }
                }
            }
        }
    }
