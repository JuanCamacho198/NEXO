package com.nexo.presentation.viewmodel.reader.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceSegmenterTest {
    @Test
    fun `empty and punctuation only inputs return empty list`() {
        assertTrue(SentenceSegmenter.segment("").isEmpty())
        assertTrue(SentenceSegmenter.segment("   \n\t  ").isEmpty())
        assertTrue(SentenceSegmenter.segment("... --- !!! ???").isEmpty())
    }

    @Test
    fun `splits basic Spanish and English sentences`() {
        val text = "¿Cómo estás? ¡Muy bien! Esta es la tercera oración. And an English one."
        val result = SentenceSegmenter.segment(text, chapterHref = "ch1.xhtml")

        assertEquals(4, result.size)
        assertEquals("¿Cómo estás?", result[0].text)
        assertEquals("¡Muy bien!", result[1].text)
        assertEquals("Esta es la tercera oración.", result[2].text)
        assertEquals("And an English one.", result[3].text)
        assertEquals("ch1.xhtml", result[0].chapterHref)
        assertEquals(listOf(0, 1, 2, 3), result.map { it.index })
    }

    @Test
    fun `does not split on Spanish and English abbreviations`() {
        val text = "El Sr. García y la Dra. López revisaron la pág. 12, etc., con cuidado. Luego Mr. Smith llegó a St. Louis."
        val result = SentenceSegmenter.segment(text)

        assertEquals(2, result.size)
        assertEquals("El Sr. García y la Dra. López revisaron la pág. 12, etc., con cuidado.", result[0].text)
        assertEquals("Luego Mr. Smith llegó a St. Louis.", result[1].text)
    }

    @Test
    fun `does not split on decimal numbers or initials`() {
        val text = "El valor de pi es 3.14 aproximadamente. J. K. Rowling escribió la saga."
        val result = SentenceSegmenter.segment(text)

        assertEquals(2, result.size)
        assertEquals("El valor de pi es 3.14 aproximadamente.", result[0].text)
        assertEquals("J. K. Rowling escribió la saga.", result[1].text)
    }

    @Test
    fun `handles ellipsis and dialogue dashes`() {
        val text = "—No lo sé… —dijo ella. —Tal vez mañana."
        val result = SentenceSegmenter.segment(text)

        assertTrue(result.size >= 2)
        assertEquals("—No lo sé…", result[0].text)
    }

    @Test
    fun `splits overly long sentence at clause punctuation`() {
        val longClause =
            "En un lugar de la Mancha, de cuyo nombre no quiero acordarme, no ha mucho tiempo que vivía un hidalgo " +
                "de los de lanza en astillero, adarga antigua, rocín flaco y galgo corredor; una olla de algo más vaca " +
                "que carnero, salpicón las más noches, duelos y quebrantos los sábados, lantejas los viernes, algún " +
                "palomino de añadidura los domingos, consumían las tres partes de su hacienda."
        assertTrue(longClause.length > SentenceSegmenter.DEFAULT_MAX_LENGTH)

        val result = SentenceSegmenter.segment(longClause)
        assertTrue(result.size >= 2)
        assertTrue(result.all { it.text.length <= SentenceSegmenter.DEFAULT_MAX_LENGTH })
    }

    @Test
    fun `char offsets and progression are monotonically increasing`() {
        val text = "Primera oración. Segunda oración. Tercera oración."
        val result = SentenceSegmenter.segment(text)

        assertEquals(3, result.size)
        for (i in result.indices) {
            assertTrue(result[i].charStart < result[i].charEnd)
            if (i > 0) {
                assertTrue(result[i].charStart >= result[i - 1].charEnd)
                assertTrue(result[i].progression > result[i - 1].progression)
            }
        }
    }
}
