package com.nexo.presentation.screen.reader.quote

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class QuoteCardPrefsTest {
    private fun context() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun load_defaultsToIvoryPost() {
        context()
            .getSharedPreferences("quote_card_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        assertEquals(QuotePrefs(QuotePaper.IVORY, QuoteFormat.POST), QuoteCardPrefs(context()).load())
    }

    @Test
    fun save_isRememberedByNextInstance() {
        QuoteCardPrefs(context()).save(QuotePrefs(QuotePaper.NIGHT, QuoteFormat.STORY))
        assertEquals(QuotePrefs(QuotePaper.NIGHT, QuoteFormat.STORY), QuoteCardPrefs(context()).load())
    }
}
