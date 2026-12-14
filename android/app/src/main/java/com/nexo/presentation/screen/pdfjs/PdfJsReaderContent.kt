package com.nexo.presentation.screen.pdfjs

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.util.Log
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.nexo.debug.DebugLog
import com.nexo.domain.model.PdfFit
import com.nexo.domain.model.PdfViewSettings
import com.nexo.domain.model.ReaderTheme
import com.nexo.domain.model.ScrollMode
import com.nexo.presentation.screen.readium.VolumeKeyAction
import com.nexo.presentation.screen.readium.VolumeKeyPagingEffect
import com.nexo.presentation.viewmodel.DictionaryMarks
import com.nexo.presentation.viewmodel.ReaderViewModel
import com.nexo.presentation.viewmodel.reader.ReaderSelectionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.SequenceInputStream
import kotlin.coroutines.resume
import kotlin.math.hypot

object PdfJsSpike {
    /** Master switch for the PDF.js reader. Release builds honour it too. */
    const val ENABLED = true

    /**
     * Field rollback, not a second feature flag.
     *
     * Set this to `true` and ship: `ReaderScreenContentHost` stops entering the PDF.js
     * branch and every PDF opens through `ReadiumPdfReaderContent` again, which is kept
     * compiled for exactly this purpose. Nothing else has to change and no commit has to
     * be reverted, so a rollback is one boolean plus a release build.
     */
    const val ROLLBACK_TO_READIUM = false

    /** What the reader branch actually asks: PDF.js owns PDFs unless rolled back. */
    const val ACTIVE = ENABLED && !ROLLBACK_TO_READIUM
}

private const val TAG = "PdfJs"
private const val ASSET_HOST = "appassets.androidplatform.net"
private const val ORIGIN = "https://" + ASSET_HOST

/** Status the loader reports when the wrapped response carries none. */
private const val HTTP_OK = 200

/** Status returned for a book file that cannot be opened. */
private const val HTTP_NOT_FOUND = 404

/** Long enough to merge a typing burst, short enough that the paint follows the word. */
private const val SEARCH_QUERY_DEBOUNCE_MS = 300L
private const val WORKER_URL_PARSE_POLYFILL =
    "if(typeof URL.parse!==\"function\"){URL.parse=(u,b)=>{try{return new URL(u,b)}catch{return null}}};\n"

/**
 * Delivered as a response header, because `WebViewAssetLoader` sets none and a `<meta>`
 * tag cannot be scoped per response: the same policy rides every asset the loader serves,
 * so the document, the module graph, the worker and the WASM all inherit it.
 *
 * - `script-src 'self'` — `viewer.html` only ever names external scripts; no inline handler
 *   exists, so nothing was relaxed here. `'wasm-unsafe-eval'` is what Chrome requires for
 *   `WebAssembly.instantiate`, which is how the JBIG2/JPEG2000/QCMS/QuickJS decoders load.
 * - `style-src 'self' 'unsafe-inline'` — the one relaxation, and it is styles only: the
 *   viewer's layout CSS is inline in `viewer.html` and PDF.js writes `element.style.*` /
 *   `style="…"` while positioning pages. No script can be injected through it.
 * - `worker-src 'self' blob:` — the PDF worker is a same-origin module; the `blob:` entry is
 *   kept because PDF.js falls back to a blob wrapper when the module worker fails to start.
 * - `connect-src 'self'` — CMaps, standard fonts and WASM are fetched from the asset origin.
 * - `default-src 'none'` with explicit `object-src`/`base-uri`/`form-action`/`frame-ancestors`
 *   means anything the viewer does not need (frames, plugins, form posts, remote origins) is
 *   refused by default rather than by omission.
 */
internal const val CONTENT_SECURITY_POLICY =
    "default-src 'none'; " +
        "script-src 'self' 'wasm-unsafe-eval'; " +
        "worker-src 'self' blob:; " +
        "style-src 'self' 'unsafe-inline'; " +
        "img-src 'self' data: blob:; " +
        "font-src 'self' data: blob:; " +
        "connect-src 'self'; " +
        "object-src 'none'; " +
        "base-uri 'none'; " +
        "form-action 'none'; " +
        "frame-ancestors 'none'"

/**
 * Re-issues [this] with [CONTENT_SECURITY_POLICY] attached. The response is immutable, so
 * the header set, status and stream are carried over explicitly; the stream is passed
 * through untouched, which is what keeps the PDF from being buffered in memory.
 *
 * The asset loader builds most responses with the short constructor, which leaves
 * `statusCode` at 0 — not a status the long constructor accepts, so it is normalised.
 */
