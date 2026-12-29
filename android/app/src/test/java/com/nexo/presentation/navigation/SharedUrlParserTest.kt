package com.nexo.presentation.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedUrlParserTest {
    @Test
    fun `extracts clean https url from plain share text`() {
        assertEquals(
            "https://example.com/essays/offline",
            SharedUrlParser.extractUrl("https://example.com/essays/offline"),
        )
    }

    @Test
    fun `extracts url embedded in tweet or chrome share text and trims trailing punctuation`() {
        val shared = "Check out this great essay: (https://example.org/post?id=42&ref=share)."
        assertEquals(
            "https://example.org/post?id=42&ref=share",
            SharedUrlParser.extractUrl(shared),
        )
    }

    @Test
    fun `preserves balanced parentheses in wikipedia urls`() {
        val shared = "Interesting read https://en.wikipedia.org/wiki/Rust_(programming_language)!"
        assertEquals(
            "https://en.wikipedia.org/wiki/Rust_(programming_language)",
            SharedUrlParser.extractUrl(shared),
        )
    }

    @Test
    fun `auto-upgrades http urls to https and falls back to subject`() {
        assertEquals(
            "https://blog.example.com/2026/read",
            SharedUrlParser.extractUrl("Read this http://blog.example.com/2026/read"),
        )
        assertEquals(
            "https://news.example.com/story",
            SharedUrlParser.extractUrl(sharedText = "No link here", subject = "https://news.example.com/story"),
        )
    }

    @Test
    fun `returns null when shared payload has no valid http or https url`() {
        assertNull(SharedUrlParser.extractUrl("Just a plain text note without any link"))
        assertNull(SharedUrlParser.extractUrl("javascript:alert(1)"))
        assertNull(SharedUrlParser.extractUrl("file:///sdcard/Download/book.epub"))
        assertNull(SharedUrlParser.extractUrl(null, null))
    }

    @Test
    fun `shared article requests delivers pending url at most once`() {
        SharedArticleRequests.consume()
        SharedArticleRequests.request("https://example.com/one")
        assertEquals("https://example.com/one", SharedArticleRequests.pending.value)
        assertEquals("https://example.com/one", SharedArticleRequests.consume())
        assertNull(SharedArticleRequests.consume())
    }
}
