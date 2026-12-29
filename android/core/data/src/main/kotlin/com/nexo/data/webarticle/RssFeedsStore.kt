package com.nexo.data.webarticle

import android.content.Context
import android.content.SharedPreferences
import com.nexo.domain.webarticle.RssFeedSubscription
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Local JSON-backed persistence store for user-subscribed RSS / Atom feeds.
 */
class RssFeedsStore(
    private val prefs: SharedPreferences,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context) : this(
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun loadAll(): List<RssFeedSubscription> {
        val raw = prefs.getString(KEY_FEEDS_JSON, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        val stored =
            runCatching { json.decodeFromString<List<StoredRssFeed>>(raw) }
                .getOrDefault(emptyList())
        return stored.map { it.toDomain() }
    }

    @Synchronized
    fun upsert(subscription: RssFeedSubscription): List<RssFeedSubscription> {
        val current = loadAll().toMutableList()
        val normalizedKey = normalizeKey(subscription.feedUrl)
        val existingIndex = current.indexOfFirst { normalizeKey(it.feedUrl) == normalizedKey }
        val stamped =
            if (existingIndex >= 0) {
                val prev = current[existingIndex]
                subscription.copy(
                    addedAtEpochMillis =
                        if (prev.addedAtEpochMillis > 0L) prev.addedAtEpochMillis else nowMillis(),
                )
            } else {
                subscription.copy(
                    addedAtEpochMillis =
                        if (subscription.addedAtEpochMillis > 0L) subscription.addedAtEpochMillis else nowMillis(),
                )
            }

        if (existingIndex >= 0) {
            current[existingIndex] = stamped
        } else {
            current.add(0, stamped)
        }
        val capped = current.take(MAX_SUBSCRIBED_FEEDS)
        persist(capped)
        return capped
    }

    @Synchronized
    fun remove(feedUrl: String): List<RssFeedSubscription> {
        val normalizedKey = normalizeKey(feedUrl)
        val updated = loadAll().filterNot { normalizeKey(it.feedUrl) == normalizedKey }
        persist(updated)
        return updated
    }

    @Synchronized
    fun clear() {
        prefs.edit().remove(KEY_FEEDS_JSON).apply()
    }

    private fun persist(feeds: List<RssFeedSubscription>) {
        val encoded = json.encodeToString(feeds.map { StoredRssFeed.fromDomain(it) })
        prefs.edit().putString(KEY_FEEDS_JSON, encoded).apply()
    }

    private fun normalizeKey(url: String): String = url.trim().trimEnd('/').lowercase()

    @Serializable
    private data class StoredRssFeed(
        val feedUrl: String,
        val title: String,
        val siteUrl: String? = null,
        val description: String? = null,
        val addedAtEpochMillis: Long = 0L,
    ) {
        fun toDomain(): RssFeedSubscription =
            RssFeedSubscription(
                feedUrl = feedUrl,
                title = title,
                siteUrl = siteUrl,
                description = description,
                addedAtEpochMillis = addedAtEpochMillis,
            )

        companion object {
            fun fromDomain(sub: RssFeedSubscription): StoredRssFeed =
                StoredRssFeed(
                    feedUrl = sub.feedUrl,
                    title = sub.title,
                    siteUrl = sub.siteUrl,
                    description = sub.description,
                    addedAtEpochMillis = sub.addedAtEpochMillis,
                )
        }
    }

    private companion object {
        const val PREFS_NAME = "nexo_rss_feeds"
        const val KEY_FEEDS_JSON = "subscribed_feeds_v1"
        const val MAX_SUBSCRIBED_FEEDS = 100
    }
}
