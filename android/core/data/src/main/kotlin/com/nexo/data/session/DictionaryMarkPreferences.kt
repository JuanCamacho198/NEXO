package com.nexo.data.session

import android.content.Context
import android.content.SharedPreferences
import com.nexo.domain.model.DictionaryMarkStyle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Device-only (never synced) style for marking saved dictionary words inside books. */
class DictionaryMarkPreferences(
    context: Context,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): DictionaryMarkStyle = parse(prefs.getString(KEY_STYLE, null))

    fun save(style: DictionaryMarkStyle) {
        prefs.edit().putString(KEY_STYLE, style.name).apply()
    }

    fun observe(): Flow<DictionaryMarkStyle> =
        callbackFlow {
            val listener =
                SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key == KEY_STYLE) trySend(load())
                }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(load())
            awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }.distinctUntilChanged()

    companion object {
        private const val PREFS_NAME = "nexo_dictionary_marks"
        private const val KEY_STYLE = "dictionary_mark_style"

        fun parse(raw: String?): DictionaryMarkStyle = DictionaryMarkStyle.entries.firstOrNull { it.name == raw } ?: DictionaryMarkStyle.BOX
    }
}
