package com.nexo.data.remote.sync

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/** How many outbox rows each account had dropped on this device without ever reaching the server. */
interface DiscardedChangesStore {
    fun get(userId: String): Int

    fun increment(userId: String)
}

class InMemoryDiscardedChangesStore : DiscardedChangesStore {
    private val counts = ConcurrentHashMap<String, Int>()

    override fun get(userId: String): Int = counts[userId] ?: 0

    override fun increment(userId: String) {
        counts.merge(userId, 1, Int::plus)
    }
}

class SharedPreferencesDiscardedChangesStore(
    private val prefs: SharedPreferences,
) : DiscardedChangesStore {
    constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

    override fun get(userId: String): Int = prefs.getInt(key(userId), 0)

    @Synchronized
    override fun increment(userId: String) {
        prefs.edit().putInt(key(userId), get(userId) + 1).apply()
    }

    private fun key(userId: String) = "discarded:$userId"

    private companion object {
        const val PREFS_NAME = "sync_outbox_discarded"
    }
}
