package com.nexo.data.session

import com.nexo.domain.discover.DiscoverLanguageFilter
import com.nexo.testutil.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class DiscoverFilterPreferencesTest {
    @Test
    fun loadLanguage_defaultsToAllAndPersistsSelection() {
        val prefs = DiscoverFilterPreferences(FakeSharedPreferences())
        assertEquals(DiscoverLanguageFilter.ALL, prefs.loadLanguage())

        prefs.saveLanguage(DiscoverLanguageFilter.ES)
        assertEquals(DiscoverLanguageFilter.ES, prefs.loadLanguage())

        prefs.saveLanguage(DiscoverLanguageFilter.ALL)
        assertEquals(DiscoverLanguageFilter.ALL, prefs.loadLanguage())
    }
}
