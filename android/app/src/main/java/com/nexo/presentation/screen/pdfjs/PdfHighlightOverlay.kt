package com.nexo.presentation.screen.pdfjs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.nexo.domain.model.Highlight
import com.nexo.domain.model.HighlightRect
import com.nexo.presentation.screen.readium.HIGHLIGHT_ALPHA_HEX
import com.nexo.presentation.screen.resolveHighlightColorHex

internal data class PreparedPdfHighlight(
    val rects: List<HighlightRect>,
    val tint: Color,
)

/**
 * Pre-groups paintable PDF highlights by 1-based page and pre-parses their tint
 * colors so the draw pass does zero filtering, hex parsing, or allocations per frame.
 */
internal fun prepareHighlightsByPage(highlights: List<Highlight>): Map<Int, List<PreparedPdfHighlight>> {
    if (highlights.isEmpty()) return emptyMap()
    val grouped = HashMap<Int, MutableList<PreparedPdfHighlight>>()
    for (highlight in highlights) {
        val page = highlight.page ?: continue
        val rects = highlight.rects
        if (rects.isNullOrEmpty()) continue
        grouped.getOrPut(page) { ArrayList() }.add(
            PreparedPdfHighlight(
                rects = rects,
                tint = highlightTint(highlight.color),
            ),
        )
    }
    return grouped
}

/**
 * Paints the saved highlights of the pages PDF.js is showing, over the WebView.
 *
 * A [Canvas] on purpose, with no pointer-input modifier: it draws and nothing
 * else. The WebView underneath owns every gesture — scrolling, text selection,
 * its own click handling — and a Compose sibling that hit-tests above an interop
 * view takes them all, so this overlay must stay invisible to touch.
 *
 * Reads [viewportState] strictly inside the [Canvas] draw lambda so scroll
 * updates only invalidate draw with zero recompositions.
 */
@Composable
fun PdfHighlightOverlay(
    viewportState: State<PdfJsMessage.Viewport?>,
    highlights: List<Highlight>,
    density: Float,
    modifier: Modifier = Modifier,
) {
    val highlightsByPage = remember(highlights) { prepareHighlightsByPage(highlights) }
    if (highlightsByPage.isEmpty()) return
    // `clipToBounds` is not decoration: a page scrolled partly out of the viewport
    // has a negative `top` (or one past the bottom), and without clipping the boxes
    // paint straight over the reader chrome and the status bar instead of leaving
    // with the page the WebView already clipped.
    Canvas(modifier = modifier.fillMaxSize().clipToBounds()) {
        val viewport = viewportState.value ?: return@Canvas
        val scale = viewport.scale
        val scaleDensity = scale * density
        for (visible in viewport.pages) {
            val pageHighlights = highlightsByPage[visible.page] ?: continue
            val pageLeft = visible.pageRect.left
            val pageTop = visible.pageRect.top
            for (highlight in pageHighlights) {
                val tint = highlight.tint
                for (rect in highlight.rects) {
                    val left = (pageLeft + rect.left * scale) * density
                    val top = (pageTop + rect.top * scale) * density
                    drawRect(
                        color = tint,
                        topLeft = Offset(left, top),
                        size = Size(rect.width * scaleDensity, rect.height * scaleDensity),
                    )
                }
            }
        }
    }
}

/**
 * The colour a highlight is painted with: its stored hex at the shared `0x66`
 * alpha, the same one the EPUB decoration uses.
 *
 * Parsed with [resolveHighlightColorHex], the app's existing hex parser. An
 * unparseable hex falls back to `Color.Yellow`, which is "opaque yellow at the
 * same alpha" — the same fallback the Readium decoration takes.
 */
internal fun highlightTint(hex: String): Color {
    val base = resolveHighlightColorHex(hex) ?: Color.Yellow
    return base.copy(alpha = HIGHLIGHT_ALPHA_HEX / 255f)
}