private fun WebResourceResponse.withContentSecurityPolicy(): WebResourceResponse {
    val headers = HashMap(responseHeaders ?: emptyMap())
    headers["Content-Security-Policy"] = CONTENT_SECURITY_POLICY
    val knownStatus = statusCode >= 100
    return WebResourceResponse(
        mimeType,
        encoding,
        if (knownStatus) statusCode else HTTP_OK,
        if (knownStatus) reasonPhrase else "OK",
        headers,
        data,
    )
}

private class EmptyToolbarCallback(
    private val original: ActionMode.Callback,
) : ActionMode.Callback2() {
    override fun onCreateActionMode(
        mode: ActionMode,
        menu: Menu,
    ): Boolean {
        val result = original.onCreateActionMode(mode, menu)
        menu.clear()
        if (!toolbarSuppressionLogged) {
            toolbarSuppressionLogged = true
            DebugLog.info(TAG, "Native selection toolbar suppressed")
        }
        return result
    }

    override fun onPrepareActionMode(
        mode: ActionMode,
        menu: Menu,
    ): Boolean = original.onPrepareActionMode(mode, menu).also { menu.clear() }

    override fun onActionItemClicked(
        mode: ActionMode,
        item: MenuItem,
    ): Boolean = original.onActionItemClicked(mode, item)

    override fun onDestroyActionMode(mode: ActionMode) = original.onDestroyActionMode(mode)

    override fun onGetContentRect(
        mode: ActionMode,
        view: View,
        outRect: Rect,
    ) {
        (original as? ActionMode.Callback2)?.onGetContentRect(mode, view, outRect)
            ?: super.onGetContentRect(mode, view, outRect)
    }
}

private var toolbarSuppressionLogged = false

private class NoToolbarWebView(
    context: Context,
) : WebView(context) {
    /**
     * Reports a tap in this WebView's own view pixels — the overlay's pixels too,
     * since both are siblings of one Box. The callback only reads: the super call
     * still performs the click, so a tap that hits no highlight is unchanged.
     */
    var onTap: ((Float, Float) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout()
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var dragged = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                downAt = event.eventTime
                dragged = false
            }
            MotionEvent.ACTION_MOVE -> {
                // Any real movement is a scroll or a selection drag, never a tap.
                if (!dragged && hypot(event.x - downX, event.y - downY) > touchSlop) dragged = true
            }
            MotionEvent.ACTION_UP -> {
                // Longer than the long-press timeout is a press: it may start a text
                // selection, and a highlight tap must not race that.
                if (!dragged && event.eventTime - downAt < longPressTimeout) onTap?.invoke(event.x, event.y)
            }
        }
        return handled
    }

    override fun startActionMode(callback: ActionMode.Callback): ActionMode? = super.startActionMode(EmptyToolbarCallback(callback))

    override fun startActionMode(
        callback: ActionMode.Callback,
        type: Int,
    ): ActionMode? = super.startActionMode(EmptyToolbarCallback(callback), type)
}

