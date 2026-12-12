package com.nexo.presentation.screen.reader.quote

import android.content.Context

class QuoteCardPrefs(
    context: Context,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): QuotePrefs =
        QuotePrefs(
            paper = QuotePaper.entries.firstOrNull { it.name == prefs.getString(KEY_PAPER, null) } ?: DEFAULT_QUOTE_PAPER,
            format = QuoteFormat.entries.firstOrNull { it.name == prefs.getString(KEY_FORMAT, null) } ?: DEFAULT_QUOTE_FORMAT,
        )

    fun save(value: QuotePrefs) {
        prefs
            .edit()
            .putString(KEY_PAPER, value.paper.name)
            .putString(KEY_FORMAT, value.format.name)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "quote_card_prefs"
        const val KEY_PAPER = "paper"
        const val KEY_FORMAT = "format"
    }
}
