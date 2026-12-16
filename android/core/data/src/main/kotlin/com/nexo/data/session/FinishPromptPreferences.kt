package com.nexo.data.session

import android.content.Context

/** Device-only record of the books that already showed the finish-and-rate prompt. */
class FinishPromptPreferences(
    context: Context,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun wasPrompted(bookId: String): Boolean = prefs.getBoolean(KEY_PREFIX + bookId, false)

    fun markPrompted(bookId: String) {
        prefs.edit().putBoolean(KEY_PREFIX + bookId, true).apply()
    }

    private companion object {
        const val PREFS_NAME = "finish_prompt"
        const val KEY_PREFIX = "prompted_"
    }
}