private class BookPathHandler(
    private val context: Context,
    private val bookPath: String,
) : WebViewAssetLoader.PathHandler {
    override fun handle(path: String): WebResourceResponse? {
        val stream: InputStream =
            try {
                if (bookPath.startsWith("content://")) {
                    context.contentResolver.openInputStream(Uri.parse(bookPath))
                } else {
                    FileInputStream(File(bookPath.removePrefix("file://")))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cannot open book: ${e::class.java.simpleName}")
                DebugLog.warn(TAG, "Cannot open book: ${e::class.java.simpleName}")
                null
            } ?: return WebResourceResponse("text/plain", "utf-8", HTTP_NOT_FOUND, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        return WebResourceResponse("application/pdf", null, stream)
    }
}

private class MjsAwareHandler(
    private val delegate: WebViewAssetLoader.PathHandler,
) : WebViewAssetLoader.PathHandler {
    override fun handle(path: String): WebResourceResponse? {
        val response = delegate.handle(path) ?: return null
        val mime =
            when {
                path.endsWith(".mjs") || path.endsWith(".js") -> "text/javascript"
                path.endsWith(".wasm") -> "application/wasm"
                else -> return response
            }
        val data =
            if (path.endsWith("pdf.worker.min.mjs")) {
                SequenceInputStream(ByteArrayInputStream(WORKER_URL_PARSE_POLYFILL.toByteArray()), response.data)
            } else {
                response.data
            }
        return WebResourceResponse(mime, "utf-8", data)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PdfJsReaderContent(
    bookPath: String,
    viewModel: ReaderViewModel,
    onToggleChrome: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val currentViewModel by rememberUpdatedState(viewModel)
    val currentDensity by rememberUpdatedState(LocalDensity.current.density)
    val currentOnToggleChrome by rememberUpdatedState(onToggleChrome)
    val startPage = remember { viewModel.sessionUiState.value.currentPdfPage + 1 }
    var webView by remember { mutableStateOf<WebView?>(null) }
    // The WebView dies with its renderer: after `onRenderProcessGone` the instance can never
    // paint again. Bumping this disposes it (through `onRelease`) and mounts a replacement,
    // and `restorePage` is the page that replacement opens at, so a killed sandbox costs the
    // scroll offset inside the page and nothing else.
    var webViewGeneration by remember { mutableIntStateOf(0) }
    var restorePage by remember { mutableStateOf<Int?>(null) }
    // The page's offset and scale inside the WebView, as the last `viewport`
    // message reported them. A plain snapshot of bridge traffic, so it lives in
    // composition state next to `webView` rather than in the ViewModel.
    val viewportState = remember { mutableStateOf<PdfJsMessage.Viewport?>(null) }
    LaunchedEffect(webView) {
        val target = webView ?: return@LaunchedEffect
        viewModel.navigateToLocator.collect { locator ->
            val page = pdfPageFromLocator(locator) ?: return@collect
            target.evaluateJavascript("window.nexoGoToPage($page)", null)
        }
    }
    LaunchedEffect(webView) {
        val target = webView ?: return@LaunchedEffect
        viewModel.navigateToPdfPage.collect { pageIndex ->
            target.evaluateJavascript("window.nexoGoToPage(${pageIndex + 1})", null)
        }
    }
    // Copy, dictionary and a tap outside all dismiss the Compose menu but leave PDF.js's
    // own DOM range — and its drag handles — painted on the page, because nothing in
    // viewer.js calls removeAllRanges(). clearSelectionEvent is the app's existing
    // "selection surface is gone" signal (the Readium path clears its WebView selection
    // from it too) and it only fires on an explicit dismissal, so a handle drag in
    // progress is never cut short.
    LaunchedEffect(webView) {
        val target = webView ?: return@LaunchedEffect
        viewModel.clearSelectionEvent.collect {
            target.evaluateJavascript("(function(){var s=window.getSelection();if(s)s.removeAllRanges();})()", null)
        }
    }
    // PDF matching lives in the viewer (`window.nexoFind` in viewer.js): the
    // sheet types, this forwards the debounced query, and the viewer posts the
    // hits back as `searchResults`. Only an open sheet with an emptied field
    // clears the paint — closing the sheet right after tapping a hit must leave
    // the match highlighted on the page it jumped to.
    LaunchedEffect(webView) {
        val target = webView ?: return@LaunchedEffect
        var applied = ""
        viewModel.searchUiState
            .filter { it.isSearchActive }
            .map { it.searchQuery.trim() }
            .distinctUntilChanged()
            .collectLatest { query ->
                if (query.isNotEmpty()) delay(SEARCH_QUERY_DEBOUNCE_MS)
                if (query == applied) return@collectLatest
                applied = query
                if (query.isEmpty()) {
                    target.evaluateJavascript("window.nexoFindClear()", null)
                } else {
                    target.evaluateJavascript("window.nexoFind(${JSONObject.quote(query)})", null)
                }
            }
    }
    LaunchedEffect(webView) {
        val target = webView ?: return@LaunchedEffect
        viewModel.settingsUiState
            .map { it.readerSettings.pdf }
            .distinctUntilChanged()
            // The first value races the page load; the URL already carries it, so a
            // viewer that is not up yet can skip it.
            .collect { pdf -> target.evaluateJavascript("window.nexoApplyView && window.nexoApplyView(${pdfViewJson(pdf)})", null) }
    }
    LaunchedEffect(webView) {
        val target = webView ?: return@LaunchedEffect
        viewModel.dictionaryMarks.collectLatest { marks ->
            val script = "window.nexoSetDictionaryMarks ? (window.nexoSetDictionaryMarks(${dictionaryMarksJson(marks)}), 1) : 0"
            repeat(DICTIONARY_MARKS_MAX_ATTEMPTS) {
                if (target.evaluateScript(script) == "1") return@collectLatest
                delay(DICTIONARY_MARKS_RETRY_MS)
            }
        }
    }
    // Observed, never read with `.value`: lint rejects a StateFlow read inside composition
    // (StateFlowValueCalledInComposition). The dim overlay and volume-key hook read from here.
    val settingsState by viewModel.settingsUiState.collectAsState()
    val brightnessPercent = settingsState.readerSettings.pdf.brightnessPercent
    VolumeKeyPagingEffect(
        enabled = settingsState.readerSettings.volumeKeysTurnPages,
        paginated = settingsState.readerSettings.pdf.scrollMode == ScrollMode.PAGINATED,
        active = webView != null,
    ) { action ->
        val js = pdfVolumeKeyJs(action) ?: return@VolumeKeyPagingEffect
        webView?.evaluateJavascript(js, null)
    }
    Box(modifier = modifier) {
        key(webViewGeneration) {
            AndroidView(
                modifier =
                    Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
                        viewModel.lifecycleHolder.onReadiumViewportChanged(coordinates.size.height)
                    },
                factory = { context ->
                    val loader =
                        WebViewAssetLoader
                            .Builder()
                            .setDomain(ASSET_HOST)
                            .addPathHandler("/assets/", MjsAwareHandler(WebViewAssetLoader.AssetsPathHandler(context)))
                            .addPathHandler("/book/", BookPathHandler(context, bookPath))
                            .build()
                    NoToolbarWebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.blockNetworkLoads = true
                        settings.domStorageEnabled = false
                        // Redundant while `allowFileAccess` is false, and kept deliberately: they
                        // are the switches that survive if that one is ever turned back on, and
                        // they are what stops a `file://` document from reading local files or
                        // reaching any origin.
                        @Suppress("DEPRECATION")
                        settings.allowFileAccessFromFileURLs = false
                        @Suppress("DEPRECATION")
                        settings.allowUniversalAccessFromFileURLs = false
                        setLayerType(View.LAYER_TYPE_HARDWARE, null)
                        WebView.setWebContentsDebuggingEnabled(true)
                        webChromeClient =
                            object : WebChromeClient() {
                                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                    Log.d(TAG, "console ${message.messageLevel()}: ${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                                    return true
                                }
                            }
                        webViewClient =
                            object : WebViewClient() {
                                override fun shouldInterceptRequest(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): WebResourceResponse? = loader.shouldInterceptRequest(request.url)?.withContentSecurityPolicy()

                                override fun shouldOverrideUrlLoading(
                                    view: WebView,
                                    request: WebResourceRequest,
                                ): Boolean {
                                    // Compares origin, not prefix: `startsWith(ORIGIN)` also accepts
                                    // `https://appassets.androidplatform.net.<anything>/`.
                                    val target = request.url
                                    val sameOrigin = target.scheme == "https" && target.host == ASSET_HOST
                                    if (!sameOrigin) {
                                        DebugLog.warn(TAG, "navigation blocked url=${target.scheme}://${target.host}")
                                    }
                                    return !sameOrigin
                                }

                                override fun onRenderProcessGone(
                                    view: WebView,
                                    detail: RenderProcessGoneDetail,
                                ): Boolean {
                                    val line = "render process gone crashed=${detail.didCrash()}, rebuilding"
                                    Log.e(TAG, line)
                                    DebugLog.error(TAG, line)
                                    // `true` claims the recovery, so the recovery has to happen here:
                                    // this instance is dead and paints nothing from now on. Park the
                                    // page it was on, then let Compose dispose and rebuild it.
                                    restorePage = currentViewModel.sessionUiState.value.currentPdfPage + 1
                                    webViewGeneration++
                                    return true
                                }
                            }
                        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                            WebViewCompat.addWebMessageListener(
                                this,
                                "nexoPdf",
                                setOf(ORIGIN),
                            ) { _, message: WebMessageCompat, _, _, _ ->
                                handleMessage(
                                    raw = message.data,
                                    currentReader = { currentViewModel },
                                    onViewport = { viewportState.value = it },
                                    onZoom = { percent ->
                                        val settings = currentViewModel.settingsUiState.value.readerSettings
                                        val zoom = percent.coerceIn(PdfViewSettings.ZOOM_MIN, PdfViewSettings.ZOOM_MAX)
                                        if (zoom != settings.pdf.zoomPercent) {
                                            currentViewModel.settingsManager.updateReaderSettings(
                                                settings.copy(pdf = settings.pdf.copy(zoomPercent = zoom)),
                                            )
                                        }
                                    },
                                )
                            }
                        } else {
                            DebugLog.error(TAG, "WEB_MESSAGE_LISTENER not supported")
                        }
                        onTap = { x, y ->
                            val opened =
                                handlePdfTap(
                                    x = x,
                                    y = y,
                                    viewport = viewportState.value,
                                    highlights = currentViewModel.annotationUiState.value.highlights,
                                    density = currentDensity,
                                ) { highlight, rect ->
                                    currentViewModel.interactionHolder.onHighlightTapped(
                                        highlight = highlight,
                                        rect = rect,
                                        pdfViewportRect = true,
                                    )
                                }
                            if (opened != null) {
                                DebugLog.info(TAG, "highlight tapped id=$opened")
                            } else {
                                val annotation = currentViewModel.annotationUiState.value
                                val selectionActive =
                                    annotation.selectionState != ReaderSelectionState.None ||
                                        annotation.showTagInput ||
                                        annotation.showDefinitionInput ||
                                        annotation.showTranslationPanel ||
                                        annotation.showColorPickerPopover
                                val paginated =
                                    currentViewModel.settingsUiState.value.readerSettings.pdf.scrollMode == ScrollMode.PAGINATED
                                val density = currentDensity
                                evaluateJavascript("window.nexoTapKind(${x / density}, ${y / density})") { result ->
                                    val action =
                                        pdfTapAction(
                                            x = x,
                                            viewWidth = width.toFloat(),
                                            paginated = paginated,
                                            isLink = result?.trim('"') == "link",
                                            selectionActive = selectionActive,
                                        )
                                    when (action) {
                                        PdfTapAction.PREVIOUS_PAGE -> evaluateJavascript("window.nexoPageStep(-1)", null)
                                        PdfTapAction.NEXT_PAGE -> evaluateJavascript("window.nexoPageStep(1)", null)
                                        PdfTapAction.TOGGLE_CHROME -> currentOnToggleChrome?.invoke()
                                        PdfTapAction.NONE -> Unit
                                    }
                                }
                            }
                        }
                        val openAt = restorePage ?: startPage
                        DebugLog.info(TAG, "open at page $openAt generation=$webViewGeneration")
                        val pdf = currentViewModel.settingsUiState.value.readerSettings.pdf
                        loadUrl("$ORIGIN/assets/pdfjs/viewer.html?page=$openAt&${pdfViewQuery(pdf)}")
                        webView = this
                    }
                },
                onRelease = {
                    webView = null
                    viewportState.value = null
                    it.destroy()
                },
            )
        }
        PdfHighlightLayer(
            viewportState = viewportState,
            viewModel = currentViewModel,
            density = LocalDensity.current.density,
        )
        if (brightnessPercent < PdfViewSettings.BRIGHTNESS_MAX) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = (PdfViewSettings.BRIGHTNESS_MAX - brightnessPercent) / PERCENT)),
            )
        }
    }
}

