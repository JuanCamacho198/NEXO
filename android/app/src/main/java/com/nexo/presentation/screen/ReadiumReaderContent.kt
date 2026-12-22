@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.nexo.presentation.screen

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.nexo.debug.DebugLog
import com.nexo.domain.model.Highlight
import com.nexo.domain.model.ReaderSettings
import com.nexo.presentation.screen.readium.FragmentHostView
import com.nexo.presentation.screen.readium.VolumeKeyPagingEffect
import com.nexo.presentation.screen.readium.rememberDictionaryMarksBridge
import com.nexo.presentation.screen.readium.rememberFragmentHost
import com.nexo.presentation.screen.readium.rememberPageTurnSound
import com.nexo.presentation.screen.readium.rememberPageTurner
import com.nexo.presentation.screen.readium.rememberSelectionBridge
import com.nexo.presentation.screen.readium.rememberTapZonesBridge
import com.nexo.presentation.screen.readium.toEpubPreferences
import com.nexo.presentation.viewmodel.ReaderViewModel
import com.nexo.presentation.viewmodel.reader.extractFragmentText
import com.nexo.presentation.viewmodel.reader.htmlToPlainText
import com.nexo.presentation.viewmodel.reader.tts.ReadAloudManager
import com.nexo.ui.components.molecules.NoteLinkSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url

private const val TAG = "ReadiumReaderContent"

/**
 * Readium-powered EPUB reader content — thinned host.
 *
 * Delegates fragment lifecycle to [rememberFragmentHost] and selection/highlight
 * plumbing to [rememberSelectionBridge]. Keeps only 3 residual effects:
 * settings debounce, diagnostics, and navigation.
 */
