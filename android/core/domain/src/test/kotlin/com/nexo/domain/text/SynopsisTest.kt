package com.nexo.domain.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SynopsisTest {
    private fun plain(blocks: List<SynopsisBlock>): List<String> = blocks.map { b -> b.joinToString("") { it.text } }

    @Test
    fun `returns nothing for empty, blank or markup-only input`() {
        assertEquals(emptyList(), synopsisToBlocks(null))
        assertEquals(emptyList(), synopsisToBlocks("   \n  "))
        assertEquals(emptyList(), synopsisToBlocks("<p class=\"x\"> </p><br/><div>&nbsp;</div>"))
    }

    @Test
    fun `splits Standard Ebooks paragraphs and drops their attributes`() {
        val raw =
            "<p xmlns=\"http://www.w3.org/1999/xhtml\" class=\"se-long-description\">" +
                "<i epub:type=\"se:name.publication.book\">Pride and Prejudice</i> follows " +
                "<a href=\"https://standardebooks.org/x\" class=\"link\">Elizabeth Bennet</a>.</p>\n" +
                "<p class=\"second\">Austen&#8217;s wit <b>shines</b>.</p>"
        val blocks = synopsisToBlocks(raw)
        assertEquals(listOf("Pride and Prejudice follows Elizabeth Bennet.", "Austen’s wit shines."), plain(blocks))
        assertEquals(SynopsisSpan("Pride and Prejudice", em = true), blocks[0][0])
        assertTrue(SynopsisSpan("shines", strong = true) in blocks[1])
        assertFalse(Regex("class|href|xmlns|<").containsMatchIn(plain(blocks).joinToString()))
    }

    @Test
    fun `decodes entity soup including double-escaped entities and markup`() {
        assertEquals(listOf("War — and peace & more…"), plain(synopsisToBlocks("War &amp;mdash; and peace &amp;amp; more&hellip;")))
        assertEquals(
            listOf("Uno", "Dos"),
            plain(synopsisToBlocks("&lt;p class=&quot;a&quot;&gt;Uno&lt;/p&gt;&lt;p&gt;Dos&lt;/p&gt;")),
        )
        assertEquals(listOf("5 < 7 — © 1813"), plain(synopsisToBlocks("5 &lt; 7 &#x2014; &copy; 1813")))
    }

    @Test
    fun `keeps nested emphasis and flattens other nesting`() {
        val blocks =
            synopsisToBlocks(
                "<div><div><span style=\"color:red\">A <em>very <strong>bold</strong> claim</em></span></div></div>",
            )
        assertEquals(
            listOf(
                listOf(
                    SynopsisSpan("A "),
                    SynopsisSpan("very ", em = true),
                    SynopsisSpan("bold", em = true, strong = true),
                    SynopsisSpan(" claim", em = true),
                ),
            ),
            blocks,
        )
    }

    @Test
    fun `turns br into breaks and drops scripts, styles and comments`() {
        val raw =
            "Line one<br>Line two<BR />" +
                "<script>alert(\"x\")</script><style>p{color:red}</style><!-- note -->Line three"
        assertEquals(listOf("Line one", "Line two", "Line three"), plain(synopsisToBlocks(raw)))
    }

    @Test
    fun `reads plain text with blank-line paragraphs and leaves markdown literal`() {
        val raw = "First   paragraph\nwraps here.\n\n  \n*Second* paragraph.\r\n\r\nThird."
        assertEquals(listOf("First paragraph wraps here.", "*Second* paragraph.", "Third."), plain(synopsisToBlocks(raw)))
    }

    @Test
    fun `drops an unterminated trailing tag`() {
        assertEquals(listOf("Ends here"), plain(synopsisToBlocks("Ends here <p class=\"cut")))
    }
}
