package com.nexo.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebArticleMetadataTest {
    private fun baseBook(
        sourceAddonId: String? = null,
        sourceItemId: String? = null,
        tags: String? = null,
    ): Book =
        Book(
            id = "book-1",
            title = "Sample",
            author = "Ada",
            coverPath = null,
            filePath = "/books/sample.epub",
            format = "epub",
            updatedAtEpochMillis = 1L,
            sourceAddonId = sourceAddonId,
            sourceItemId = sourceItemId,
            tags = tags,
        )

    @Test
    fun `estimates reading minutes at 200 wpm with ceiling and minimum 1`() {
        assertNull(estimateReadMinutesFromWordCount(0))
        assertNull(estimateReadMinutesFromWordCount(-10))
        assertEquals(1, estimateReadMinutesFromWordCount(1))
        assertEquals(1, estimateReadMinutesFromWordCount(200))
        assertEquals(2, estimateReadMinutesFromWordCount(201))
        assertEquals(5, estimateReadMinutesFromWordCount(950))

        assertNull(estimateReadMinutesFromText("   \n\t "))
        assertEquals(1, estimateReadMinutesFromText("short essay"))
        assertEquals(3, estimateReadMinutesFromText((1..450).joinToString(" ") { "word" }))
        assertEquals("~4 min", formatEstimatedReadMinutes(4))
    }

    @Test
    fun `encodes and decodes web article provenance, source url, domain, and read minutes`() {
        assertEquals("web-article:7", encodeWebArticleSourceAddonId(7))
        assertEquals("web-article", encodeWebArticleSourceAddonId(null))
        assertEquals("web-article", encodeWebArticleSourceAddonId(0))

        val article =
            baseBook(
                sourceAddonId = encodeWebArticleSourceAddonId(6),
                sourceItemId = "https://www.journal.example.com/posts/offline-reading",
            )
        assertTrue(article.isWebArticle())
        assertEquals(6, article.estimatedReadMinutes())
        assertEquals("https://www.journal.example.com/posts/offline-reading", article.webArticleSourceUrl())
        assertEquals("journal.example.com", article.webArticleSourceDomain())

        val taggedArticle = baseBook(tags = "essays, web-article")
        assertTrue(taggedArticle.isWebArticle())
        assertNull(taggedArticle.estimatedReadMinutes())

        val normalBook = baseBook(sourceAddonId = "gutenberg", sourceItemId = "gutenberg:1342")
        assertFalse(normalBook.isWebArticle())
        assertNull(normalBook.webArticleSourceUrl())
        assertNull(normalBook.estimatedReadMinutes())
    }

    @Test
    fun `safeHttpsUrlOrNull accepts https only and rejects unsafe schemes`() {
        assertEquals("https://example.com/post", safeHttpsUrlOrNull("  https://example.com/post "))
        assertNull(safeHttpsUrlOrNull("http://example.com/post"))
        assertNull(safeHttpsUrlOrNull("javascript:alert(1)"))
        assertNull(safeHttpsUrlOrNull("file:///etc/passwd"))
        assertNull(safeHttpsUrlOrNull("intent://evil"))
        assertNull(safeHttpsUrlOrNull("https://example.com/with space"))
        assertNull(safeHttpsUrlOrNull(null))
    }
}
