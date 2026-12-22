package com.nexo.presentation.viewmodel.reader.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfTextCleanerTest {
    @Test
    fun `rejoins hyphenated line breaks including Spanish accents and soft hyphens`() {
        val raw =
            """
            La comu-
            nicación entre los per-
            sonajes fue extraor­
            dinaria.
            """.trimIndent()

        val cleaned = PdfTextCleaner.clean(raw)
        assertEquals("La comunicación entre los personajes fue extraordinaria.", cleaned)
    }

    @Test
    fun `removes standalone page numbers in ES and EN formats`() {
        val raw =
            """
            42
            Primera oración del texto.
            - 42 -
            Página 42
            Page 42
            Página 42 de 300
            Page 42 of 300
            42 / 300
            Pág. 7
            — XII —
            Segunda oración del texto.
            """.trimIndent()

        val cleaned = PdfTextCleaner.clean(raw)
        assertEquals("Primera oración del texto. Segunda oración del texto.", cleaned)
    }

    @Test
    fun `preserves numbers inside real prose`() {
        val raw = "En 1984 comenzó la historia con 42 capítulos."
        assertEquals(raw, PdfTextCleaner.clean(raw))
        assertFalse(PdfTextCleaner.isStandalonePageNumber("En 1984"))
        assertTrue(PdfTextCleaner.isStandalonePageNumber("42"))
        assertTrue(PdfTextCleaner.isStandalonePageNumber("42 / 300"))
    }

    @Test
    fun `collapses mid-sentence line wraps while preserving paragraph breaks`() {
        val raw =
            """
            Este es el primer párrafo que
            se envuelve en varias líneas
            dentro del PDF.

            Este es el segundo párrafo
            que debe permanecer separado.
            """.trimIndent()

        val cleaned = PdfTextCleaner.clean(raw)
        assertEquals(
            "Este es el primer párrafo que se envuelve en varias líneas dentro del PDF.\n\n" +
                "Este es el segundo párrafo que debe permanecer separado.",
            cleaned,
        )
    }

    @Test
    fun `strips repeated running headers and footers across pages`() {
        val pages =
            listOf(
                "EL PRINCIPITO · CAPÍTULO 1\nCuando yo tenía seis años vi una lámina.\nEditorial NEXO · 12",
                "EL PRINCIPITO · CAPÍTULO 2\nViví así, solo, sin nadie con quien hablar.\nEditorial NEXO · 13",
                "EL PRINCIPITO · CAPÍTULO 3\nMe costó mucho tiempo comprender de dónde venía.\nEditorial NEXO · 14",
            )

        val cleaned = PdfTextCleaner.cleanPages(pages)

        assertEquals(
            listOf(
                "Cuando yo tenía seis años vi una lámina.",
                "Viví así, solo, sin nadie con quien hablar.",
                "Me costó mucho tiempo comprender de dónde venía.",
            ),
            cleaned,
        )
    }

    @Test
    fun `returns empty string for blank or page-number-only pages`() {
        assertEquals("", PdfTextCleaner.clean("   \n\n  "))
        assertEquals("", PdfTextCleaner.clean("   Página 15 de 200   "))
    }
}