@Composable
fun ReadiumReaderContent(
    publication: Publication,
    navigatorConfig: EpubNavigatorFactory.Configuration,
    highlights: List<Highlight>,
    readerSettings: ReaderSettings,
    viewModel: ReaderViewModel,
    initialLocator: Locator? = null,
    inspectHighlightsHtmlTrigger: SharedFlow<Unit> = MutableSharedFlow(),
    logWebViewTreeTrigger: SharedFlow<Unit> = MutableSharedFlow(),
    onShowChrome: (() -> Unit)? = null,
    onToggleChrome: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current as FragmentActivity
    val fragmentManager = remember { context.supportFragmentManager }
    val containerId = remember { View.generateViewId() }

    // A tapped in-book link waits here for the reader's choice (see NoteLinkSheet).
    var pendingLink by remember { mutableStateOf<PendingLink?>(null) }
    val linkScope = rememberCoroutineScope()
    val epubPreferences = remember(readerSettings) { readerSettings.toEpubPreferences() }
    var lastSubmittedSettings by remember(publication) { mutableStateOf(readerSettings) }

    val hostState =
        rememberFragmentHost(
            publication = publication,
            navigatorConfig = navigatorConfig,
            fragmentManager = fragmentManager,
            containerId = containerId,
            initialLocator = initialLocator,
            viewModel = viewModel,
            initialPreferences = epubPreferences,
            onInternalLink = { link, noteHtml ->
                val bookNote = noteHtml?.let(::htmlToPlainText)
                pendingLink = PendingLink(link = link, preview = bookNote, isLoading = bookNote == null)
                if (bookNote == null) {
                    // The book does not mark this as a note: read the text the
                    // link points at, so a plain [3] still shows its note.
                    linkScope.launch {
                        val text = withContext(Dispatchers.IO) { readLinkTargetText(publication, link) }
                        pendingLink = pendingLink?.takeIf { it.link == link }?.copy(preview = text, isLoading = false)
                    }
                }
            },
            onExternalLink = { url ->
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    .onFailure { Log.w(TAG, "No app to open external link", it) }
            },
        )

    rememberSelectionBridge(
        navigatorFragment = hostState.navigatorFragment.value,
        highlights = highlights,
        publication = publication,
        readingOrder = hostState.readingOrder,
        viewModel = viewModel,
        lastTouchAt = hostState.lastTouchAt,
    )

    val dictionaryMarks by viewModel.dictionaryMarks.collectAsState()
    rememberDictionaryMarksBridge(
        navigatorFragment = hostState.navigatorFragment.value,
        marks = dictionaryMarks,
    )

    // ── Read Aloud ephemeral active-sentence highlight ────────────
    // Uses a separate Readium decoration group so spoken highlights are strictly
    // transient and never written to the user's highlights database.
    val readAloudState by viewModel.readAloudUiState.collectAsState()
    LaunchedEffect(hostState.navigatorFragment.value, readAloudState.activeHighlightLocator) {
        val decorable = hostState.navigatorFragment.value as? DecorableNavigator ?: return@LaunchedEffect
        val locator = readAloudState.activeHighlightLocator
        val decorations =
            if (locator != null) {
                listOf(
                    Decoration(
                        id = "nexo-tts-active-sentence",
                        locator = locator,
                        style =
                            Decoration.Style.Highlight(
                                tint = ReadAloudManager.TTS_HIGHLIGHT_TINT,
                                isActive = false,
                            ),
                    ),
                )
            } else {
                emptyList()
            }
        runCatching {
            decorable.applyDecorations(decorations, ReadAloudManager.TTS_DECORATION_GROUP)
        }.onFailure { err ->
            Log.w(TAG, "Failed to apply Read Aloud active sentence decoration", err)
        }
    }

    // ── Tap zones (lateral navigation + center chrome toggle) ─────
    // Registered after the selection bridge so the DecorableNavigator
    // listener keeps first claim on taps. See ReadiumTapZones.
    val currentOnToggleChrome by rememberUpdatedState(onToggleChrome)
    val stableOnToggleChrome = remember { { currentOnToggleChrome?.invoke() ?: Unit } }
    val pageTurner = rememberPageTurner(hostState.navigatorFragment.value, readerSettings)
    rememberTapZonesBridge(
        navigatorFragment = hostState.navigatorFragment.value,
        onToggleChrome = stableOnToggleChrome,
        turnPage = pageTurner?.let { it::turn },
    )
    var lastKeyTurnAt by remember { mutableLongStateOf(0L) }
    VolumeKeyPagingEffect(
        navigatorFragment = hostState.navigatorFragment.value,
        settings = readerSettings,
        pageTurner = pageTurner,
        onKeyTurn = { lastKeyTurnAt = SystemClock.uptimeMillis() },
    )
    rememberPageTurnSound(
        navigatorFragment = hostState.navigatorFragment.value,
        settings = readerSettings,
        lastInputAt = { maxOf(hostState.lastTouchAt.value, lastKeyTurnAt) },
    )

    // ── Settings sync (readerSettings → EpubPreferences) ──────────
    // Initial settings are already supplied to createFragmentFactory via
    // initialPreferences; skip submitPreferences until settings actually change.
    LaunchedEffect(readerSettings, hostState.navigatorFragment.value) {
        val frag = hostState.navigatorFragment.value ?: return@LaunchedEffect
        if (readerSettings == lastSubmittedSettings) return@LaunchedEffect
        delay(300)
        try {
            frag.submitPreferences(epubPreferences)
            lastSubmittedSettings = readerSettings
        } catch (e: Exception) {
            Log.w(TAG, "Failed to submit Readium reader preferences", e)
        }
    }

    // ── Diagnostics: inspect HTML + log WebView tree ──────────────
    LaunchedEffect(hostState.navigatorFragment.value) {
        val frag = hostState.navigatorFragment.value
        // Collect both diagnostic triggers in one effect to keep residual count =3
        launch {
            inspectHighlightsHtmlTrigger.collect {
                val currentFrag = hostState.navigatorFragment.value
                if (currentFrag == null) {
                    DebugLog.warn("InspectHL", "No navigator fragment available")
                    return@collect
                }
                val js =
                    """
                    (function(){
                        var results = [];
                        var spans = document.querySelectorAll('span, a, mark');
                        for (var i = 0; i < spans.length; i++) {
                            var el = spans[i];
                            var style = window.getComputedStyle(el);
                            var bg = style.backgroundColor;
                            if (bg && bg !== 'rgba(0, 0, 0, 0)' && bg !== 'transparent') {
                                var attrs = {};
                                for (var j = 0; j < el.attributes.length; j++) {
                                    var a = el.attributes[j];
                                    attrs[a.name] = a.value;
                                }
                                results.push({tag: el.tagName, bg: bg, attrs: attrs, textLen: el.textContent.length});
                            }
                        }
                        return JSON.stringify(results);
                    })()
                    """.trimIndent()
                try {
                    val result = currentFrag.evaluateJavascript(js)
                    if (result.isNullOrBlank()) {
                        DebugLog.info("InspectHL", "Found 0 highlighted elements (empty result)")
                        return@collect
                    }
                    val trimmed =
                        result
                            .trim()
                            .removeSurrounding("\"")
                            .replace("\\\"", "\"")
                            .replace("\\n", "\n")
                    val arr = JSONArray(trimmed)
                    val count = arr.length()
                    DebugLog.info("InspectHL", "Found $count highlighted elements")
                    for (i in 0 until count) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val tag = obj.optString("tag")
                        val bg = obj.optString("bg")
                        // `textLen` only: the JS dump deliberately does not
                        // return the highlighted passage, so no book content
                        // reaches DebugLog (and therefore Sentry).
                        val textLen = obj.optInt("textLen", 0)
                        val attrs = obj.optJSONObject("attrs")
                        val attrsStr = attrs?.toString() ?: "{}"
                        DebugLog.info("InspectHL", "tag=$tag, bg=$bg, attrs=$attrsStr, textLen=$textLen")
                    }
                } catch (t: Throwable) {
                    DebugLog.error("InspectHL", "Failed: ${t::class.simpleName}: ${t.message}")
                }
            }
        }
        launch {
            logWebViewTreeTrigger.collect {
                val currentFrag = hostState.navigatorFragment.value
                val rootView = currentFrag?.view
                if (rootView == null) {
                    DebugLog.warn("WebViewTree", "No fragment view available")
                    return@collect
                }
                val webView = rootView.findWebView()
                if (webView == null) {
                    DebugLog.warn("WebViewTree", "No WebView found in fragment hierarchy")
                    return@collect
                }
                val sb = StringBuilder()

                fun dumpView(
                    v: View,
                    depth: Int,
                ) {
                    sb
                        .append("  ".repeat(depth))
                        .append(v::class.java.simpleName)
                        .append(" id=")
                        .append(v.id)
                        .append(" visible=")
                        .append(v.visibility)
                        .append(" clickable=")
                        .append(v.isClickable)
                        .append('\n')
                    if (v is android.view.ViewGroup) {
                        for (i in 0 until v.childCount) {
                            val child = v.getChildAt(i) ?: continue
                            dumpView(child, depth + 1)
                        }
                    }
                }
                dumpView(webView, 0)
                val full = sb.toString()
                val lines = full.lines()
                DebugLog.info("WebViewTree", "Dumped ${lines.size} lines from WebView root")
                val chunkSize = 30
                if (lines.size <= chunkSize) {
                    DebugLog.info("WebViewTree", full.trimEnd())
                } else {
                    var chunkIndex = 0
                    var i = 0
                    while (i < lines.size) {
                        val end = (i + chunkSize).coerceAtMost(lines.size)
                        val chunk = lines.subList(i, end).joinToString("\n")
                        DebugLog.info("WebViewTree", "[chunk $chunkIndex]\n$chunk")
                        chunkIndex++
                        i = end
                    }
                }
            }
        }
    }

    // ── Navigation: navigateToLocator + clearSelection ────────────
    LaunchedEffect(hostState.navigatorFragment.value) {
        val frag = hostState.navigatorFragment.value ?: return@LaunchedEffect
        launch {
            viewModel.navigateToLocator.collect { locator ->
                try {
                    frag.go(locator, animated = false)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to navigate Readium navigator to locator", e)
                }
            }
        }
        launch {
            viewModel.clearSelectionEvent.collect {
                try {
                    frag.evaluateJavascript(
                        "(function(){var s=window.getSelection();if(s)s.removeAllRanges();})()",
                    )
                    Log.d("SelectionDebug", "WebView selection cleared via JS")
                } catch (e: Throwable) {
                    Log.e("SelectionDebug", "Failed to clear WebView selection", e)
                }
            }
        }
    }

    val currentOnShowChrome by rememberUpdatedState(onShowChrome)
    val stableOnShowChrome = remember { { currentOnShowChrome?.invoke() ?: Unit } }

    pendingLink?.let { pending ->
        NoteLinkSheet(
            preview = pending.preview,
            isLoading = pending.isLoading,
            onGo = {
                pendingLink = null
                val frag = hostState.navigatorFragment.value ?: return@NoteLinkSheet
                viewModel.lifecycleHolder.markReturnPoint()
                linkScope.launch {
                    runCatching { frag.go(pending.link, animated = false) }
                        .onFailure { Log.w(TAG, "Failed to follow in-book link", it) }
                }
                // Show the footer so "Back to where you were" is in reach.
                currentOnShowChrome?.invoke()
            },
            onDismiss = { pendingLink = null },
        )
    }

    // The engine has no vertical margin, so it is space around the reading view,
    // painted with the page colour so it reads as part of the page.
    Box(modifier = modifier.background(pageBackground(readerSettings))) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(
                        vertical =
                            readerSettings.layoutPrefs.verticalMargin
                                .coerceAtLeast(0)
                                .dp,
                    ),
        ) {
            hostState.FragmentHostView(viewModel = viewModel, modifier = Modifier.fillMaxSize())
        }
        if (currentOnShowChrome != null) {
            ChromeEdgeTapZones(onShowChrome = stableOnShowChrome)
        }
    }
}

