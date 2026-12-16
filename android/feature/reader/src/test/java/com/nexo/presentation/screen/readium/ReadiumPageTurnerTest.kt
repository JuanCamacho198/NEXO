package com.nexo.presentation.screen.readium

import com.nexo.domain.model.PageTurnAnimation
import com.nexo.domain.model.ReaderSettings
import com.nexo.domain.model.ScrollMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadiumPageTurnerTest {
    @Test
    fun `paginated mode with animations on keeps the chosen animation`() {
        PageTurnAnimation.entries.forEach { selected ->
            assertEquals(selected, effectivePageTurnAnimation(selected, paginated = true, animatorsEnabled = true))
        }
    }

    @Test
    fun `remove animations forces an instant turn`() {
        PageTurnAnimation.entries.forEach { selected ->
            assertEquals(
                PageTurnAnimation.NONE,
                effectivePageTurnAnimation(selected, paginated = true, animatorsEnabled = false),
            )
        }
    }

    @Test
    fun `scroll mode never animates a turn, chapter changes included`() {
        PageTurnAnimation.entries.forEach { selected ->
            assertEquals(
                PageTurnAnimation.NONE,
                effectivePageTurnAnimation(selected, paginated = false, animatorsEnabled = true),
            )
        }
    }

    @Test
    fun `the saved animation comes back when switching to pages`() {
        val paged = ReaderSettings(scrollMode = ScrollMode.PAGINATED, verticalScroll = false, pageTurnAnimation = PageTurnAnimation.FADE)
        val scrolled = paged.copy(scrollMode = ScrollMode.VERTICAL, verticalScroll = true)
        assertEquals(PageTurnAnimation.NONE, effectivePageTurnAnimation(scrolled.pageTurnAnimation, scrolled.isPaginated, true))
        val back = scrolled.copy(scrollMode = ScrollMode.PAGINATED, verticalScroll = false)
        assertEquals(PageTurnAnimation.FADE, effectivePageTurnAnimation(back.pageTurnAnimation, back.isPaginated, true))
    }

    @Test
    fun `paginated follows the reading mode`() {
        assertTrue(ReaderSettings(scrollMode = ScrollMode.PAGINATED, verticalScroll = false).isPaginated)
        assertFalse(ReaderSettings(scrollMode = ScrollMode.VERTICAL, verticalScroll = true).isPaginated)
        assertFalse(ReaderSettings().isPaginated)
    }
}
