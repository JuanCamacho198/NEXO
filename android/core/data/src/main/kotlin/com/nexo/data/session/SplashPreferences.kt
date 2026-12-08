package com.nexo.data.session

import android.content.Context

/** Remembers, per install, that the full launch animation has already played once. */
class SplashPreferences(
    context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hasSeenIntro(): Boolean = prefs.getBoolean(KEY_INTRO_SEEN, false)

    fun markIntroSeen() {
        prefs.edit().putBoolean(KEY_INTRO_SEEN, true).apply()
    }

    companion object {
        private const val PREFS_NAME = "nexo_splash"
        private const val KEY_INTRO_SEEN = "intro_seen"
    }
}
