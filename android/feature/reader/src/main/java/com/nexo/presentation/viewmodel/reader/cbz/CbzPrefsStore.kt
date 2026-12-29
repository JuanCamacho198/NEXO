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
        val autoSplitSpreads = shared.getBoolean(autoSplitKey(bookId), true)
        val autoCrop = shared.getBoolean(autoCropKey(bookId), false)
        val filterRaw = shared.getString(colorFilterKey(bookId), null)
        val contrast = CbzColorFilter.clampContrast(shared.getFloat(contrastKey(bookId), CbzColorFilter.DEFAULT_CONTRAST))
        val mode = CbzReadingMode.entries.firstOrNull { it.name == modeRaw } ?: CbzReadingMode.SINGLE_PAGE
        val direction = CbzReadingDirection.entries.firstOrNull { it.name == directionRaw } ?: CbzReadingDirection.LTR
        val colorFilter =
            CbzColorFilterPreset.entries.firstOrNull { it.name == filterRaw } ?: CbzColorFilterPreset.NONE
        return CbzBookPrefs(
            mode = mode,
            direction = direction,
            separateCover = separateCover,
            autoSplitSpreads = autoSplitSpreads,
            autoCrop = autoCrop,
            colorFilter = colorFilter,
            contrast = contrast,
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
            .putBoolean(autoSplitKey(bookId), value.autoSplitSpreads)
            .putBoolean(autoCropKey(bookId), value.autoCrop)
            .putString(colorFilterKey(bookId), value.colorFilter.name)
            .putFloat(contrastKey(bookId), CbzColorFilter.clampContrast(value.contrast))
            .apply()
    }

    private fun modeKey(bookId: String) = "cbz_${bookId}_mode"

    private fun directionKey(bookId: String) = "cbz_${bookId}_direction"

    private fun separateCoverKey(bookId: String) = "cbz_${bookId}_separate_cover"

    private fun autoSplitKey(bookId: String) = "cbz_${bookId}_auto_split"

    private fun autoCropKey(bookId: String) = "cbz_${bookId}_auto_crop"

    private fun colorFilterKey(bookId: String) = "cbz_${bookId}_color_filter"

    private fun contrastKey(bookId: String) = "cbz_${bookId}_contrast"

    companion object {
        const val PREFS_NAME = "nexo_cbz_prefs"
    }
}
