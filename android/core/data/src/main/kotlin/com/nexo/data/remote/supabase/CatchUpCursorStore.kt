package com.nexo.data.remote.supabase

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/** When each account last finished a full catch-up pull on this device (epoch millis). */
interface CatchUpCursorStore {
    fun get(userId: String): Long?

    /** Latest server `synced_at` already pulled for user_books and collections; null means pull everything. */
    fun getUserStateMarker(userId: String): String?

    fun setUserStateMarker(
        userId: String,
        syncedAt: String,
    )

    fun set(
        userId: String,
        epochMillis: Long,
    )
}

class InMemoryCatchUpCursorStore : CatchUpCursorStore {
    private val cursors = ConcurrentHashMap<String, Long>()
    private val markers = ConcurrentHashMap<String, String>()

    override fun getUserStateMarker(userId: String): String? = markers[userId]

    override fun setUserStateMarker(
        userId: String,
        syncedAt: String,
    ) {
        markers[userId] = syncedAt
    }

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

    override fun getUserStateMarker(userId: String): String? = prefs.getString(markerKey(userId), null)

    override fun setUserStateMarker(
        userId: String,
        syncedAt: String,
    ) {
        prefs.edit().putString(markerKey(userId), syncedAt).apply()
    }

    private fun key(userId: String) = "last_pull:$userId"

    private fun markerKey(userId: String) = "user_state_synced_until:$userId"

    private companion object {
        const val PREFS_NAME = "progress_catch_up"
    }
}
