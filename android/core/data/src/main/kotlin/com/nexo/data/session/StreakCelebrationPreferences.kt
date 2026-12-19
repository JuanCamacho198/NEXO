package com.nexo.data.session

import android.content.Context

/** Remembers, per account, the last day the streak flame celebration played. */
class StreakCelebrationPreferences(
    context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun lastCelebratedDay(userId: String): String? = prefs.getString(key(userId), null)

    fun markCelebrated(
        userId: String,
        day: String,
    ) {
        prefs.edit().putString(key(userId), day).apply()
    }

    private fun key(userId: String) = "$KEY_PREFIX$userId"

    companion object {
        private const val PREFS_NAME = "nexo_streak_celebration"
        private const val KEY_PREFIX = "last_celebrated_day_"
    }
}
