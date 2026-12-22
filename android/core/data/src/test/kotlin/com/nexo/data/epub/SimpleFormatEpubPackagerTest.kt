package com.nexo.data.epub

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class SimpleFormatEpubPackagerTest {
    private val parser = ZipEpubParserService()

    @Test
    fun `txt utf8 with multiple chapters splits chapters and parses cleanly`() =
        runBlocking {
            val content =
                "\uFEFFPrefacio corto.\r\n\r\n" +
                    "Capítulo 1: El Comienzo\r\n\r\n" +
                    "Primera línea.\r\nSegunda línea.\r\n\r\n" +
                    "Capítulo 2: El Final\r\n\r\n" +
                    "Texto con <caracteres> & \"comillas\"."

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
            val content =
                """
                第一章 序幕

                这是第一章的内容。

                第二章 启程

                这是第二章的内容。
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
