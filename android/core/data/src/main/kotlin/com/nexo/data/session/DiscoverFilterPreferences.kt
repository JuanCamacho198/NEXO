package com.nexo.data.session

import android.content.Context
import android.content.SharedPreferences
import com.nexo.domain.discover.DiscoverLanguageFilter

/**
 * Persists the user's preferred Discover language filter across sessions.
 * Defaults to [DiscoverLanguageFilter.ALL].
 */
class DiscoverFilterPreferences(
    private val prefs: SharedPreferences,
) {
    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    fun loadLanguage(): DiscoverLanguageFilter = DiscoverLanguageFilter.fromCode(prefs.getString(KEY_LANGUAGE, null))

    fun saveLanguage(language: DiscoverLanguageFilter) {
        prefs.edit().putString(KEY_LANGUAGE, language.iso639_1).apply()
    }

    companion object {
        private const val PREFS_NAME = "nexo_discover_filters"
        private const val KEY_LANGUAGE = "discover_language_filter"
    }
}
