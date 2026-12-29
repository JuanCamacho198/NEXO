package com.nexo.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightExportTest {
    private val spanishLabels =
        HighlightExportLabels(
            exportTitle = "Subrayados",
            noteLabel = "Nota",
            highlightCountLabel = { count -> if (count == 1) "1 subrayado" else "$count subrayados" },
            bookCountLabel = { count -> if (count == 1) "1 libro" else "$count libros" },
        )

    private val sampleItem1 =
        ExportableHighlightItem(
            text = "Hoy ha muerto mamá. O quizá ayer.",
            note = "Frase de apertura",
            colorLabel = "Amarillo",
            tag = "inicio",
            locationLabel = "Capítulo 1",
            sortOrder = 0,
            updatedAtEpochMillis = 1_700_000_000_000L,
        )

    private val sampleItem2 =
        ExportableHighlightItem(
            text = "El asilo está en Marengo.",
            note = null,
            colorLabel = "Azul",
            tag = "#lugar",
            locationLabel = "Capítulo 1",
            sortOrder = 1,
            updatedAtEpochMillis = 1_700_000_001_000L,
        )

    @Test
    fun `markdown single book includes title author metadata notes colors and tags`() {
        val book =
            ExportableBookHighlights(
                bookTitle = "El extranjero",
                author = "Albert Camus",
                highlights = listOf(sampleItem1, sampleItem2),
            )

        val output =
            HighlightExporter.format(
                books = listOf(book),
                options = HighlightExportOptions(format = HighlightExportFormat.MARKDOWN),
                labels = spanishLabels,
                exportDate = "2026-04-20",
            )

        assertTrue(output.startsWith("# El extranjero\n\n*Albert Camus* · 2 subrayados · 2026-04-20\n\n---\n\n"))
        assertTrue(output.contains("> Hoy ha muerto mamá. O quizá ayer."))
        assertTrue(output.contains("**Nota:** Frase de apertura"))
        assertTrue(output.contains("*Capítulo 1 · Amarillo · #inicio*"))
        assertTrue(output.contains("> El asilo está en Marengo."))
        assertTrue(output.contains("*Capítulo 1 · Azul · #lugar*"))
        assertFalse(output.contains("##lugar"))
    }

    @Test
    fun `markdown single book omits blank author`() {
        val book =
            ExportableBookHighlights(
                bookTitle = "Notas sueltas",
                author = "   ",
                highlights = listOf(sampleItem1),
            )

        val output =
            HighlightExporter.format(
                books = listOf(book),
                options = HighlightExportOptions(format = HighlightExportFormat.MARKDOWN),
                labels = spanishLabels,
                exportDate = "2026-04-20",
            )

        assertTrue(output.startsWith("# Notas sueltas\n\n1 subrayado · 2026-04-20\n\n---\n\n"))
    }

    @Test
    fun `markdown multiple books groups under export title and book headings`() {
        val books =
            listOf(
                ExportableBookHighlights("Libro A", "Autor A", listOf(sampleItem1)),
                ExportableBookHighlights("Libro B", null, listOf(sampleItem2)),
            )

        val output =
            HighlightExporter.format(
                books = books,
                options = HighlightExportOptions(format = HighlightExportFormat.MARKDOWN),
                labels = spanishLabels,
                exportDate = "2026-04-20",
            )

        assertTrue(output.startsWith("# Subrayados\n\n2 subrayados · 2 libros · 2026-04-20\n\n---\n\n"))
        assertTrue(output.contains("## Libro A\n\n*Autor A*\n\n> Hoy ha muerto mamá."))
        assertTrue(output.contains("## Libro B\n\n> El asilo está en Marengo."))
    }

    @Test
    fun `markdown prefixes every line of multiline highlight with blockquote`() {
        val multiline =
            sampleItem1.copy(
                text = "Línea uno\r\nLínea dos\n\nLínea cuatro",
                note = null,
                colorLabel = null,
                tag = null,
                locationLabel = null,
            )

        val output =
            HighlightExporter.format(
                books = listOf(ExportableBookHighlights("Poemas", null, listOf(multiline))),
                options = HighlightExportOptions(format = HighlightExportFormat.MARKDOWN),
                labels = spanishLabels,
                exportDate = "2026-04-20",
            )

        assertTrue(output.contains("> Línea uno\n> Línea dos\n>\n> Línea cuatro"))
    }

    @Test
    fun `plain text single book has no markdown markers`() {
        val book =
            ExportableBookHighlights(
                bookTitle = "Dune",
                author = "Frank Herbert",
                highlights = listOf(sampleItem1),
            )

        val output =
            HighlightExporter.format(
                books = listOf(book),
                options = HighlightExportOptions(format = HighlightExportFormat.PLAIN_TEXT),
                labels = spanishLabels,
                exportDate = "2026-04-20",
            )

        assertTrue(output.startsWith("Dune\n====\nFrank Herbert · 1 subrayado · 2026-04-20\n\n"))
        assertTrue(output.contains("\"Hoy ha muerto mamá. O quizá ayer.\""))
        assertTrue(output.contains("Nota: Frase de apertura"))
        assertTrue(output.contains("[Capítulo 1 | Amarillo | #inicio]"))
        assertFalse(output.contains("**"))
        assertFalse(output.contains("> "))
    }

    @Test
    fun `plain text multiple books lists summary and book sections`() {
        val books =
            listOf(
                ExportableBookHighlights("Libro A", "Autor A", listOf(sampleItem1)),
                ExportableBookHighlights("Libro B", null, listOf(sampleItem2)),
            )

        val output =
            HighlightExporter.format(
                books = books,
                options = HighlightExportOptions(format = HighlightExportFormat.PLAIN_TEXT),
                labels = spanishLabels,
                exportDate = "2026-04-20",
            )

        assertTrue(output.startsWith("Subrayados\n==========\n2 subrayados · 2 libros · 2026-04-20\n\n"))
        assertTrue(output.contains("Libro A — Autor A\n================="))
        assertTrue(output.contains("Libro B\n======="))
    }

    @Test
    fun `toggles exclude notes colors and tags when turned off`() {
        val book = ExportableBookHighlights("Libro", "Autor", listOf(sampleItem1))

        val output =
            HighlightExporter.format(
                books = listOf(book),
                options =
                    HighlightExportOptions(
                        format = HighlightExportFormat.MARKDOWN,
                        includeNotes = false,
                        includeColors = false,
                        includeTags = false,
                    ),
                labels = spanishLabels,
                exportDate = "2026-04-20",
            )

        assertFalse(output.contains("Frase de apertura"))
        assertFalse(output.contains("Amarillo"))
        assertFalse(output.contains("#inicio"))
        assertTrue(output.contains("*Capítulo 1*"))
    }

    @Test
    fun `empty inputs return empty string`() {
        assertEquals("", HighlightExporter.format(emptyList()))
        assertEquals(
            "",
            HighlightExporter.format(
                listOf(ExportableBookHighlights("Vacío", null, emptyList())),
            ),
        )
        assertEquals(
            "",
            HighlightExporter.format(
                listOf(
                    ExportableBookHighlights(
                        "Blanco",
                        null,
                        listOf(sampleItem1.copy(text = "   \n  ")),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `sortOrder orders highlights when present`() {
        val book =
            ExportableBookHighlights(
                bookTitle = "Orden",
                author = null,
                highlights =
                    listOf(
                        sampleItem2.copy(sortOrder = 2, text = "Segundo"),
                        sampleItem1.copy(sortOrder = 1, text = "Primero"),
                    ),
            )

        val output = HighlightExporter.format(listOf(book), labels = spanishLabels, exportDate = "2026-04-20")
        assertTrue(output.indexOf("Primero") < output.indexOf("Segundo"))
    }

    @Test
    fun `sanitizeFileName strips invalid chars collapses whitespace enforces max length and falls back`() {
        assertEquals(
            "El Quijote Parte 1",
            HighlightExporter.sanitizeFileName("El: Quijote / \"Parte\"   1?"),
        )
        assertEquals("subrayados", HighlightExporter.sanitizeFileName("\\\\/:*?\"<>|   "))
        assertEquals("subrayados", HighlightExporter.sanitizeFileName("..."))

        val longTitle = "A".repeat(120)
        assertEquals(80, HighlightExporter.sanitizeFileName(longTitle).length)
    }

    @Test
    fun `suggestedFileName uses book title for single book and default for multiple`() {
        val single = listOf(ExportableBookHighlights("Cien años: de soledad", null, listOf(sampleItem1)))
        val multi =
            listOf(
                ExportableBookHighlights("Libro 1", null, listOf(sampleItem1)),
                ExportableBookHighlights("Libro 2", null, listOf(sampleItem2)),
            )

        assertEquals(
            "Cien años de soledad.md",
            HighlightExporter.suggestedFileName(single, HighlightExportFormat.MARKDOWN),
        )
        assertEquals(
            "subrayados.txt",
            HighlightExporter.suggestedFileName(multi, HighlightExportFormat.PLAIN_TEXT),
        )
    }

    @Test
    fun `markdown export includes source domain link for web articles and ignores unsafe urls`() {
        val articleBook =
            ExportableBookHighlights(
                bookTitle = "Why Offline Reading Matters",
                author = "Ada Lovelace",
                highlights = listOf(sampleItem1),
                sourceUrl = "https://www.journal.example.com/posts/offline-reading",
            )
        val unsafeBook =
            ExportableBookHighlights(
                bookTitle = "Unsafe",
                author = null,
                highlights = listOf(sampleItem2),
                sourceUrl = "javascript:alert(1)",
            )

        val singleMd =
            HighlightExporter.format(
                books = listOf(articleBook),
                options = HighlightExportOptions(format = HighlightExportFormat.MARKDOWN),
                labels = spanishLabels,
                exportDate = "2026-04-20",
            )
        assertTrue(
            singleMd.contains(
                "Fuente: [journal.example.com](https://www.journal.example.com/posts/offline-reading)",
            ),
        )

        val multiMd =
            HighlightExporter.format(
                books = listOf(articleBook, unsafeBook),
                options = HighlightExportOptions(format = HighlightExportFormat.MARKDOWN),
                labels = spanishLabels,
                exportDate = "2026-04-20",
            )
        assertTrue(
            multiMd.contains(
                "Fuente: [journal.example.com](https://www.journal.example.com/posts/offline-reading)",
            ),
        )
        assertFalse(multiMd.contains("javascript:alert(1)"))

        val singleTxt =
            HighlightExporter.format(
                books = listOf(articleBook),
                options = HighlightExportOptions(format = HighlightExportFormat.PLAIN_TEXT),
                labels = spanishLabels,
                exportDate = "2026-04-20",
            )
        assertTrue(singleTxt.contains("Fuente: https://www.journal.example.com/posts/offline-reading"))
    }
}
