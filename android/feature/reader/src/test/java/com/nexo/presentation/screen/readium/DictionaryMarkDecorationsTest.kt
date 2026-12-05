package com.nexo.presentation.screen.readium

import com.nexo.domain.model.DictionaryMarkStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DictionaryMarkDecorationsTest {
    private val base =
        Locator(
            href = Url("chapter1.xhtml")!!,
            mediaType = MediaType.XHTML,
            title = "Chapter",
            locations = Locator.Locations(progression = 0.4),
        )

    private fun jsResult(json: String): String = "\"" + json.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    @Test
    fun parseDictionaryMarkMatches_validResult_returnsMatches() {
        val raw = jsResult("""[{"before":"un ","highlight":"aspecto","after":" raro"}]""")
        assertEquals(
            listOf(DictionaryMarkMatch("un ", "aspecto", " raro")),
            parseDictionaryMarkMatches(raw),
        )
    }

    @Test
    fun parseDictionaryMarkMatches_nullOrGarbage_returnsEmpty() {
        assertTrue(parseDictionaryMarkMatches(null).isEmpty())
        assertTrue(parseDictionaryMarkMatches("null").isEmpty())
        assertTrue(parseDictionaryMarkMatches("").isEmpty())
        assertTrue(parseDictionaryMarkMatches(jsResult("not json")).isEmpty())
    }

    @Test
    fun parseDictionaryMarkMatches_overCap_isTruncated() {
        val items = (1..10).joinToString(",") { """{"before":"$it","highlight":"w","after":""}""" }
        assertEquals(3, parseDictionaryMarkMatches(jsResult("[$items]"), cap = 3).size)
    }

    @Test
    fun parseDictionaryMarkMatches_blankHighlightAndDuplicates_areDropped() {
        val raw =
            jsResult(
                """[{"highlight":""},{"before":"a","highlight":"w","after":"b"},{"before":"a","highlight":"w","after":"b"}]""",
            )
        assertEquals(1, parseDictionaryMarkMatches(raw).size)
    }

    @Test
    fun dictionaryMarkDecorations_off_returnsEmpty() {
        val matches = listOf(DictionaryMarkMatch("a", "w", "b"))
        assertTrue(dictionaryMarkDecorations(base, matches, DictionaryMarkStyle.OFF).isEmpty())
    }

    @Test
    fun dictionaryMarkDecorations_empty_returnsEmpty() {
        assertTrue(dictionaryMarkDecorations(base, emptyList(), DictionaryMarkStyle.BOX).isEmpty())
    }

    @Test
    fun dictionaryMarkDecorations_boxAndUnderline_setTextQuoteAndStyle() {
        val matches = listOf(DictionaryMarkMatch("a ", "word", " b"), DictionaryMarkMatch("c ", "word", " d"))
        val box = dictionaryMarkDecorations(base, matches, DictionaryMarkStyle.BOX)
        val underline = dictionaryMarkDecorations(base, matches, DictionaryMarkStyle.UNDERLINE)

        assertEquals(listOf("dict-0", "dict-1"), box.map { it.id })
        assertEquals(base.href, box[0].locator.href)
        assertEquals("word", box[0].locator.text.highlight)
        assertEquals("a ", box[0].locator.text.before)
        assertEquals(null, box[0].locator.locations.progression)
        assertEquals(DictionaryMarkDecorationStyle(underline = false), box[0].style)
        assertEquals(DictionaryMarkDecorationStyle(underline = true), underline[0].style)
    }

    @Test
    fun dictionaryMarkScript_embedsWordsAndCap_withoutBrokenEscapes() {
        val script = dictionaryMarkScript(listOf("niño", "say \"hi\""), cap = 7)
        assertTrue(script.contains("\"niño\""))
        assertTrue(script.contains("\"say \\\"hi\\\"\""))
        assertTrue(script.contains(", 7, 30)"))
        assertTrue(script.contains("\\p{L}"))
    }
}
