package com.nexo.data.remote.supabase

import com.nexo.data.remote.supabase.SupabaseProgressSync.Companion.legacyHighlightLocatorJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The locator pushed for a highlight row that has a `cfiRange` but no `locatorJson`. */
class LegacyHighlightLocatorJsonTest {
    private fun assertChapterLocator(
        cfiRange: String,
        expectedHref: String,
    ) {
        val json = JSONObject(requireNotNull(legacyHighlightLocatorJson(cfiRange)) { cfiRange })
        assertEquals(cfiRange, expectedHref, json.getString("href"))
        assertEquals(cfiRange, "application/xhtml+xml", json.getString("type"))
        val locations = json.getJSONObject("locations")
        assertEquals(cfiRange, 0.0, locations.getDouble("progression"), 0.0)
        assertEquals(cfiRange, cfiRange, locations.getString("fragment"))
    }

    @Test
    fun `an epub cfi gets a chapter locator that keeps the cfi as its fragment`() {
        assertChapterLocator("epubcfi(/6/2)", "OEBPS/chapter2.xhtml")
        assertChapterLocator("epubcfi(/6/4)", "OEBPS/chapter4.xhtml")
        assertChapterLocator("epubcfi(/6/10)", "OEBPS/chapter10.xhtml")
        assertChapterLocator("epubcfi(/6/4!/4/2)", "OEBPS/chapter4.xhtml")
        assertChapterLocator("epubcfi(/6/4!/4/10)", "OEBPS/chapter4.xhtml")
        assertChapterLocator("epubcfi(/6/4!/4/2,/1:10,/1:30)", "OEBPS/chapter4.xhtml")
        assertChapterLocator("epubcfi(/6/11!/4/2,/1:0,/1:5)", "OEBPS/chapter11.xhtml")
        assertChapterLocator("epubcfi(/6/1!/4/2,/1:200,/1:210)", "OEBPS/chapter1.xhtml")
    }

    @Test
    fun `an epub cfi without a positive spine step falls back to the generic href`() {
        assertChapterLocator("epubcfi(/4/2/1:10)", "OEBPS/text.xhtml")
        assertChapterLocator("epubcfi(/6/0)", "OEBPS/text.xhtml")
    }

    @Test
    fun `pdf pages, readium hrefs and unknown positions push no locator`() {
        listOf(
            "pdfpage:0",
            "pdfpage:7",
            "pdfpage:x",
            "readium:OEBPS/Text/Section0001.xhtml",
            "readium:ch1.xhtml",
            "readium:epubcfi(/6/3)",
            "no-pdfpage-prefix",
            "",
        ).forEach { assertNull(it, legacyHighlightLocatorJson(it)) }
    }
}
