package com.nexo.presentation.feature.discover

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceAttributionBadgeTest {
    @Test
    fun `compactProviderBadgeLabel shortens Internet Archive to Archive`() {
        assertEquals("Archive", compactProviderBadgeLabel("Internet Archive", "Archive"))
        assertEquals("Archive", compactProviderBadgeLabel("  internet archive  ", "Archive"))
    }

    @Test
    fun `compactProviderBadgeLabel preserves other provider names`() {
        assertEquals("LibriVox", compactProviderBadgeLabel("LibriVox", "Archive"))
        assertEquals("Gutenberg", compactProviderBadgeLabel("  Gutenberg ", "Archive"))
    }
}
