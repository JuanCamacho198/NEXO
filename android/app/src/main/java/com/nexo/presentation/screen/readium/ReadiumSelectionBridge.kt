package com.nexo.presentation.screen.readium

import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.nexo.debug.DebugDual
import com.nexo.debug.DebugLog
import com.nexo.debug.DebugStateHolder
import com.nexo.domain.model.Highlight
import com.nexo.presentation.viewmodel.ReaderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.SelectableNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication

internal const val DECORATION_GROUP = "com.nexo.highlights"

private const val POLL_MS = 300L

/**
 * How long after the last touch on the page the bridge keeps asking for a
 * selection. A long-press selects about half a second after the finger lands,
 * so two seconds covers it with room; once a selection exists polling continues
 * until it clears, which also covers handle drags (the handles are separate
 * windows whose touches never reach the page).
 */
private const val SELECTION_WATCH_MS = 2_000L
private const val TAP_PROBE_MS = 80L
private const val ACTION_MODE_RETRIES = 20
private const val ACTION_MODE_DELAY_MS = 50L

/**
 * Remembers the selection bridge — owns polling, decoration listener with 80ms tap probe,
 * ActionMode suppression watcher, and decoration retry/sync.
 *
 * @param navigatorFragment current Readium fragment (nullable while loading)
 * @param highlights current highlights from Room/ViewModel
 * @param publication current publication for readingOrder fallback
 * @param readingOrder reading order from host (single source; do not recompute)
 * @param viewModel ViewModel to forward selection/highlight events
 * @param lastTouchAt uptime of the last pointer event on the reading view; polling
 *   only runs around touches, so an idle book does not wake the WebView
 */