private const val PERCENT = 100f

private fun PdfFit.param() = if (this == PdfFit.WIDTH) "width" else "text"

private fun ScrollMode.param() = if (this == ScrollMode.PAGINATED) "page" else "vertical"

private fun ReaderTheme.param() = name.lowercase()

internal fun pdfViewQuery(pdf: PdfViewSettings): String = "fit=${pdf.fit.param()}&zoom=${pdf.zoomPercent}&scroll=${pdf.scrollMode.param()}&theme=${pdf.theme.param()}"

private const val DICTIONARY_MARKS_MAX_ATTEMPTS = 40
private const val DICTIONARY_MARKS_RETRY_MS = 250L

internal fun dictionaryMarksJson(marks: DictionaryMarks): String =
    JSONObject()
        .put("style", marks.style.name)
        .put("words", JSONArray(marks.words))
        .toString()

private suspend fun WebView.evaluateScript(script: String): String? = suspendCancellableCoroutine { cont -> evaluateJavascript(script) { cont.resume(it) } }

internal fun pdfViewJson(pdf: PdfViewSettings): String =
    JSONObject()
        .put("fit", pdf.fit.param())
        .put("zoom", pdf.zoomPercent)
        .put("scroll", pdf.scrollMode.param())
        .put("theme", pdf.theme.param())
        .toString()

