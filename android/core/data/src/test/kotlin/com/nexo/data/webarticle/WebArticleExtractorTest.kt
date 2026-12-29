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
}