@Composable
fun rememberSelectionBridge(
    navigatorFragment: EpubNavigatorFragment?,
    highlights: List<Highlight>,
    publication: Publication,
    readingOrder: List<Link>,
    viewModel: ReaderViewModel,
    lastTouchAt: StateFlow<Long>,
) {
    val tapProbeScope = rememberCoroutineScope()
    val latestHighlights by rememberUpdatedState(highlights)

    // ── currentSelection (poll + diff + debug) → ViewModel ──────
    LaunchedEffect(navigatorFragment) {
        val frag = navigatorFragment ?: return@LaunchedEffect
        Log.d("SelectionDebug", "navigatorFragment acquired, casting to SelectableNavigator...")
        val selectable = frag as? SelectableNavigator
        if (selectable == null) {
            Log.e("SelectionDebug", "CAST FAILED: EpubNavigatorFragment is NOT a SelectableNavigator")
            DebugLog.error("Readium", "CAST FAILED: EpubNavigatorFragment is NOT a SelectableNavigator")
            return@LaunchedEffect
        }
        Log.d("SelectionDebug", "CAST OK: SelectableNavigator=${selectable.hashCode()}")
        DebugLog.info("Readium", "SelectableNavigator acquired (hash=${selectable.hashCode()})")
        var lastSelection = false
        var lastSelectionKey: Pair<org.readium.r2.shared.publication.Locator, RectF>? = null
        while (isActive) {
            if (!lastSelection) {
                // A selection only starts from a touch on the page. Polling an idle
                // book every 300 ms cost a renderer round-trip and ~7 log lines a
                // second (measured on the emulator) to learn nothing.
                lastTouchAt.first { SystemClock.uptimeMillis() - it < SELECTION_WATCH_MS }
            }
            delay(POLL_MS)
            val sel: org.readium.r2.navigator.Selection? =
                try {
                    selectable.currentSelection()
                } catch (e: Throwable) {
                    Log.e("SelectionDebug", "currentSelection() THREW: ${e::class.simpleName}: ${e.message}", e)
                    DebugLog.error("Readium", "currentSelection() threw: ${e::class.simpleName}: ${e.message}")
                    null
                }
            if (sel != null) {
                val selRect = sel.rect
                if (selRect == null) {
                    Log.w("SelectionDebug", "sel.rect is null — skipping")
                    if (lastSelection) {
                        Log.d("SelectionDebug", "Clearing previous selection (rect was null)")
                        viewModel.interactionHolder.onSelectionCleared()
                    }
                    lastSelection = false
                    lastSelectionKey = null
                    continue
                }
                val selectionKey = Pair(sel.locator, RectF(selRect))
                if (lastSelection && selectionKey == lastSelectionKey) {
                    continue
                }
                lastSelectionKey = selectionKey
                Log.d(
                    "SelectionDebug",
                    "sel.rect=$selRect, sel.locator.locations.totalProgression=${sel.locator.locations.totalProgression}",
                )
                val rawText: String =
                    try {
                        val jsResult =
                            frag
                                .evaluateJavascript(
                                    "(function(){var s=window.getSelection();return s?s.toString():'';})()",
                                )?.let(::decodeJsStringResult)
                        Log.d("SelectionDebug", "evaluateJavascript result: len=${jsResult?.length ?: 0}")
                        if (jsResult.isNullOrBlank()) {
                            val fallback = sel.locator.text?.let { "${it.before ?: ""}${it.after ?: ""}" } ?: ""
                            Log.d("SelectionDebug", "JS result empty, using locator.text fallback: len=${fallback.length}")
                            fallback
                        } else {
                            jsResult
                        }
                    } catch (e: Throwable) {
                        Log.e("SelectionDebug", "evaluateJavascript THREW: ${e::class.simpleName}: ${e.message}", e)
                        val fallback = sel.locator.text?.let { "${it.before ?: ""}${it.after ?: ""}" } ?: ""
                        Log.d("SelectionDebug", "Using locator.text fallback after exception: len=${fallback.length}")
                        fallback
                    }
                val text: String = normalizeSelectedText(rawText)
                if (text != rawText) {
                    Log.d("SelectionDebug", "Normalized selection text: len=${rawText.length} -> ${text.length}")
                }
                val usableRect = resolveSelectionRect(frag, selRect)
                Log.d("SelectionDebug", "Resolved rect=$usableRect (readium rect=$selRect)")
                Log.d("SelectionDebug", "Calling interactionHolder.onReadiumSelection(len=${text.length}, rect=$usableRect)")
                try {
                    viewModel.interactionHolder.onReadiumSelection(
                        locator = sel.locator,
                        rect = usableRect,
                        text = text,
                        existingHighlights = latestHighlights,
                    )
                    Log.d("SelectionDebug", "interactionHolder.onReadiumSelection OK")
                } catch (e: Throwable) {
                    Log.e("SelectionDebug", "interactionHolder.onReadiumSelection THREW: ${e::class.simpleName}: ${e.message}", e)
                }
                lastSelection = true
            } else {
                if (lastSelection) {
                    Log.d("SelectionDebug", "Selection cleared (user tapped away)")
                    viewModel.interactionHolder.onSelectionCleared()
                }
                lastSelection = false
                lastSelectionKey = null
            }
        }
    }

    // ── Highlight tap → custom menu (DecorableNavigator.Listener) ─
    DisposableEffect(navigatorFragment) {
        val frag = navigatorFragment
        val decorable = frag as? DecorableNavigator
        val selectable = frag as? SelectableNavigator
        val listener =
            if (decorable != null) {
                object : DecorableNavigator.Listener {
                    override fun onDecorationActivated(event: DecorableNavigator.OnActivatedEvent): Boolean {
                        val rectString = event.rect?.toString() ?: "null"
                        DebugLog.info(
                            "Readium",
                            "onDecorationActivated: group=${event.group}, id=${event.decoration.id}, rect=$rectString",
                        )
                        DebugStateHolder.recordDecorationEvent(
                            event.decoration.id,
                            event.group,
                            event.rect,
                        )
                        if (event.group != DECORATION_GROUP) {
                            DebugLog.warn("Readium", "Decoration group mismatch (got ${event.group})")
                            return false
                        }
                        val reported: RectF = event.rect ?: return false
                        val pageInset = frag.view?.let(ReadiumOverlaySpace::findWebView)?.let(ReadiumOverlaySpace::pageInsetTop) ?: 0
                        val rect = ReadiumOverlaySpace.decorationRect(reported, pageInset)
                        val highlight = latestHighlights.firstOrNull { it.id == event.decoration.id }
                        if (highlight == null) {
                            val knownIds = latestHighlights.map { it.id }
                            DebugLog.warn(
                                "Readium",
                                "onDecorationActivated: no highlight found for id=${event.decoration.id} — known IDs: $knownIds",
                            )
                            return false
                        }
                        DebugStateHolder.recordHighlightActivation(event.decoration.id, rectString)
                        if (selectable != null) {
                            tapProbeScope.launch {
                                try {
                                    delay(TAP_PROBE_MS)
                                    val currentSel =
                                        try {
                                            selectable.currentSelection()
                                        } catch (_: Throwable) {
                                            null
                                        }
                                    if (currentSel != null) {
                                        DebugLog.info(
                                            "Readium",
                                            "onDecorationActivated SKIPPED: user is creating a new selection (id=${event.decoration.id})",
                                        )
                                        return@launch
                                    }
                                } catch (_: Throwable) {
                                    // Probe failed — fall through and treat as a tap
                                }
                                viewModel.interactionHolder.onHighlightTapped(highlight, rect)
                            }
                            return true
                        }
                        viewModel.interactionHolder.onHighlightTapped(highlight, rect)
                        return true
                    }
                }
            } else {
                null
            }

        if (decorable != null && listener != null) {
            decorable.addDecorationListener(DECORATION_GROUP, listener)
            DebugStateHolder.setHighlightListenerRegistered(true)
            DebugStateHolder.setListenerRegistered(true)
            DebugLog.info("Readium", "Decoration listener registered for group=$DECORATION_GROUP")
        } else {
            DebugStateHolder.setHighlightListenerRegistered(false)
            DebugStateHolder.setListenerRegistered(false)
        }
        onDispose {
            if (decorable != null && listener != null) {
                decorable.removeDecorationListener(listener)
                DebugStateHolder.setHighlightListenerRegistered(false)
                DebugStateHolder.setListenerRegistered(false)
                DebugLog.info("Readium", "Decoration listener removed")
            }
        }
    }

    // ── Suppress native ActionMode on the WebView ─────────────────
    LaunchedEffect(navigatorFragment) {
        val frag = navigatorFragment ?: return@LaunchedEffect
        repeat(ACTION_MODE_RETRIES) {
            val view = frag.view
            if (view != null) {
                installActionModeCallback(view)
                DebugStateHolder.setActionModeInstalled(true)
                return@LaunchedEffect
            }
            delay(ACTION_MODE_DELAY_MS)
        }
        Log.d("ReadiumReaderContent", "WebView not ready for action-mode suppression")
        DebugLog.warn("Readium", "WebView not ready for action-mode suppression after 1s")
    }

    // ── Decoration sync (highlights → decorations) ────────────────
    LaunchedEffect(highlights, navigatorFragment, publication) {
        val frag = navigatorFragment ?: return@LaunchedEffect
        val decorable = frag as? DecorableNavigator ?: return@LaunchedEffect
        if (highlights.isEmpty()) {
            DebugLog.info("Readium", "Decoration sync: clearing decorations (highlights empty)")
            decorable.applyDecorations(emptyList(), DECORATION_GROUP)
            DebugDual.logHighlightApplied(0)
            DebugStateHolder.recordApplied(0)
            return@LaunchedEffect
        }
        val decorations =
            withContext(Dispatchers.Default) {
                highlightsToDecorations(highlights, readingOrder, publication)
            }
        DebugLog.info("Readium", "Decoration sync: pushing ${decorations.size} decorations")
        DebugDual.d(
            DebugDual.TAG_SYNC,
            "Decoration sync: pushing ${decorations.size} decorations via ${if (readingOrder.isNotEmpty()) "readingOrder(${readingOrder.size})" else "no-order"}",
        )
        decorable.applyDecorations(decorations, DECORATION_GROUP)
        DebugDual.logHighlightApplied(decorations.size)
        DebugStateHolder.recordApplied(decorations.size)
    }
}

