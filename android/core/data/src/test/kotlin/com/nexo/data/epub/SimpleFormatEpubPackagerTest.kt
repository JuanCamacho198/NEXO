package com.nexo.data.epub

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class SimpleFormatEpubPackagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val parser = ZipEpubParserService()

    @Test
    fun `txt utf8 with multiple chapters splits chapters and parses cleanly`() =
        runBlocking {
            val padding = "Este es un párrafo narrativo suficientemente largo para representar el cuerpo real de un capítulo completo en una novela."
            val content =
                "\uFEFFPrefacio corto.\r\n\r\n" +
                    "Capítulo 1: El Comienzo\r\n\r\n" +
                    "Primera línea.\r\nSegunda línea.\r\n\r\n" +
                    "$padding\r\n\r\n" +
                    "Capítulo 2: El Final\r\n\r\n" +
                    "Texto con <caracteres> & \"comillas\".\r\n\r\n" +
                    padding

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = content.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "Mi Novela",
                )

            assertValidEpubZipStructure(epubBytes)

            val entries = readAllEntries(epubBytes)
            assertTrue(entries.containsKey("OEBPS/ch001.xhtml"))
            assertTrue(entries.containsKey("OEBPS/ch002.xhtml"))
            assertTrue(entries.containsKey("OEBPS/ch003.xhtml"))
            assertTrue(entries.getValue("OEBPS/ch002.xhtml").contains("Primera línea.<br/>"))
            assertTrue(entries.getValue("OEBPS/ch003.xhtml").contains("&lt;caracteres&gt; &amp;"))
            assertTrue(entries.getValue("OEBPS/nav.xhtml").contains("Capítulo 1: El Comienzo"))
            assertTrue(entries.getValue("OEBPS/toc.ncx").contains("Capítulo 2: El Final"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("Mi Novela", metadata.title)
            assertEquals("en", metadata.language)
            assertEquals(3, metadata.chapterCount)
            assertNotNull(metadata.estimatedPageCount)
        }

    @Test
    fun `txt rejects false positive prose lines starting with chapter keywords`() =
        runBlocking {
            val content =
                """
                Parte del problema era que nadie esperaba la tormenta.

                Chapter notes, continued;

                Part of the reason we stayed was the quiet harbor.
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = content.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "Essay",
                )

            assertValidEpubZipStructure(epubBytes)
            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals(1, metadata.chapterCount)
        }

    @Test
    fun `txt detects setext underlined headings as tier 3 fallback`() =
        runBlocking {
            val content =
                """
                The First Journey
                =================

                We departed at dawn with a fair wind.

                The Return Home
                ---------------

                By autumn the harbor lights appeared again.
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = content.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "Voyage",
                )

            assertValidEpubZipStructure(epubBytes)
            val entries = readAllEntries(epubBytes)
            assertFalse(entries.getValue("OEBPS/ch001.xhtml").contains("==="))
            assertTrue(entries.getValue("OEBPS/nav.xhtml").contains("The First Journey"))
            assertTrue(entries.getValue("OEBPS/nav.xhtml").contains("The Return Home"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals(2, metadata.chapterCount)
        }

    @Test
    fun `txt detects bare roman numerals as tier 4 when body is substantial`() =
        runBlocking {
            val bodyParagraph = "A".repeat(120)
            val content =
                """
                I

                $bodyParagraph

                II

                $bodyParagraph
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = content.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "Roman Book",
                )

            assertValidEpubZipStructure(epubBytes)
            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals(2, metadata.chapterCount)
        }

    @Test
    fun `txt rejects bare roman numerals when average body is too short`() =
        runBlocking {
            val content =
                """
                I

                Short item.

                II

                Another short item.
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = content.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "List",
                )

            assertValidEpubZipStructure(epubBytes)
            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals(1, metadata.chapterCount)
        }

    @Test
    fun `txt detects cjk chapter headings`() =
        runBlocking {
            val cjkBody = "这是一段足够长的正文内容，用来模拟真实小说章节的段落长度，确保章节检测器不会将其误判为目录条目。".repeat(3)
            val content =
                """
                第一章 序幕

                $cjkBody

                第二章 启程

                $cjkBody
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = content.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "小说",
                )

            assertValidEpubZipStructure(epubBytes)
            val entries = readAllEntries(epubBytes)
            assertTrue(entries.getValue("OEBPS/nav.xhtml").contains("第一章 序幕"))
            assertTrue(entries.getValue("OEBPS/nav.xhtml").contains("第二章 启程"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals(2, metadata.chapterCount)
        }

    @Test
    fun `txt detects chapters across french german russian and korean without language dictionaries`() =
        runBlocking {
            val body = "Narrative paragraph with enough prose to comfortably exceed the minimum average body length for a real chapter section."

            // French (Arabic numerals)
            val french =
                """
                Chapitre 1: L'Aube

                $body

                Chapitre 2: Le Voyage

                $body

                Chapitre 3: Le Retour

                $body
                """.trimIndent()
            val frenchEpub = SimpleFormatEpubPackager.packageToBytes(french.toByteArray(Charsets.UTF_8), SimpleBookFormat.TXT, "Roman")
            assertValidEpubZipStructure(frenchEpub)
            assertEquals(3, parser.extractMetadata(ByteArrayInputStream(frenchEpub)).getOrThrow().chapterCount)
            val frenchNav = readAllEntries(frenchEpub).getValue("OEBPS/nav.xhtml")
            assertTrue(frenchNav.contains("Chapitre 1: L'Aube"))
            assertTrue(frenchNav.contains("Chapitre 3: Le Retour"))

            // German (Roman numerals)
            val german =
                """
                Kapitel I — Anfang

                $body

                Kapitel II — Mitte

                $body
                """.trimIndent()
            val germanEpub = SimpleFormatEpubPackager.packageToBytes(german.toByteArray(Charsets.UTF_8), SimpleBookFormat.TXT, "Buch")
            assertValidEpubZipStructure(germanEpub)
            assertEquals(2, parser.extractMetadata(ByteArrayInputStream(germanEpub)).getOrThrow().chapterCount)
            val germanNav = readAllEntries(germanEpub).getValue("OEBPS/nav.xhtml")
            assertTrue(germanNav.contains("Kapitel I — Anfang"))
            assertTrue(germanNav.contains("Kapitel II — Mitte"))

            // Russian (Cyrillic script)
            val russian =
                """
                Глава 1. Начало

                $body

                Глава 2. Продолжение

                $body
                """.trimIndent()
            val russianEpub = SimpleFormatEpubPackager.packageToBytes(russian.toByteArray(Charsets.UTF_8), SimpleBookFormat.TXT, "Книга")
            assertValidEpubZipStructure(russianEpub)
            assertEquals(2, parser.extractMetadata(ByteArrayInputStream(russianEpub)).getOrThrow().chapterCount)
            val russianNav = readAllEntries(russianEpub).getValue("OEBPS/nav.xhtml")
            assertTrue(russianNav.contains("Глава 1. Начало"))
            assertTrue(russianNav.contains("Глава 2. Продолжение"))

            // Korean (Hangul enclosed numeral template)
            val korean =
                """
                제1장 서막

                $body

                제2장 여정

                $body
                """.trimIndent()
            val koreanEpub = SimpleFormatEpubPackager.packageToBytes(korean.toByteArray(Charsets.UTF_8), SimpleBookFormat.TXT, "소설")
            assertValidEpubZipStructure(koreanEpub)
            assertEquals(2, parser.extractMetadata(ByteArrayInputStream(koreanEpub)).getOrThrow().chapterCount)
            val koreanNav = readAllEntries(koreanEpub).getValue("OEBPS/nav.xhtml")
            assertTrue(koreanNav.contains("제1장 서막"))
            assertTrue(koreanNav.contains("제2장 여정"))
        }

    @Test
    fun `txt rejects toc lists with short average body and non-monotonic sequences`() =
        runBlocking {
            val tocOnly =
                """
                Chapitre 1: Intro

                Page 1.

                Chapitre 2: Middle

                Page 12.

                Chapitre 3: End

                Page 24.
                """.trimIndent()
            val tocEpub = SimpleFormatEpubPackager.packageToBytes(tocOnly.toByteArray(Charsets.UTF_8), SimpleBookFormat.TXT, "TOC")
            assertValidEpubZipStructure(tocEpub)
            assertEquals(1, parser.extractMetadata(ByteArrayInputStream(tocEpub)).getOrThrow().chapterCount)

            val body = "A".repeat(140)
            val nonMonotonic =
                """
                Chapter 3

                $body

                Chapter 1

                $body
                """.trimIndent()
            val nonMonoEpub = SimpleFormatEpubPackager.packageToBytes(nonMonotonic.toByteArray(Charsets.UTF_8), SimpleBookFormat.TXT, "OutOfOrder")
            assertValidEpubZipStructure(nonMonoEpub)
            assertEquals(1, parser.extractMetadata(ByteArrayInputStream(nonMonoEpub)).getOrThrow().chapterCount)
        }

    @Test
    fun `txt chunks large chapterless text on paragraph boundaries`() =
        runBlocking {
            val paragraph = "Lorem ipsum dolor sit amet, consectetur adipiscing elit. ".repeat(20)
            val largeText = List(100) { paragraph }.joinToString("\n\n")
            assertTrue("Test input must exceed 50,000 chars", largeText.length > 50_000)

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = largeText.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "Big Essay",
                )

            assertValidEpubZipStructure(epubBytes)
            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertTrue("Expected multiple chunks, got ${metadata.chapterCount}", metadata.chapterCount >= 2)
            val nav = readAllEntries(epubBytes).getValue("OEBPS/nav.xhtml")
            assertTrue(nav.contains("Big Essay (1)"))
            assertTrue(nav.contains("Big Essay (2)"))
        }

    @Test
    fun `txt falls back to windows-1252 when bytes are not valid utf8`() =
        runBlocking {
            val win1252 = Charset.forName("windows-1252")
            val content = "Canción de otoño — “café” y niño."
            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = content.toByteArray(win1252),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "Poema",
                )

            assertValidEpubZipStructure(epubBytes)
            val chapter = readAllEntries(epubBytes).getValue("OEBPS/ch001.xhtml")
            assertTrue(chapter.contains("Canción de otoño — “café” y niño."))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("Poema", metadata.title)
            assertEquals(1, metadata.chapterCount)
        }

    @Test
    fun `markdown with frontmatter and gfm elements builds metadata and toc via commonmark`() =
        runBlocking {
            val md =
                """
                ---
                title: "Engineering Handbook"
                author: Ada Lovelace
                lang: es
                description: Guía técnica de referencia.
                ---

                # Introducción

                Texto con **negrita**, *cursiva*, ~~tachado~~, `código <inline>` y [enlace](https://example.com).

                > Una cita memorable.

                ## Tabla de Datos

                | Clave | Valor |
                | --- | --- |
                | A | 1 |
                | B | 2 |

                ### Lista y Código

                - Uno
                - Dos

                1. Primero
                2. Segundo

                ```kotlin
                val x = 1 < 2 && 3 > 2
                ```

                ---
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = md.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.MARKDOWN,
                    fallbackTitle = "fallback",
                )

            assertValidEpubZipStructure(epubBytes)

            val entries = readAllEntries(epubBytes)
            val chapter = entries.getValue("OEBPS/ch001.xhtml")
            assertTrue(chapter.contains("""<h1 id="h-1">Introducción</h1>"""))
            assertTrue(chapter.contains("<strong>negrita</strong>"))
            assertTrue(chapter.contains("<em>cursiva</em>"))
            assertTrue(chapter.contains("<del>tachado</del>"))
            assertTrue(chapter.contains("<code>código &lt;inline&gt;</code>"))
            assertTrue(chapter.contains("""<a href="https://example.com">enlace</a>"""))
            assertTrue(chapter.contains("<blockquote>"))
            assertTrue(chapter.contains("<table>"))
            assertTrue(chapter.contains("<ul>"))
            assertTrue(chapter.contains("<ol>"))
            assertTrue(chapter.contains("""<pre><code class="language-kotlin">"""))
            assertTrue(chapter.contains("<hr />") || chapter.contains("<hr/>"))

            val nav = entries.getValue("OEBPS/nav.xhtml")
            assertTrue(nav.contains("""href="ch001.xhtml#h-1""""))
            assertTrue(nav.contains("""href="ch001.xhtml#h-2""""))
            assertTrue(nav.contains("""href="ch001.xhtml#h-3""""))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("Engineering Handbook", metadata.title)
            assertEquals("Ada Lovelace", metadata.author)
            assertEquals("es", metadata.language)
            assertEquals("Guía técnica de referencia.", metadata.description)
            assertEquals(1, metadata.chapterCount)
        }

    @Test
    fun `markdown without frontmatter uses first h1 as title`() =
        runBlocking {
            val md = "# My Markdown Title\n\nParagraph text."
            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = md.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.MARKDOWN,
                    fallbackTitle = "filename_stem",
                )

            assertValidEpubZipStructure(epubBytes)
            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("My Markdown Title", metadata.title)
        }

    @Test
    fun `html handles messy real-world html5 sanitizes unsafe tags and produces strict xhtml via jsoup`() =
        runBlocking {
            val html =
                """
                <!DOCTYPE html>
                <html lang="fr">
                <head>
                  <title>Les Mis&eacute;rables</title>
                  <meta name="author" content="Victor Hugo">
                  <meta name="description" content="Roman historique &mdash; 1862">
                  <style>body { color: red; }</style>
                </head>
                <body>
                  <script>alert("xss")</script>
                  <h1>Chapitre Premier</h1>
                  <p onclick="evil()">Unclosed paragraph with&nbsp;&mdash; &ldquo;monde&rdquo; &amp; amis.<br>Ligne 2
                  <ul>
                    <li>Unclosed item 1
                    <li>Unclosed item 2
                  </ul>
                  <hr>
                  <img src="pic.png" alt="img">
                  <a href="javascript:alert(1)">Bad link</a>
                  <iframe src="https://evil.test"></iframe>
                  <h2 id="existing-id">Section Deux</h2>
                  <p>Text with stray & ampersand &copy; 1862.</p>
                </body>
                </html>
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = html.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.HTML,
                    fallbackTitle = "fallback",
                )

            assertValidEpubZipStructure(epubBytes)

            val entries = readAllEntries(epubBytes)
            val chapter = entries.getValue("OEBPS/ch001.xhtml")
            assertFalse(chapter.contains("<script"))
            assertFalse(chapter.contains("<style"))
            assertFalse(chapter.contains("<iframe"))
            assertFalse(chapter.contains("onclick"))
            assertFalse(chapter.contains("javascript:"))
            assertFalse(chapter.contains("&nbsp;"))
            assertFalse(chapter.contains("&mdash;"))
            assertTrue(chapter.contains("""<h1 id="h-1">Chapitre Premier</h1>"""))
            assertTrue(chapter.contains("""<h2 id="existing-id">Section Deux</h2>"""))

            val nav = entries.getValue("OEBPS/nav.xhtml")
            assertTrue(nav.contains("""href="ch001.xhtml#h-1""""))
            assertTrue(nav.contains("""href="ch001.xhtml#existing-id""""))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("Les Misérables", metadata.title)
            assertEquals("Victor Hugo", metadata.author)
            assertEquals("fr", metadata.language)
            assertEquals("Roman historique — 1862", metadata.description)
            assertEquals(1, metadata.chapterCount)
        }

    @Test
    fun `txt strips project gutenberg boilerplate and extracts metadata`() =
        runBlocking {
            val content =
                """
                The Project Gutenberg eBook of Pride and Prejudice

                Title: Pride and Prejudice
                Author: Jane Austen
                Language: English

                *** START OF THE PROJECT GUTENBERG EBOOK PRIDE AND PREJUDICE ***

                Chapter 1

                It is a truth universally acknowledged, that a single man in possession of a good fortune, must be in want of a wife.

                Chapter 2

                Mr. Bennet was among the earliest of those who waited on Mr. Bingley. He had always intended to visit him, though to the last always assuring his wife that he should not go.

                *** END OF THE PROJECT GUTENBERG EBOOK PRIDE AND PREJUDICE ***

                End of Project Gutenberg legal license footer.
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = content.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "pg1342",
                )

            assertValidEpubZipStructure(epubBytes)
            val entries = readAllEntries(epubBytes)
            val allChaptersText =
                entries
                    .filterKeys { it.startsWith("OEBPS/ch") }
                    .values
                    .joinToString("\n")
            assertFalse(allChaptersText.contains("The Project Gutenberg eBook"))
            assertFalse(allChaptersText.contains("legal license footer"))
            assertTrue(allChaptersText.contains("truth universally acknowledged"))
            assertTrue(allChaptersText.contains("Mr. Bennet was among"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("Pride and Prejudice", metadata.title)
            assertEquals("Jane Austen", metadata.author)
            assertEquals("en", metadata.language)
            assertEquals(2, metadata.chapterCount)
        }

    @Test
    fun `txt reflows hard-wrapped prose while preserving dialogue poetry and indented lines`() =
        runBlocking {
            val content =
                """
                The afternoon light drifted slowly across the stone courtyard as the
                travelers gathered their satchels near the iron gate and listened to
                the distant bells ringing from the hill above the quiet river valley
                while the last carriages rolled past the old market square toward the
                harbor road.

                She turned toward the doorway and waited for an answer from the dark
                corridor beyond the wooden stairs.
                —Did you hear the footsteps?
                —Only the wind against the shutters.

                  Roses are red,
                  Violets are blue,
                  The ink has dried,
                  And so have you.
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = content.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "Wrapped Novel",
                )

            assertValidEpubZipStructure(epubBytes)
            val chapter = readAllEntries(epubBytes).getValue("OEBPS/ch001.xhtml")
            // Hard-wrapped prose lines are joined with a single space, not <br/>
            assertTrue(
                chapter.contains(
                    "across the stone courtyard as the travelers gathered their satchels near the iron gate and listened to the distant bells",
                ),
            )
            // Dialogue lines keep <br/>
            assertTrue(chapter.contains("stairs.<br/>\n—Did you hear the footsteps?<br/>\n—Only the wind against the shutters."))
            // Indented/short poetry lines keep <br/>
            assertTrue(chapter.contains("  Roses are red,<br/>\n  Violets are blue,<br/>\n  The ink has dried,<br/>\n  And so have you."))
        }

    @Test
    fun `txt converts scene break markers to hr scene-break with stylesheet rule`() =
        runBlocking {
            val content =
                """
                First scene paragraph.

                ***

                Second scene paragraph.

                * * *

                Third scene paragraph.

                ---

                Fourth scene paragraph.

                ~~~

                Fifth scene paragraph.
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = content.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "Scenes",
                )

            assertValidEpubZipStructure(epubBytes)
            val entries = readAllEntries(epubBytes)
            val chapter = entries.getValue("OEBPS/ch001.xhtml")
            val breakCount = Regex("""<hr class="scene-break"/>""").findAll(chapter).count()
            assertEquals(4, breakCount)
            assertTrue(entries.getValue("OEBPS/style.css").contains("hr.scene-break"))
        }

    @Test
    fun `markdown splits multiple top-level h1 headings into separate spine chapters with accurate toc hrefs`() =
        runBlocking {
            val md =
                """
                ---
                title: "Multi-Chapter Guide"
                author: Grace Hopper
                ---

                A short preamble before the first chapter.

                # Chapter One

                Intro text for chapter one.

                ## Section 1.1

                Details in section 1.1.

                ### Deep Note

                Nested note.

                # Chapter Two

                Intro text for chapter two.

                ## Section 2.1

                Details in section 2.1.
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = md.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.MARKDOWN,
                    fallbackTitle = "fallback",
                )

            assertValidEpubZipStructure(epubBytes)
            val entries = readAllEntries(epubBytes)
            assertTrue(entries.containsKey("OEBPS/ch001.xhtml"))
            assertTrue(entries.containsKey("OEBPS/ch002.xhtml"))
            assertTrue(entries.containsKey("OEBPS/ch003.xhtml"))
            assertTrue(entries.getValue("OEBPS/ch001.xhtml").contains("A short preamble"))
            assertTrue(entries.getValue("OEBPS/ch002.xhtml").contains("Chapter One"))
            assertTrue(entries.getValue("OEBPS/ch002.xhtml").contains("Section 1.1"))
            assertFalse(entries.getValue("OEBPS/ch002.xhtml").contains("Chapter Two"))
            assertTrue(entries.getValue("OEBPS/ch003.xhtml").contains("Chapter Two"))
            assertTrue(entries.getValue("OEBPS/ch003.xhtml").contains("Section 2.1"))

            val nav = entries.getValue("OEBPS/nav.xhtml")
            assertTrue(nav.contains("""href="ch001.xhtml">Multi-Chapter Guide</a>"""))
            assertTrue(nav.contains("""href="ch002.xhtml">Chapter One</a>"""))
            assertTrue(nav.contains("""href="ch002.xhtml#h-2">Section 1.1</a>"""))
            assertTrue(nav.contains("""href="ch002.xhtml#h-3">Deep Note</a>"""))
            assertTrue(nav.contains("""href="ch003.xhtml">Chapter Two</a>"""))
            assertTrue(nav.contains("""href="ch003.xhtml#h-2">Section 2.1</a>"""))

            val ncx = entries.getValue("OEBPS/toc.ncx")
            assertTrue(ncx.contains("""src="ch002.xhtml""""))
            assertTrue(ncx.contains("""src="ch002.xhtml#h-2""""))
            assertTrue(ncx.contains("""src="ch003.xhtml""""))
            assertTrue(ncx.contains("""src="ch003.xhtml#h-2""""))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals(3, metadata.chapterCount)
        }

    @Test
    fun `markdown embeds local relative images and data uri images while rejecting path traversal`() =
        runBlocking {
            val baseDir = tempFolder.newFolder("md_book")
            val imagesDir = File(baseDir, "images").apply { mkdirs() }
            val localPng = samplePngBytes("Local Fig")
            File(imagesDir, "fig.png").writeBytes(localPng)

            val outsideFile = File(tempFolder.root, "secret.png").apply { writeBytes(samplePngBytes("Secret")) }
            assertTrue(outsideFile.exists())

            val inlinePng = samplePngBytes("Inline Data")
            val inlineDataUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(inlinePng)}"

            val md =
                """
                # Illustrated Notes

                ![Local Figure](./images/fig.png)

                ![Inline Figure]($inlineDataUri)

                ![Traversal Attempt](../secret.png)
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = md.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.MARKDOWN,
                    fallbackTitle = "Illustrated",
                    baseDir = baseDir,
                )

            assertValidEpubZipStructure(epubBytes)
            val rawEntries = readAllRawEntries(epubBytes)
            assertTrue(rawEntries.containsKey("OEBPS/images/img-001.png"))
            assertTrue(rawEntries.containsKey("OEBPS/images/img-002.png"))
            assertFalse(rawEntries.containsKey("OEBPS/images/img-003.png"))
            assertArrayEquals(localPng, rawEntries.getValue("OEBPS/images/img-001.png"))
            assertArrayEquals(inlinePng, rawEntries.getValue("OEBPS/images/img-002.png"))

            val chapter = String(rawEntries.getValue("OEBPS/ch001.xhtml"), Charsets.UTF_8)
            assertTrue(chapter.contains("""src="images/img-001.png""""))
            assertTrue(chapter.contains("""src="images/img-002.png""""))
            assertFalse(chapter.contains("data:image/png"))

            val opf = String(rawEntries.getValue("OEBPS/content.opf"), Charsets.UTF_8)
            assertTrue(opf.contains("""id="img-001" href="images/img-001.png" media-type="image/png""""))
            assertTrue(opf.contains("""id="img-002" href="images/img-002.png" media-type="image/png""""))
        }

    @Test
    fun `cover extraction from markdown frontmatter and html meta plus automatic png cover fallback`() =
        runBlocking {
            // 1. Markdown frontmatter cover
            val mdDir = tempFolder.newFolder("md_cover_book")
            val customMdCover = samplePngBytes("MD Cover")
            File(mdDir, "cover.png").writeBytes(customMdCover)
            val md =
                """
                ---
                title: "Covered Markdown"
                cover: ./cover.png
                ---

                # Hello

                Body text.
                """.trimIndent()

            val mdEpub =
                SimpleFormatEpubPackager.packageToBytes(
                    input = md.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.MARKDOWN,
                    fallbackTitle = "fallback",
                    baseDir = mdDir,
                )
            assertValidEpubZipStructure(mdEpub)
            val mdMeta = parser.extractMetadata(ByteArrayInputStream(mdEpub)).getOrThrow()
            assertNotNull(mdMeta.coverImageBytes)
            assertArrayEquals(customMdCover, mdMeta.coverImageBytes)

            // 2. HTML og:image data URI cover
            val customHtmlCover = samplePngBytes("HTML Cover")
            val htmlCoverDataUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(customHtmlCover)}"
            val html =
                """
                <!DOCTYPE html>
                <html>
                <head>
                  <title>Covered HTML</title>
                  <meta property="og:image" content="$htmlCoverDataUri">
                </head>
                <body><p>Hello world.</p></body>
                </html>
                """.trimIndent()

            val htmlEpub =
                SimpleFormatEpubPackager.packageToBytes(
                    input = html.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.HTML,
                    fallbackTitle = "fallback",
                )
            assertValidEpubZipStructure(htmlEpub)
            val htmlMeta = parser.extractMetadata(ByteArrayInputStream(htmlEpub)).getOrThrow()
            assertNotNull(htmlMeta.coverImageBytes)
            assertArrayEquals(customHtmlCover, htmlMeta.coverImageBytes)

            // 3. Automatic typographic PNG cover fallback (TXT has no embedded cover)
            val txtEpub =
                SimpleFormatEpubPackager.packageToBytes(
                    input = "Just a plain text story.".toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "Generated Cover Story",
                )
            assertValidEpubZipStructure(txtEpub)
            val txtEntries = readAllRawEntries(txtEpub)
            val opf = String(txtEntries.getValue("OEBPS/content.opf"), Charsets.UTF_8)
            assertTrue(opf.contains("""<meta name="cover" content="cover-image"/>"""))
            assertTrue(
                opf.contains("""<item id="cover-image" href="images/cover.png" media-type="image/png" properties="cover-image"/>"""),
            )

            val txtMeta = parser.extractMetadata(ByteArrayInputStream(txtEpub)).getOrThrow()
            val generatedCover = txtMeta.coverImageBytes
            assertNotNull("Expected automatic PNG cover bytes from ZipEpubParserService", generatedCover)
            assertTrue("Generated cover must start with PNG magic bytes", SimpleFormatCoverGenerator.isValidPng(generatedCover!!))
        }

    @Test
    fun `deterministic dc identifier and nexo source format metadata`() =
        runBlocking {
            val txtBytes = "Same content produces same identifier.".toByteArray(Charsets.UTF_8)
            val firstEpub = SimpleFormatEpubPackager.packageToBytes(txtBytes, SimpleBookFormat.TXT, "Book A")
            val secondEpub = SimpleFormatEpubPackager.packageToBytes(txtBytes, SimpleBookFormat.TXT, "Book A")
            val differentEpub =
                SimpleFormatEpubPackager.packageToBytes(
                    "Different content produces different identifier.".toByteArray(Charsets.UTF_8),
                    SimpleBookFormat.TXT,
                    "Book A",
                )

            val opf1 = readAllEntries(firstEpub).getValue("OEBPS/content.opf")
            val opf2 = readAllEntries(secondEpub).getValue("OEBPS/content.opf")
            val opfDiff = readAllEntries(differentEpub).getValue("OEBPS/content.opf")

            val idRegex = Regex("""<dc:identifier id="bookid">(urn:uuid:[0-9a-f-]+)</dc:identifier>""")
            val id1 = idRegex.find(opf1)?.groupValues?.get(1)
            val id2 = idRegex.find(opf2)?.groupValues?.get(1)
            val idDiff = idRegex.find(opfDiff)?.groupValues?.get(1)

            assertNotNull(id1)
            assertEquals(id1, id2)
            assertNotEquals(id1, idDiff)
            assertTrue(opf1.contains("""<meta name="nexo:source-format" content="txt"/>"""))

            val mdOpf =
                readAllEntries(
                    SimpleFormatEpubPackager.packageToBytes("# Title\n\nHi".toByteArray(), SimpleBookFormat.MARKDOWN, "MD"),
                ).getValue("OEBPS/content.opf")
            assertTrue(mdOpf.contains("""<meta name="nexo:source-format" content="md"/>"""))

            val htmlOpf =
                readAllEntries(
                    SimpleFormatEpubPackager.packageToBytes("<p>Hi</p>".toByteArray(), SimpleBookFormat.HTML, "HTML"),
                ).getValue("OEBPS/content.opf")
            assertTrue(htmlOpf.contains("""<meta name="nexo:source-format" content="html"/>"""))
        }

    @Test
    fun `markdown frontmatter isbn author normalization and filename fallback emit clean opf`() =
        runBlocking {
            val md =
                """
                ---
                title: Designing Data-Intensive Applications
                author: Kleppmann, Martin
                isbn: 978-1-4493-7332-0
                description: "<p>Big ideas &amp; <b>reliable</b> systems.</p>"
                ---

                # Chapter 1

                Distributed systems fundamentals.
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = md.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.MARKDOWN,
                    fallbackTitle = "fallback.md",
                )

            assertValidEpubZipStructure(epubBytes)
            val opf = readAllEntries(epubBytes).getValue("OEBPS/content.opf")
            assertTrue(opf.contains("<dc:identifier>urn:isbn:9781449373320</dc:identifier>"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("Designing Data-Intensive Applications", metadata.title)
            assertEquals("Martin Kleppmann", metadata.author)
            assertEquals("Big ideas & reliable systems.", metadata.description)
            assertEquals("9781449373320", metadata.isbn13)
        }

    @Test
    fun `html meta isbn and txt first-pages scan emit urn isbn and use filename fallback`() =
        runBlocking {
            val html =
                """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <title>Untitled</title>
                  <meta name="isbn" content="0-14-143951-3">
                  <meta name="author" content="Unknown">
                </head>
                <body><p>It is a truth universally acknowledged.</p></body>
                </html>
                """.trimIndent()

            val htmlEpub =
                SimpleFormatEpubPackager.packageToBytes(
                    input = html.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.HTML,
                    fallbackTitle = "[epublibre] Jane Austen - Pride and Prejudice (z-lib.org).html",
                )
            val htmlMeta = parser.extractMetadata(ByteArrayInputStream(htmlEpub)).getOrThrow()
            assertEquals("Pride and Prejudice", htmlMeta.title)
            assertEquals("Jane Austen", htmlMeta.author)
            assertEquals("9780141439518", htmlMeta.isbn13)

            val txt = "Copyright 2008.\nISBN-13: 978-0-14-143951-8\n\nChapter text begins here."
            val txtEpub =
                SimpleFormatEpubPackager.packageToBytes(
                    input = txt.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.TXT,
                    fallbackTitle = "Frank Herbert - Dune (1965) (libgen.li).txt",
                )
            val txtMeta = parser.extractMetadata(ByteArrayInputStream(txtEpub)).getOrThrow()
            assertEquals("Dune", txtMeta.title)
            assertEquals("Frank Herbert", txtMeta.author)
            assertEquals("9780141439518", txtMeta.isbn13)
        }

    @Test
    fun `html strips project gutenberg boilerplate cleans title and extracts dc creator or pg header author`() =
        runBlocking {
            // 1. DC.Creator meta + pipe suffix + boilerplate sections
            val pgHtmlWithDcCreator =
                """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <title>The Project Gutenberg eBook of Pride and Prejudice | Project Gutenberg</title>
                  <meta name="DC.Creator" content="Austen, Jane">
                </head>
                <body>
                  <section id="pg-header" class="pg-boilerplate pgheader">
                    <h2>The Project Gutenberg eBook of Pride and Prejudice</h2>
                    <p>This ebook is for the use of anyone anywhere at no cost.</p>
                    <p><strong>Author</strong>: Ignored Header Author</p>
                  </section>
                  <div class="pg-boilerplate">Extra Gutenberg notice.</div>
                  <h1>Chapter I</h1>
                  <p>It is a truth universally acknowledged, that a single man in possession of a good fortune, must be in want of a wife.</p>
                  <section id="pg-footer" class="pg-boilerplate pgfooter">
                    <p>End of the Project Gutenberg eBook license footer.</p>
                  </section>
                </body>
                </html>
                """.trimIndent()

            val epub1 =
                SimpleFormatEpubPackager.packageToBytes(
                    input = pgHtmlWithDcCreator.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.HTML,
                    fallbackTitle = "pg1342",
                )
            assertValidEpubZipStructure(epub1)
            val chapter1 = readAllEntries(epub1).getValue("OEBPS/ch001.xhtml")
            assertFalse(chapter1.contains("pg-header"))
            assertFalse(chapter1.contains("pg-footer"))
            assertFalse(chapter1.contains("pg-boilerplate"))
            assertFalse(chapter1.contains("use of anyone anywhere"))
            assertFalse(chapter1.contains("Extra Gutenberg notice"))
            assertFalse(chapter1.contains("license footer"))
            assertTrue(chapter1.contains("Chapter I"))
            assertTrue(chapter1.contains("truth universally acknowledged"))

            val meta1 = parser.extractMetadata(ByteArrayInputStream(epub1)).getOrThrow()
            assertEquals("Pride and Prejudice", meta1.title)
            assertEquals("Jane Austen", meta1.author)

            // 2. No author/DC.Creator meta -> falls back to #pg-header Author line + dash suffix
            val pgHtmlWithHeaderAuthor =
                """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <title>Moby-Dick - Project Gutenberg</title>
                </head>
                <body>
                  <div id="pg-header">
                    <p><strong>Title</strong>: Moby-Dick</p>
                    <div id="pg-header-authlist">
                      <p><strong>Author</strong>: Herman Melville</p>
                    </div>
                  </div>
                  <p>Call me Ishmael.</p>
                  <div id="pg-footer"><p>Project Gutenberg footer text.</p></div>
                </body>
                </html>
                """.trimIndent()

            val epub2 =
                SimpleFormatEpubPackager.packageToBytes(
                    input = pgHtmlWithHeaderAuthor.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.HTML,
                    fallbackTitle = "pg2701",
                )
            assertValidEpubZipStructure(epub2)
            val chapter2 = readAllEntries(epub2).getValue("OEBPS/ch001.xhtml")
            assertFalse(chapter2.contains("pg-header"))
            assertFalse(chapter2.contains("Project Gutenberg footer text"))
            assertTrue(chapter2.contains("Call me Ishmael."))

            val meta2 = parser.extractMetadata(ByteArrayInputStream(epub2)).getOrThrow()
            assertEquals("Moby-Dick", meta2.title)
            assertEquals("Herman Melville", meta2.author)
        }

    private fun samplePngBytes(seedTitle: String): ByteArray =
        SimpleFormatCoverGenerator.generatePngCover(
            title = seedTitle,
            author = null,
            format = SimpleBookFormat.MARKDOWN,
        )

    private fun readAllRawEntries(epubBytes: ByteArray): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(epubBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                result[entry.name] = zis.readBytes()
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }

    private fun assertValidEpubZipStructure(epubBytes: ByteArray) {
        val entryList = mutableListOf<Pair<ZipEntry, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(epubBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryList.add(entry to zis.readBytes())
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        assertTrue("EPUB must contain entries", entryList.isNotEmpty())
        val (firstEntry, firstBytes) = entryList.first()
        assertEquals("mimetype must be the first ZIP entry", "mimetype", firstEntry.name)
        assertEquals("mimetype must be stored uncompressed", ZipEntry.STORED, firstEntry.method)
        assertEquals("application/epub+zip", String(firstBytes, Charsets.US_ASCII))

        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        entryList
            .filter { (entry, _) ->
                entry.name.endsWith(".xml") ||
                    entry.name.endsWith(".opf") ||
                    entry.name.endsWith(".ncx") ||
                    entry.name.endsWith(".xhtml")
            }.forEach { (entry, bytes) ->
                val parsed = runCatching { factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes)) }
                assertTrue(
                    "Expected valid XML for ${entry.name}, but got: ${parsed.exceptionOrNull()}",
                    parsed.isSuccess,
                )
            }
    }

    private fun readAllEntries(epubBytes: ByteArray): Map<String, String> {
        val result = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(epubBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                result[entry.name] = String(zis.readBytes(), Charsets.UTF_8)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }
}
