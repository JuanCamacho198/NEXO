package com.nexo.data.webarticle

import com.nexo.domain.webarticle.WebArticleErrorCode
import com.nexo.domain.webarticle.WebArticleException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebArticleExtractorTest {
    private fun loadFixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("web_articles/$name")) {
            "Missing fixture web_articles/$name"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }

    @Test
    fun `extracts json-ld metadata, prunes boilerplate, and resolves relative urls`() {
        val html = loadFixture("blog_post_jsonld.html")
        val extracted = WebArticleExtractor.extract(html, "https://journal.example.com/posts/offline-reading")

        assertEquals("Why Offline Reading Matters", extracted.title)
        assertEquals("Ada Lovelace", extracted.author)
        assertEquals("Deep Reading Journal", extracted.siteName)
        assertEquals("en", extracted.language)
        assertEquals("2026-04-12", extracted.publishedDate)
        assertEquals("Long-form essays deserve a distraction-free reading environment.", extracted.description)
        assertEquals("https://journal.example.com/images/hero-cover.png", extracted.coverImageUrl)

        assertTrue(extracted.bodyXhtml.contains("Designing for Sustained Attention"))
        assertTrue(extracted.bodyXhtml.contains("https://journal.example.com/references/epub3"))
        assertTrue(extracted.bodyXhtml.contains("https://journal.example.com/assets/diagram.png"))
        assertEquals(listOf("https://journal.example.com/assets/diagram.png"), extracted.imageUrls)

        // Boilerplate, ads, scripts, comments, nav, and footer must be pruned.
        assertFalse(extracted.bodyXhtml.contains("Join 50,000 readers"))
        assertFalse(extracted.bodyXhtml.contains("First comment"))
        assertFalse(extracted.bodyXhtml.contains("Trending Links"))
        assertFalse(extracted.bodyXhtml.contains("alert('xss')"))
        assertFalse(extracted.bodyXhtml.contains("Copyright 2026"))
    }

    @Test
    fun `extracts open graph metadata and lazy-loaded data-src images for spanish article`() {
        val html = loadFixture("news_article_og.html")
        val extracted = WebArticleExtractor.extract(html, "https://revista.example.es/cultura/bibliotecas")

        assertEquals("La arquitectura de las bibliotecas digitales", extracted.title)
        assertEquals("Elena Morales", extracted.author)
        assertEquals("Revista Lectura", extracted.siteName)
        assertEquals("es", extracted.language)
        assertEquals("2026-03-01", extracted.publishedDate)
        assertEquals("https://cdn.revista.example/covers/biblio.jpg", extracted.coverImageUrl)
        assertEquals(listOf("https://revista.example.es/media/estanteria.webp"), extracted.imageUrls)

        assertTrue(extracted.bodyXhtml.contains("Conservación y formatos abiertos"))
        assertFalse(extracted.bodyXhtml.contains("Compra nuestra suscripción anual"))
        assertFalse(extracted.bodyXhtml.contains("Otro artículo 1"))
    }

    @Test
    fun `throws NO_READABLE_CONTENT for empty spa shell`() {
        val html = loadFixture("empty_spa_shell.html")
        try {
            WebArticleExtractor.extract(html, "https://app.example.com/shell")
            throw AssertionError("Expected WebArticleException")
        } catch (err: WebArticleException) {
            assertEquals(WebArticleErrorCode.NO_READABLE_CONTENT, err.code)
        }
    }

    @Test
    fun `falls back to JSON-LD articleBody when SPA DOM content is empty or under 150 chars`() {
        val bodyParagraph1 =
            "Single-page newsrooms frequently hydrate their article DOM on the client, " +
                "leaving the initial HTML shell nearly empty for lightweight HTTP fetchers."
        val bodyParagraph2 =
            "Fortunately, structured Schema.org JSON-LD blocks embed the complete articleBody " +
                "for search engines and offline readers to extract cleanly."
        val spaHtml =
            """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <title>SPA Newsroom Essay</title>
              <script type="application/ld+json">
                {
                  "@context": "https://schema.org",
                  "@type": "NewsArticle",
                  "headline": "Resilient Offline Reading for SPA Sites",
                  "author": { "@type": "Person", "name": "Grace Hopper" },
                  "publisher": { "@type": "Organization", "name": "Systems Weekly" },
                  "articleBody": "$bodyParagraph1\n\n$bodyParagraph2"
                }
              </script>
            </head>
            <body>
              <div id="root"><p>Loading article…</p></div>
            </body>
            </html>
            """.trimIndent()

        val extracted = WebArticleExtractor.extract(spaHtml, "https://news.example.com/spa-essay")

        assertEquals("Resilient Offline Reading for SPA Sites", extracted.title)
        assertEquals("Grace Hopper", extracted.author)
        assertEquals("Systems Weekly", extracted.siteName)
        assertTrue(extracted.bodyXhtml.contains("Single-page newsrooms frequently hydrate"))
        assertTrue(extracted.bodyXhtml.contains("structured Schema.org JSON-LD blocks"))
        assertTrue(extracted.textLength >= WebArticleExtractor.MIN_ARTICLE_TEXT_CHARS)
        assertTrue(extracted.wordCount >= 30)
        assertEquals(1, extracted.estimatedReadMinutes)
    }

    @Test
    fun `findAmpHtmlUrl resolves relative amphtml link and ignores self or unsafe links`() {
        val htmlWithAmp =
            """
            <html>
              <head>
                <link rel="amphtml" href="/amp/story-42" />
              </head>
              <body><div id="app"></div></body>
            </html>
            """.trimIndent()

        assertEquals(
            "https://news.example.com/amp/story-42",
            WebArticleExtractor.findAmpHtmlUrl(htmlWithAmp, "https://news.example.com/story-42"),
        )

        val htmlWithUnsafeAmp =
            """
            <html><head><link rel="amphtml" href="javascript:alert(1)" /></head><body></body></html>
            """.trimIndent()
        assertEquals(
            null,
            WebArticleExtractor.findAmpHtmlUrl(htmlWithUnsafeAmp, "https://news.example.com/story-42"),
        )
    }

    @Test
    fun `prefers main h1 over earlier site header h1 in mdBook layout`() {
        val mdBookHtml =
            """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <title>What Is Ownership? - The Rust Programming Language</title>
            </head>
            <body>
              <div id="menu-bar" class="menu-bar">
                <h1 class="menu-title">The Rust Programming Language</h1>
              </div>
              <div id="content" class="content">
                <main>
                  <h1><a class="header" href="#what-is-ownership">What Is Ownership?</a></h1>
                  <p>
                    Ownership is Rust's most unique feature and has deep implications for the rest of
                    the language. It enables Rust to make memory safety guarantees without needing a
                    garbage collector, so it is important to understand how ownership works.
                  </p>
                  <p>
                    In this chapter, we will talk about ownership as well as several related features:
                    borrowing, slices, and how Rust lays data out in memory.
                  </p>
                </main>
              </div>
            </body>
            </html>
            """.trimIndent()

        val extracted =
            WebArticleExtractor.extract(
                mdBookHtml,
                "https://doc.rust-lang.org/book/ch04-01-what-is-ownership.html",
            )

        assertEquals("What Is Ownership?", extracted.title)
    }

    @Test
    fun `prefers article h1 over earlier main h1 and ignores blank headings`() {
        val html =
            """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <title>Docs</title>
            </head>
            <body>
              <header><h1>Site Banner Title</h1></header>
              <main>
                <h1>Documentation Portal</h1>
                <article>
                  <h1>   </h1>
                  <h1>Deep Dive Into Lifetimes</h1>
                  <p>
                    Lifetimes are another kind of generic that we have already been using in Rust.
                    Rather than ensuring that a type has the behavior we want, lifetimes ensure that
                    references are valid as long as we need them to be across function boundaries.
                  </p>
                </article>
              </main>
            </body>
            </html>
            """.trimIndent()

        val extracted = WebArticleExtractor.extract(html, "https://docs.example.com/lifetimes")

        assertEquals("Deep Dive Into Lifetimes", extracted.title)
    }
}
