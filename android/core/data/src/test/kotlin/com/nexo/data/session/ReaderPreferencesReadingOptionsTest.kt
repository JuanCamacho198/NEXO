package com.nexo.data.session

import android.content.Context
import android.content.SharedPreferences
import com.nexo.domain.model.PageTurnAnimation
import com.nexo.domain.model.ReaderColumns
import com.nexo.domain.model.ReaderSettings
import com.nexo.testutil.activeUserProviderFor
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Defaults and persistence of the reader's "Reading" options. */
class ReaderPreferencesReadingOptionsTest {
    private val editor =
        mockk<SharedPreferences.Editor>(relaxed = true) {
            every { putString(any(), any()) } returns this
            every { putInt(any<String>(), any()) } returns this
            every { putBoolean(any<String>(), any()) } returns this
        }

    private fun preferences(stored: Map<String, String> = emptyMap()): ReaderPreferences {
        val prefs =
            mockk<SharedPreferences> {
                every { getString(any(), any()) } answers { stored[firstArg<String>()] ?: secondArg<String?>() }
                every { getInt(any<String>(), any()) } answers {
                    stored[firstArg<String>()]?.toIntOrNull() ?: secondArg<Int>()
                }
                every { getBoolean(any<String>(), any()) } answers {
                    stored[firstArg<String>()]?.toBooleanStrictOrNull() ?: secondArg<Boolean>()
                }
                every { edit() } returns editor
            }
        val context =
            mockk<Context> {
                every { applicationContext } returns this
                every { getSharedPreferences(any(), any()) } returns prefs
            }
        return ReaderPreferences(context, activeUserProviderFor())
    }

    @Test
    fun `defaults keep today's instant page turn`() {
        assertEquals(PageTurnAnimation.NONE, ReaderSettings().pageTurnAnimation)
        assertEquals(PageTurnAnimation.NONE, preferences().load().pageTurnAnimation)
    }

    @Test
    fun `page-turn sound is off by default`() {
        assertFalse(ReaderSettings().pageTurnSound)
        assertFalse(preferences().load().pageTurnSound)
    }

    @Test
    fun `page-turn sound round-trips`() {
        assertTrue(preferences(mapOf("page_turn_sound" to "true")).load().pageTurnSound)
        preferences().save(ReaderSettings(pageTurnSound = true))
        verify { editor.putBoolean("page_turn_sound", true) }
    }

    @Test
    fun `volume keys are off by default`() {
        assertFalse(ReaderSettings().volumeKeysTurnPages)
        assertFalse(preferences().load().volumeKeysTurnPages)
    }

    @Test
    fun `volume keys option round-trips`() {
        assertTrue(preferences(mapOf("volume_keys_turn_pages" to "true")).load().volumeKeysTurnPages)
        preferences().save(ReaderSettings(volumeKeysTurnPages = true))
        verify { editor.putBoolean("volume_keys_turn_pages", true) }
    }

    @Test
    fun `load reads the saved page-turn animation`() {
        val loaded = preferences(mapOf("page_turn_animation" to "FADE")).load()
        assertEquals(PageTurnAnimation.FADE, loaded.pageTurnAnimation)
    }

    @Test
    fun `load falls back to the default for an unknown animation`() {
        val loaded = preferences(mapOf("page_turn_animation" to "CURL")).load()
        assertEquals(PageTurnAnimation.NONE, loaded.pageTurnAnimation)
    }

    @Test
    fun `save writes the page-turn animation`() {
        preferences().save(ReaderSettings(pageTurnAnimation = PageTurnAnimation.SLIDE))
        verify { editor.putString("page_turn_animation", "SLIDE") }
    }

    @Test
    fun `hyphenation is on by default`() {
        assertTrue(ReaderSettings().hyphenation)
        assertTrue(preferences().load().hyphenation)
    }

    @Test
    fun `hyphenation round-trips`() {
        assertFalse(preferences(mapOf("hyphenation" to "false")).load().hyphenation)
        preferences().save(ReaderSettings(hyphenation = false))
        verify { editor.putBoolean("hyphenation", false) }
    }

    @Test
    fun `columns default to one`() {
        assertEquals(ReaderColumns.ONE, ReaderSettings().columns)
        assertEquals(ReaderColumns.ONE, preferences().load().columns)
    }

    @Test
    fun `columns round-trip and fall back for unknown values`() {
        assertEquals(ReaderColumns.AUTO, preferences(mapOf("columns" to "AUTO")).load().columns)
        assertEquals(ReaderColumns.ONE, preferences(mapOf("columns" to "ONE")).load().columns)
        assertEquals(ReaderColumns.TWO, preferences(mapOf("columns" to "TWO")).load().columns)
        assertEquals(ReaderColumns.ONE, preferences(mapOf("columns" to "THREE")).load().columns)
        preferences().save(ReaderSettings(columns = ReaderColumns.TWO))
        verify { editor.putString("columns", "TWO") }
    }

    @Test
    fun `bundled fonts round-trip`() {
        listOf(
            ReaderSettings.FONT_LITERATA,
            ReaderSettings.FONT_ATKINSON,
            ReaderSettings.FONT_OPENDYSLEXIC,
        ).forEach { font ->
            assertEquals(font, preferences(mapOf("font_name" to font)).load().fontName)
            preferences().save(ReaderSettings(fontName = font))
            verify { editor.putString("font_name", font) }
        }
    }
}
