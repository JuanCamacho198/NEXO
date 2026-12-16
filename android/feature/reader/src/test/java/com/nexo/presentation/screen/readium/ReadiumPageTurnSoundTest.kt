package com.nexo.presentation.screen.readium

import android.media.AudioManager
import com.nexo.domain.model.ReaderSettings
import com.nexo.domain.model.ScrollMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadiumPageTurnSoundTest {
    @Test
    fun `plays only with the option on, in pages mode and the ringer on`() {
        assertTrue(play(enabled = true, paginated = true, ringer = AudioManager.RINGER_MODE_NORMAL))
        assertFalse(play(enabled = false, paginated = true, ringer = AudioManager.RINGER_MODE_NORMAL))
        assertFalse(play(enabled = true, paginated = false, ringer = AudioManager.RINGER_MODE_NORMAL))
    }

    @Test
    fun `scroll mode stays quiet and the saved option comes back in pages mode`() {
        val scrolled = ReaderSettings(scrollMode = ScrollMode.VERTICAL, verticalScroll = true, pageTurnSound = true)
        assertFalse(play(enabled = scrolled.pageTurnSound, paginated = scrolled.isPaginated, ringer = AudioManager.RINGER_MODE_NORMAL))
        val paged = scrolled.copy(scrollMode = ScrollMode.PAGINATED, verticalScroll = false)
        assertTrue(play(enabled = paged.pageTurnSound, paginated = paged.isPaginated, ringer = AudioManager.RINGER_MODE_NORMAL))
    }

    @Test
    fun `silent and vibrate keep the turn quiet`() {
        assertFalse(play(enabled = true, paginated = true, ringer = AudioManager.RINGER_MODE_SILENT))
        assertFalse(play(enabled = true, paginated = true, ringer = AudioManager.RINGER_MODE_VIBRATE))
    }

    @Test
    fun `opening and restoring a book is not a turn`() {
        val detector = PageTurnDetector(inputWindowMs = 1_000)
        assertFalse(detector.onPage(page(0.0), lastInputAt = 0, now = 5_000))
        assertFalse(detector.onPage(page(0.4), lastInputAt = 0, now = 5_100))
    }

    @Test
    fun `a page change right after a touch is one turn`() {
        val detector = PageTurnDetector(inputWindowMs = 1_000)
        detector.onPage(page(0.1), lastInputAt = 0, now = 5_000)
        assertTrue(detector.onPage(page(0.2), lastInputAt = 6_000, now = 6_200))
        assertFalse(detector.onPage(page(0.2), lastInputAt = 6_000, now = 6_300))
    }

    @Test
    fun `one touch counts once even if the locator settles twice`() {
        val detector = PageTurnDetector(inputWindowMs = 1_000)
        detector.onPage(page(0.1), lastInputAt = 0, now = 5_000)
        assertTrue(detector.onPage(page(0.2), lastInputAt = 6_000, now = 6_200))
        assertFalse(detector.onPage(page(0.21), lastInputAt = 6_000, now = 6_400))
        assertTrue(detector.onPage(page(0.3), lastInputAt = 7_000, now = 7_100))
    }

    @Test
    fun `a page change long after the last touch is not a turn`() {
        val detector = PageTurnDetector(inputWindowMs = 1_000)
        detector.onPage(page(0.1), lastInputAt = 0, now = 5_000)
        assertFalse(detector.onPage(page(0.5), lastInputAt = 6_000, now = 9_000))
    }

    @Test
    fun `a new chapter after a touch is a turn`() {
        val detector = PageTurnDetector(inputWindowMs = 1_000)
        detector.onPage(PageKey("ch1.xhtml", 0.99), lastInputAt = 0, now = 5_000)
        assertTrue(detector.onPage(PageKey("ch2.xhtml", 0.0), lastInputAt = 6_000, now = 6_300))
    }

    private fun page(progression: Double) = PageKey("chapter.xhtml", progression)

    private fun play(
        enabled: Boolean,
        paginated: Boolean,
        ringer: Int,
    ) = shouldPlayPageTurnSound(enabled = enabled, paginated = paginated, ringerMode = ringer)
}
