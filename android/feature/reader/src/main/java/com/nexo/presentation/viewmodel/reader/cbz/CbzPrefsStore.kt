package com.nexo.presentation.viewmodel.reader.cbz

import android.content.Context
import com.nexo.data.session.AccountPreferences
import com.nexo.domain.session.ActiveUserProvider

/**
 * Account-scoped per-comic preferences store backed by [AccountPreferences].
 *
 * Returns `null` from [load] when the user has not saved custom settings for [bookId] yet,
 * allowing [CbzBookLoader] to apply `ComicInfo.xml` defaults (such as auto-RTL for manga)
 * until the reader explicitly customizes that comic.
 */
class CbzPrefsStore(
    context: Context,
    private val activeUser: ActiveUserProvider,
) {
    private val appContext = context.applicationContext

    private fun prefs() = AccountPreferences.open(appContext, PREFS_NAME, activeUser)

    fun load(bookId: String): CbzBookPrefs? {
        if (bookId.isBlank()) return null
        val shared = prefs() ?: return null
        val modeRaw = shared.getString(modeKey(bookId), null) ?: return null
        val directionRaw = shared.getString(directionKey(bookId), null)
        val separateCover = shared.getBoolean(separateCoverKey(bookId), true)
        val mode = CbzReadingMode.entries.firstOrNull { it.name == modeRaw } ?: CbzReadingMode.SINGLE_PAGE
        val direction = CbzReadingDirection.entries.firstOrNull { it.name == directionRaw } ?: CbzReadingDirection.LTR
        return CbzBookPrefs(
            mode = mode,
            direction = direction,
            separateCover = separateCover,
        )
    }

    fun save(
        bookId: String,
        value: CbzBookPrefs,
    ) {
        if (bookId.isBlank()) return
        val shared = prefs() ?: return
        shared
            .edit()
            .putString(modeKey(bookId), value.mode.name)
            .putString(directionKey(bookId), value.direction.name)
            .putBoolean(separateCoverKey(bookId), value.separateCover)
            .apply()
    }

    private fun modeKey(bookId: String) = "cbz_${bookId}_mode"

    private fun directionKey(bookId: String) = "cbz_${bookId}_direction"

    private fun separateCoverKey(bookId: String) = "cbz_${bookId}_separate_cover"

    companion object {
        const val PREFS_NAME = "nexo_cbz_prefs"
    }
}
