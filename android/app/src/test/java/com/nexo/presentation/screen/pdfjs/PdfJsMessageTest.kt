package com.nexo.presentation.screen.pdfjs

import com.nexo.presentation.viewmodel.reader.PdfOutlineEntry
import com.nexo.presentation.viewmodel.reader.PdfPageSize
import com.nexo.presentation.viewmodel.reader.PdfRect
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfJsMessageTest {
    @Test
    fun parsePdfJsMessage_loaded_returnsLoadedWithPages() {
        assertEquals(PdfJsMessage.Loaded(8), parsePdfJsMessage("""{"type":"loaded","numPages":8}"""))
    }

    @Test
    fun parsePdfJsMessage_zoom_returnsZoomPercent() {
        assertEquals(PdfJsMessage.Zoom(150), parsePdfJsMessage("""{"type":"zoom","zoom":150}"""))
    }

    @Test
    fun parsePdfJsMessage_zoomWithoutValue_isDropped() {
        assertNull(parsePdfJsMessage("""{"type":"zoom"}"""))
    }

    @Test
    fun parsePdfJsMessage_page_returnsPageAndTotal() {
        assertEquals(PdfJsMessage.Page(3, 8), parsePdfJsMessage("""{"type":"page","page":3,"total":8}"""))
    }

    @Test
    fun parsePdfJsMessage_selection_returnsWholePayload() {
        val raw =
            """
            {"type":"selection","empty":false,"pageNumber":4,"text":"hello",
             "rects":[{"x":10,"y":20,"width":30,"height":12},{"x":10,"y":34,"width":18,"height":12}],
             "bounds":{"left":100,"top":200,"right":400.5,"bottom":280.25},"scale":1.6}
            """.trimIndent()
        assertEquals(
            PdfJsMessage.Selection(
                empty = false,
                pageNumber = 4,
                text = "hello",
                rects = listOf(PdfRect(10f, 20f, 30f, 12f), PdfRect(10f, 34f, 18f, 12f)),
                bounds = PdfJsBounds(100f, 200f, 400.5f, 280.25f),
                scale = 1.6f,
            ),
            parsePdfJsMessage(raw),
        )
    }

    @Test
    fun parsePdfJsMessage_emptySelection_hasNoPageAndNoText() {
        val selection = parsePdfJsMessage("""{"type":"selection","empty":true}""") as PdfJsMessage.Selection
        assertTrue(selection.empty)
        // Never a fabricated page 0: an empty selection has no page at all.
        assertNull(selection.pageNumber)
        assertEquals("", selection.text)
        assertEquals(emptyList<PdfRect>(), selection.rects)
        assertNull(selection.bounds)
        assertEquals(1f, selection.scale, 0f)
    }

    @Test
    fun parsePdfJsMessage_selectionWithBlankText_isEmpty() {
        val selection =
            parsePdfJsMessage("""{"type":"selection","empty":false,"pageNumber":2,"text":"  \n "}""")
                as PdfJsMessage.Selection
        assertTrue(selection.empty)
        assertEquals(2, selection.pageNumber)
    }

    @Test
    fun parsePdfJsMessage_selectionWithoutBounds_keepsTextAndRects() {
        val selection =
            parsePdfJsMessage(
                """{"type":"selection","empty":false,"pageNumber":2,"text":"hi","rects":[{"x":1,"y":2,"width":3,"height":4}]}""",
            ) as PdfJsMessage.Selection
        assertEquals(false, selection.empty)
        assertEquals(2, selection.pageNumber)
        assertEquals(listOf(PdfRect(1f, 2f, 3f, 4f)), selection.rects)
        assertNull(selection.bounds)
    }

    @Test
    fun parsePdfJsMessage_selectionWithMalformedRect_dropsOnlyThatRect() {
        val selection =
            parsePdfJsMessage(
                """
                {"type":"selection","empty":false,"pageNumber":1,"text":"hi",
                 "rects":[
                   {"x":1,"y":2,"width":3,"height":4},
                   {"x":5,"y":6,"width":"wide","height":8},
                   {"x":9},
                   7,
                   null,
                   {"x":10,"y":20,"width":0,"height":12}
                 ]}
                """.trimIndent(),
            ) as PdfJsMessage.Selection
        assertEquals("only the well-formed rect survives", listOf(PdfRect(1f, 2f, 3f, 4f)), selection.rects)
    }

    @Test
    fun parsePdfJsMessage_selectionWithWrongTypes_degradesWithoutThrowing() {
        val selection =
            parsePdfJsMessage(
                """{"type":"selection","empty":false,"pageNumber":3,"text":42,"rects":"nope","bounds":[],"scale":"big"}""",
            ) as PdfJsMessage.Selection
        // A non-string text means there is nothing to select.
        assertTrue(selection.empty)
        assertEquals("", selection.text)
        assertEquals(emptyList<PdfRect>(), selection.rects)
        assertNull(selection.bounds)
        assertEquals(1f, selection.scale, 0f)
        assertEquals(3, selection.pageNumber)
    }

    @Test
    fun parsePdfJsMessage_selectionWithPageSize_keepsTheStartPageBox() {
        val selection =
            parsePdfJsMessage(
                """{"type":"selection","empty":false,"pageNumber":5,"text":"hi",
                   "rects":[{"x":1,"y":2,"width":3,"height":4}],
                   "pageSize":{"width":595.28,"height":841.89}}""",
            ) as PdfJsMessage.Selection
        assertEquals(PdfPageSize(595.28f, 841.89f), selection.pageSize)
        assertEquals(listOf(PdfRect(1f, 2f, 3f, 4f)), selection.rects)
    }

    @Test
    fun parsePdfJsMessage_selectionWithoutPageSize_leavesItNull() {
        // An older viewer payload (or a broken box) must still deliver its rects.
        val selection =
            parsePdfJsMessage(
                """{"type":"selection","empty":false,"pageNumber":5,"text":"hi",
                   "rects":[{"x":1,"y":2,"width":3,"height":4}],"pageSize":{"width":0,"height":841}}""",
            ) as PdfJsMessage.Selection
        assertNull(selection.pageSize)
        assertEquals(listOf(PdfRect(1f, 2f, 3f, 4f)), selection.rects)
    }

    @Test
    fun parsePdfJsMessage_selectionWithInvertedBounds_normalizesIt() {
        val selection =
            parsePdfJsMessage(
                """{"type":"selection","empty":false,"pageNumber":1,"text":"hi","bounds":{"left":100,"top":280,"right":400,"bottom":200}}""",
            ) as PdfJsMessage.Selection
        assertEquals(PdfJsBounds(100f, 200f, 400f, 280f), selection.bounds)
    }

    @Test
    fun parsePdfJsMessage_viewport_returnsPageBoxAndScale() {
        assertEquals(
            PdfJsMessage.Viewport(
                page = 4,
                pageRect = PdfJsPageRect(left = 40f, top = -120.5f, width = 1000f, height = 1414f),
                scale = 1.6f,
            ),
            parsePdfJsMessage(
                """{"type":"viewport","page":4,"pageRect":{"left":40,"top":-120.5,"width":1000,"height":1414},"scale":1.6}""",
            ),
        )
    }

    @Test
    fun parsePdfJsMessage_viewportWithPages_returnsEveryVisiblePage() {
        val viewport =
            parsePdfJsMessage(
                """{"type":"viewport","page":4,"pageRect":{"left":40,"top":-120,"width":1000,"height":1414},"scale":1.6,"pages":[{"page":4,"pageRect":{"left":40,"top":-120,"width":1000,"height":1414}},{"page":5,"pageRect":{"left":40,"top":1300,"width":1000,"height":1414}}]}""",
            ) as PdfJsMessage.Viewport
        assertEquals(listOf(4, 5), viewport.pages.map { it.page })
        assertEquals(1300f, viewport.pages[1].pageRect.top)
    }

    @Test
    fun parsePdfJsMessage_viewportWithoutPages_fallsBackToCurrentPage() {
        val viewport =
            parsePdfJsMessage(
                """{"type":"viewport","page":4,"pageRect":{"left":40,"top":-120,"width":1000,"height":1414},"scale":1.6}""",
            ) as PdfJsMessage.Viewport
        assertEquals(listOf(PdfJsMessage.VisiblePage(4, PdfJsPageRect(40f, -120f, 1000f, 1414f))), viewport.pages)
    }

    @Test
    fun parsePdfJsMessage_viewportWithMalformedPages_fallsBackToCurrentPage() {
        val viewport =
            parsePdfJsMessage(
                """{"type":"viewport","page":4,"pageRect":{"left":40,"top":-120,"width":1000,"height":1414},"scale":1.6,"pages":[{"page":5}]}""",
            ) as PdfJsMessage.Viewport
        assertEquals(listOf(4), viewport.pages.map { it.page })
    }

    @Test
    fun parsePdfJsMessage_viewportWithoutUsableScale_isDropped() {
        // Guessing 1 would paint every highlight off by the page-width factor; the
        // last good viewport is a better answer than a wrong one.
        assertNull(parsePdfJsMessage("""{"type":"viewport","page":1,"pageRect":{"left":0,"top":0,"width":10,"height":10}}"""))
        assertNull(parsePdfJsMessage("""{"type":"viewport","page":1,"pageRect":{"left":0,"top":0,"width":10,"height":10},"scale":0}"""))
    }

    @Test
    fun parsePdfJsMessage_viewportWithoutPageOrBox_isDropped() {
        assertNull(parsePdfJsMessage("""{"type":"viewport","page":0,"pageRect":{"left":0,"top":0,"width":10,"height":10},"scale":1}"""))
        assertNull(parsePdfJsMessage("""{"type":"viewport","page":2,"scale":1}"""))
        assertNull(parsePdfJsMessage("""{"type":"viewport","page":2,"pageRect":{"left":0,"top":0,"width":0,"height":10},"scale":1}"""))
    }

    @Test
    fun parsePdfJsMessage_error_returnsMessage() {
        assertEquals(PdfJsMessage.Error("boom"), parsePdfJsMessage("""{"type":"error","message":"boom"}"""))
    }

    @Test
    fun parsePdfJsMessage_outline_keepsOutlineOrderAndDepth() {
        val message =
            parsePdfJsMessage(
                """
                {"type":"outline","items":[
                  {"title":"Part I","depth":0,"page":2},
                  {"title":"Chapter 1","depth":1,"page":3},
                  {"title":"1.1 Detail","depth":2,"page":4},
                  {"title":"Chapter 2","depth":1,"page":9}
                ]}
                """.trimIndent(),
            ) as PdfJsMessage.Outline
        assertEquals(
            listOf(
                PdfOutlineEntry("Part I", depth = 0, page = 2),
                PdfOutlineEntry("Chapter 1", depth = 1, page = 3),
                PdfOutlineEntry("1.1 Detail", depth = 2, page = 4),
                PdfOutlineEntry("Chapter 2", depth = 1, page = 9),
            ),
            message.items,
        )
    }

    @Test
    fun parsePdfJsMessage_outlineWithUnusableEntries_dropsOnlyThose() {
        val message =
            parsePdfJsMessage(
                """
                {"type":"outline","items":[
                  {"title":"No destination","depth":0},
                  {"title":"Page zero","depth":0,"page":0},
                  {"title":"Negative","depth":0,"page":-4},
                  {"title":"","depth":-2,"page":5},
                  "not an object",
                  {"title":"Kept","depth":1,"page":7}
                ]}
                """.trimIndent(),
            ) as PdfJsMessage.Outline
        assertEquals(
            "an unresolvable destination drops only its own row; a negative depth cannot indent past the sheet edge",
            listOf(
                PdfOutlineEntry("", depth = 0, page = 5),
                PdfOutlineEntry("Kept", depth = 1, page = 7),
            ),
            message.items,
        )
    }

    @Test
    fun parsePdfJsMessage_outlineWithoutItems_isAnEmptyList() {
        // A PDF with no outline is a real answer: Kotlin replaces the chapters with
        // the page list instead of leaving the TOC empty.
        assertEquals(PdfJsMessage.Outline(emptyList()), parsePdfJsMessage("""{"type":"outline","items":[]}"""))
        assertEquals(PdfJsMessage.Outline(emptyList()), parsePdfJsMessage("""{"type":"outline"}"""))
        assertEquals(PdfJsMessage.Outline(emptyList()), parsePdfJsMessage("""{"type":"outline","items":"oops"}"""))
    }

    // ── Search results ────────────────────────────────────────────────────

    @Test
    fun parsePdfJsMessage_searchResults_readsThePayloadTheViewerEmits() {
        // Exactly what viewer.js posts on the final answer: one row per hit, in
        // page order, with a 0-based pageIndex and the label left to the sheet.
        val raw =
            """
            {"type":"searchResults","query":"libertad","total":2,"current":1,"page":37,
             "pending":false,"items":[
               {"pageIndex":36,"pageLabel":"","snippet":"…la libertad de elegir…"},
               {"pageIndex":41,"pageLabel":"","snippet":"…una libertad que no…"}
             ]}
            """.trimIndent()
        val message = parsePdfJsMessage(raw) as PdfJsMessage.SearchResults

        assertFalse(message.pending)
        assertEquals(2, message.total)
        assertEquals("current is 1-based among total", 1, message.current)
        assertEquals("page is 1-based and is the selected hit's", 37, message.page)

        val items = JSONArray(message.itemsJson!!)
        assertEquals(2, items.length())
        assertEquals(36, items.getJSONObject(0).optInt("pageIndex"))
        assertEquals("", items.getJSONObject(0).optString("pageLabel"))
        assertEquals("…la libertad de elegir…", items.getJSONObject(0).optString("snippet"))
        assertEquals(41, items.getJSONObject(1).optInt("pageIndex"))
    }

    @Test
    fun parsePdfJsMessage_searchCountWithoutRows_hasNoItemsJson() {
        // "count only" means the viewer is still matching: no rows key at all, so
        // the reader keeps the rows it already has instead of blanking the list.
        val raw = """{"type":"searchResults","query":"x","total":0,"current":0,"page":0,"pending":true}"""

        assertEquals(
            PdfJsMessage.SearchResults(pending = true, total = 0, current = 0, page = 0, itemsJson = null),
            parsePdfJsMessage(raw),
        )
    }

    @Test
    fun parsePdfJsMessage_searchWithNoMatches_hasAnEmptyRowArray() {
        // An empty array is the "search is over, nothing found" answer: the sheet's
        // empty state, not the still-searching one.
        val raw = """{"type":"searchResults","query":"zzz","total":0,"current":0,"page":0,"pending":false,"items":[]}"""
        val message = parsePdfJsMessage(raw) as PdfJsMessage.SearchResults

        assertEquals("[]", message.itemsJson)
        assertEquals(0, message.total)
        assertEquals("no hit selected: never a guessed page", 0, message.page)
    }

    @Test
    fun parsePdfJsMessage_searchWithGarbageCounts_clampsToZero() {
        val raw = """{"type":"searchResults","total":-4,"current":"nope","page":null,"items":"oops"}"""
        val message = parsePdfJsMessage(raw) as PdfJsMessage.SearchResults

        assertEquals(0, message.total)
        assertEquals(0, message.current)
        assertEquals(0, message.page)
        assertFalse(message.pending)
        assertNull("a non-array items member is not a row answer", message.itemsJson)
    }

    @Test
    fun parsePdfJsMessage_malformedJson_returnsNull() {
        assertNull(parsePdfJsMessage("{not json"))
    }

    @Test
    fun parsePdfJsMessage_unknownTypeOrNull_returnsNull() {
        assertNull(parsePdfJsMessage("""{"type":"zzz"}"""))
        assertNull(parsePdfJsMessage(null))
    }

    @Test
    fun pdfPageFromLocator_usesPosition() {
        assertEquals(7, pdfPageFromLocator(locator("""{"href":"a.pdf","type":"application/pdf","locations":{"position":7}}""")))
    }

    @Test
    fun pdfPageFromLocator_fallsBackToPageFragment() {
        assertEquals(
            3,
            pdfPageFromLocator(locator("""{"href":"a.pdf","type":"application/pdf","locations":{"fragments":["page=3"]}}""")),
        )
    }

    @Test
    fun pdfPageFromLocator_withoutPageInfo_returnsNull() {
        assertNull(pdfPageFromLocator(locator("""{"href":"a.pdf","type":"application/pdf"}""")))
        assertNull(pdfPageFromLocator(locator("""{"href":"a.pdf","type":"application/pdf","locations":{"position":0}}""")))
    }

    private fun locator(json: String) = Locator.fromJSON(JSONObject(json))!!
}