internal fun pdfVolumeKeyJs(action: VolumeKeyAction): String? =
    when (action) {
        VolumeKeyAction.NEXT_PAGE -> "window.nexoPageStep(1)"
        VolumeKeyAction.PREVIOUS_PAGE -> "window.nexoPageStep(-1)"
        VolumeKeyAction.SCROLL_DOWN -> "window.nexoScrollScreen && window.nexoScrollScreen(1)"
        VolumeKeyAction.SCROLL_UP -> "window.nexoScrollScreen && window.nexoScrollScreen(-1)"
        VolumeKeyAction.NONE -> null
    }

/**
 * The highlight paint layer, isolated behind its own composition scope.
 *
 * Both reads that change while the reader scrolls — the viewport snapshot and the
 * annotation slice — happen here, so a `viewport` message every 100 ms or a
 * selection opening does not recompose [PdfJsReaderContent]'s `AndroidView`.
 */
@Composable
private fun PdfHighlightLayer(
    viewportState: MutableState<PdfJsMessage.Viewport?>,
    viewModel: ReaderViewModel,
    density: Float,
) {
    val annotation by viewModel.annotationUiState.collectAsState()
    PdfHighlightOverlay(
        viewport = viewportState.value,
        highlights = annotation.highlights,
        density = density,
    )
}