/**
 * Returns a selection rect NEXO can trust, preferring the value Readium itself
 * starts from over the one it corrupts on the way out.
 *
 * Readium 3.2.0's `EpubNavigatorFragment.adjustedToViewport()` adds the WebView
 * container's `paddingTop` to the selection rect's `top` ONLY, which inverts the
 * rect and stretches it by that padding. See [ReadiumSelectionRectRepair] for
 * the full trace and the measured numbers.
 *
 * The raw rect is read from the same page call Readium uses, so it is unpadded
 * and symmetric. When it is unavailable (interface not ready, no selection, any
 * parse failure) the delivered value is repaired instead, so the worst case is
 * never worse than a locally-corrected rect.
 */
private suspend fun resolveSelectionRect(
    frag: EpubNavigatorFragment,
    readiumRect: RectF,
): RectF {
    val raw =
        try {
            ReadiumSelectionRectRepair.parseRawRect(
                frag.evaluateJavascript(ReadiumSelectionRectRepair.selectionRectJs),
            )
        } catch (e: Throwable) {
            Log.d("SelectionDebug", "raw rect JS failed: ${e::class.simpleName}: ${e.message}")
            null
        }
    if (raw != null && raw.isSortedFinite()) return raw

    val repaired = ReadiumSelectionRectRepair.repairTopOnlyPadding(readiumRect, LINE_HEIGHT_FALLBACK_PX)
    if (repaired != readiumRect) {
        Log.d("SelectionDebug", "Repaired Readium rect $readiumRect -> $repaired")
    }
    return repaired
}

/**
 * A text line is a small fraction of a device-pixel viewport at any supported
 * font size; this is the tolerance the repair uses to recognise a rect that
 * carries Readium's padding defect rather than genuine multi-line extent.
 */
private const val LINE_HEIGHT_FALLBACK_PX = 96f

private fun RectF.isSortedFinite(): Boolean = left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() && bottom > top