private fun pageBackground(settings: ReaderSettings): Color =
    runCatching {
        val clean = settings.theme.bgHex.removePrefix("#")
        Color((if (clean.length == 6) "FF$clean" else clean).toLong(16))
    }.getOrDefault(Color.Transparent)

// Private extension to find WebView — keeps import local without exposing internals
private fun View.findWebView(): android.webkit.WebView? {
    if (this is android.webkit.WebView) return this
    if (this is android.view.ViewGroup) {
        for (i in 0 until childCount) {
            getChildAt(i)?.findWebView()?.let { return it }
        }
    }
    return null
}

/** An in-book link the reader tapped, with its note text once known. */
private data class PendingLink(
    val link: Link,
    val preview: String?,
    val isLoading: Boolean,
)

/**
 * Text of the element [link]'s fragment points at (a note body), read from the
 * linked resource. Null for a link without a fragment, or when nothing readable
 * is there.
 */
private suspend fun readLinkTargetText(
    publication: Publication,
    link: Link,
): String? =
    runCatching {
        val href = link.href.toString()
        val fragment = href.substringAfter('#', "").takeIf { it.isNotBlank() } ?: return@runCatching null
        val url = Url(href.substringBefore('#')) ?: return@runCatching null
        val resourceLink = publication.linkWithHref(url) ?: return@runCatching null
        val html =
            publication
                .get(resourceLink)
                ?.read()
                ?.getOrNull()
                ?.decodeToString() ?: return@runCatching null
        extractFragmentText(html, fragment)
    }.getOrNull()