private fun handleMessage(
    raw: String?,
    currentReader: () -> ReaderViewModel,
    onViewport: (PdfJsMessage.Viewport) -> Unit,
    onZoom: (Int) -> Unit,
) {
    val message = parsePdfJsMessage(raw)
    val summary =
        when (message) {
            is PdfJsMessage.Loaded -> {
                currentReader().lifecycleHolder.onPdfDocumentLoaded(message.numPages)
                "loaded numPages=${message.numPages}"
            }
            is PdfJsMessage.Page -> {
                currentReader().lifecycleHolder.onPdfPageReported(message.page - 1, message.total)
                "page ${message.page}/${message.total}"
            }
            is PdfJsMessage.Outline -> {
                currentReader().lifecycleHolder.onPdfOutline(message.items)
                "outline entries=${message.items.size} depth=${message.items.maxOfOrNull { it.depth } ?: 0}"
            }
            is PdfJsMessage.SearchResults -> {
                currentReader().onPdfSearchResults(message.itemsJson, message.pending)
                "searchResults total=${message.total} current=${message.current} " +
                    "page=${message.page} pending=${message.pending} rows=${message.itemsJson != null}"
            }
            is PdfJsMessage.Selection -> applyPdfSelection(message, currentReader)
            is PdfJsMessage.Viewport -> {
                // Up to ten a second while scrolling: logging each one cost a
                // redaction pass and a disk append per message, for a line nobody reads.
                onViewport(message)
                null
            }
            is PdfJsMessage.Zoom -> {
                onZoom(message.percent)
                "zoom ${message.percent}"
            }
            is PdfJsMessage.Error -> "error ${message.message}"
            null -> "unparseable len=${raw?.length ?: 0}"
        }
    // DebugLog already prints to Logcat; a second Log.d only doubled every line.
    if (summary != null) DebugLog.info(TAG, summary)
}

/**
 * Feeds a PDF.js selection into the interaction holder — the same entry point the Readium
 * EPUB path uses, so the existing selection menu surface picks it up unchanged.
 *
 * Returns the line the caller logs; the selected prose is never part of it.
 */
private fun applyPdfSelection(
    selection: PdfJsMessage.Selection,
    currentReader: () -> ReaderViewModel,
): String {
    val interaction = currentReader().interactionHolder
    if (selection.empty) {
        interaction.onSelectionCleared()
        return "selection empty"
    }
    val pageNumber = selection.pageNumber ?: return "selection dropped reason=noPage"
    val bounds = selection.bounds ?: return "selection dropped reason=noBounds page=$pageNumber"
    interaction.onPdfSelection(
        text = selection.text,
        // Viewport CSS px, raw `getBoundingClientRect()`: no density factor and no view
        // translation is applied here. Overlay px are the overlay's job, not the parser's.
        rect = RectF(bounds.left, bounds.top, bounds.right, bounds.bottom),
        // 1-based, exactly as PDF.js sent it — see `PdfSelectionAnchor`.
        pageNumber = pageNumber,
        // Untouched page-relative scale-1 rects: the persistence format Phase 3 reads back.
        pageRects = selection.rects,
        // The start page's scale-1 box: lets the highlight drop the rects a
        // multi-page selection drags in from the pages below it.
        pageSize = selection.pageSize,
    )
    return "selection page=$pageNumber textLen=${selection.textLength} rects=${selection.rects.size}"
}
