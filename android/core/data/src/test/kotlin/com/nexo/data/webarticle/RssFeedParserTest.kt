package com.nexo.data.webarticle

import com.nexo.domain.webarticle.RssFeedErrorCode
import com.nexo.domain.webarticle.RssFeedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RssFeedParserTest {
    @Test
    fun `parses RSS 2_0 feed with items, dc creator, CDATA summaries, and deduplicates links`() {
        val rssXml =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:dc="http://purl.org/dc/elements/1.1/">
              <channel>
                <title>Deep Reading Substack</title>
                <link>https://deepreading.substack.com</link>
                <description><![CDATA[<p>Weekly essays on <b>focus</b> and books.</p>]]></description>
                <item>
                  <title>Designing Calm Digital Libraries</title>
                  <link>http://deepreading.substack.com/p/calm-libraries</link>
                  <guid>post-1</guid>
                  <pubDate>Mon, 20 Apr 2026 09:00:00 GMT</pubDate>
                  <dc:creator>Ada Lovelace</dc:creator>
                  <description><![CDATA[<p>Why slow reading matters in 2026.</p>]]></description>
                </item>
                <item>
                  <title>Duplicate Entry</title>
                  <link>https://deepreading.substack.com/p/calm-libraries</link>
                  <guid>post-1-dup</guid>
                </item>
                <item>
                  <title>Unsafe Link</title>
                  <link>javascript:alert(1)</link>
                  <guid>bad-1</guid>
                </item>
                <item>
                  <title>Relative Post Link</title>
                  <link>/p/second-essay</link>
                  <author>Grace Hopper</author>
                </item>
              </channel>
            </rss>
            """.trimIndent()

        val feed = RssFeedParser.parse(rssXml, "https://deepreading.substack.com/feed")

        assertEquals("Deep Reading Substack", feed.title)
        assertEquals("https://deepreading.substack.com", feed.siteUrl)
        assertEquals("Weekly essays on focus and books.", feed.description)
        assertEquals(2, feed.entries.size)

        val first = feed.entries[0]
        assertEquals("post-1", first.id)
        assertEquals("Designing Calm Digital Libraries", first.title)
        assertEquals("https://deepreading.substack.com/p/calm-libraries", first.url)
        assertEquals("Ada Lovelace", first.author)
        assertEquals("Mon, 20 Apr 2026 09:00:00 GMT", first.publishedAt)
        assertEquals("Why slow reading matters in 2026.", first.summary)

        val second = feed.entries[1]
        assertEquals("https://deepreading.substack.com/p/second-essay", second.url)
        assertEquals("Grace Hopper", second.author)
    }

    @Test
    fun `parses Atom 1_0 feed with alternate links, authors, and summaries`() {
        val atomXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Engineering Notes</title>
              <subtitle>Systems &amp; compilers</subtitle>
              <link rel="self" href="https://notes.example.com/atom.xml"/>
              <link rel="alternate" href="https://notes.example.com/"/>
              <entry>
                <id>urn:uuid:1111</id>
                <title>Offline EPUB Architecture</title>
                <link rel="alternate" href="/posts/offline-epub"/>
                <published>2026-04-18T12:00:00Z</published>
                <author>
                  <name>Elena Morales</name>
                </author>
                <summary type="html">&lt;p&gt;Packaging articles into clean EPUB 3.&lt;/p&gt;</summary>
              </entry>
            </feed>
            """.trimIndent()

        val feed = RssFeedParser.parse(atomXml, "https://notes.example.com/atom.xml")

        assertEquals("Engineering Notes", feed.title)
        assertEquals("https://notes.example.com/", feed.siteUrl)
        assertEquals("Systems & compilers", feed.description)
        assertEquals(1, feed.entries.size)

        val entry = feed.entries.first()
        assertEquals("urn:uuid:1111", entry.id)
        assertEquals("Offline EPUB Architecture", entry.title)
        assertEquals("https://notes.example.com/posts/offline-epub", entry.url)
        assertEquals("Elena Morales", entry.author)
        assertEquals("2026-04-18T12:00:00Z", entry.publishedAt)
        assertEquals("Packaging articles into clean EPUB 3.", entry.summary)
    }

    @Test
    fun `discovers alternate rss or atom feed link from blog html and rejects malformed xml`() {
        val blogHtml =
            """
            <html>
              <head>
                <link rel="alternate" type="application/rss+xml" title="RSS" href="/feed.xml" />
              </head>
              <body>Hello</body>
            </html>
            """.trimIndent()

        assertEquals(
            "https://blog.example.com/feed.xml",
            RssFeedParser.discoverFeedUrlFromHtml(blogHtml, "https://blog.example.com/"),
        )
        assertNull(RssFeedParser.discoverFeedUrlFromHtml("<html><body>No feed</body></html>", "https://blog.example.com/"))

        try {
            RssFeedParser.parse("<html><body>Not a feed</body></html>", "https://blog.example.com/")
            throw AssertionError("Expected PARSE_ERROR")
        } catch (err: RssFeedException) {
            assertEquals(RssFeedErrorCode.PARSE_ERROR, err.code)
        }

        try {
            RssFeedParser.parse("", "https://blog.example.com/feed.xml")
            throw AssertionError("Expected PARSE_ERROR on empty input")
        } catch (err: RssFeedException) {
            assertTrue(err.code == RssFeedErrorCode.PARSE_ERROR)
        }
    }
}
