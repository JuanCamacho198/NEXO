package com.nexo.domain.dictionary

import com.nexo.domain.model.DictionaryWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryLookupHelpersTest {
    @Test
    fun `detectWordTextLanguage detects Spanish word and title, plus PT FR DE heuristics`() {
        assertEquals("es", detectWordTextLanguage("estratégicos"))
        assertEquals("es", detectWordTextLanguage("El arte de la guerra"))
        assertEquals("pt", detectWordTextLanguage("coração"))
        assertEquals("fr", detectWordTextLanguage("cœur"))
        assertEquals("de", detectWordTextLanguage("Straße"))
        assertEquals("en", detectWordTextLanguage("The Art of War"))
        assertNull(detectWordTextLanguage("test"))
    }

    @Test
    fun `resolveWordLanguage respects priority cascade`() {
        val spanishWord =
            DictionaryWord(
                id = "1",
                word = "estratégicos",
                addedAtEpochMillis = 1L,
                sourceBookId = "b1",
                sourceBookTitle = "El arte de la guerra",
            )

        assertEquals(
            "fr",
            resolveWordLanguage(
                word = spanishWord,
                manualBookSourceLanguage = "fr-FR",
                bookMetadataLanguage = "de",
                accountSourceLanguage = "en",
            ),
        )
        assertEquals(
            "de",
            resolveWordLanguage(
                word = spanishWord,
                manualBookSourceLanguage = null,
                bookMetadataLanguage = "de-DE",
                accountSourceLanguage = "en",
            ),
        )
        assertEquals(
            "es",
            resolveWordLanguage(
                word = spanishWord,
                manualBookSourceLanguage = null,
                bookMetadataLanguage = null,
                accountSourceLanguage = "en",
            ),
        )
    }

    @Test
    fun `resolveSmartTranslationPair flips Spanish target to ES-EN when source is Spanish`() {
        assertEquals("es" to "en", resolveSmartTranslationPair(detectedSource = "es", targetLanguage = "es"))
        assertEquals("en" to "es", resolveSmartTranslationPair(detectedSource = "en", targetLanguage = "en"))
        assertEquals("fr" to "es", resolveSmartTranslationPair(detectedSource = "fr", targetLanguage = "es"))
        assertEquals("en" to "es", resolveSmartTranslationPair(detectedSource = null, targetLanguage = "es"))
        assertEquals("es" to "en", resolveSmartTranslationPair(detectedSource = null, targetLanguage = "en"))
    }

    @Test
    fun `lemmaCandidates generates expected inflected base forms`() {
        assertTrue("estratégico" in lemmaCandidates("estratégicos", "es"))
        assertTrue("feliz" in lemmaCandidates("felices", "es"))
        assertTrue("estratégica" in lemmaCandidates("estratégicas", "es"))
        assertTrue("estratégico" in lemmaCandidates("estratégicas", "es"))
        assertTrue("strategy" in lemmaCandidates("strategies", "en"))
        assertTrue("make" in lemmaCandidates("making", "en"))
        assertTrue("create" in lemmaCandidates("created", "en"))
        assertTrue(lemmaCandidates("dos palabras", "es").isEmpty())
    }
}
