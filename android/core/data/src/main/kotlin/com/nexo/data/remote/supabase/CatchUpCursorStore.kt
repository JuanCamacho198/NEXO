package com.nexo.data.remote.supabase

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/** When each account last finished a full catch-up pull on this device (epoch millis). */
interface CatchUpCursorStore {
    fun get(userId: String): Long?

    fun set(
        userId: String,
        epochMillis: Long,
    )
}

class InMemoryCatchUpCursorStore : CatchUpCursorStore {
    private val cursors = ConcurrentHashMap<String, Long>()

    override fun get(userId: String): Long? = cursors[userId]

    override fun set(
        userId: String,
        epochMillis: Long,
    ) {
        cursors[userId] = epochMillis
    }
}

class SharedPreferencesCatchUpCursorStore(
    private val prefs: SharedPreferences,
) : CatchUpCursorStore {
    constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    override fun get(userId: String): Long? = prefs.getLong(key(userId), -1L).takeIf { it >= 0L }

    override fun set(
        userId: String,
        epochMillis: Long,
    ) {
        prefs.edit().putLong(key(userId), epochMillis).apply()
    }

    private fun key(userId: String) = "last_pull:$userId"

    private companion object {
        const val PREFS_NAME = "progress_catch_up"
    }
}
