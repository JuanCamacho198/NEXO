package com.nexo.domain.webarticle

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Typed failure codes for RSS / Atom feed subscription and refresh flows.
 */
enum class RssFeedErrorCode {
    INVALID_URL,
    BLOCKED_ADDRESS,
    TOO_LARGE,
    PARSE_ERROR,
    NETWORK,
}

/**
 * Domain exception carrying an [RssFeedErrorCode] for localized UI rendering.
 */
class RssFeedException(
    val code: RssFeedErrorCode,
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * A persisted RSS / Atom feed subscription.
 */
data class RssFeedSubscription(
    val feedUrl: String,
    val title: String,
    val siteUrl: String? = null,
    val description: String? = null,
    val addedAtEpochMillis: Long = 0L,
)

/**
 * A single article entry parsed from an RSS 2.0 or Atom 1.0 feed.
 */
data class RssFeedEntry(
    val id: String,
    val title: String,
    val url: String,
    val publishedAt: String? = null,
    val author: String? = null,
    val summary: String? = null,
)

/**
 * Full feed metadata + recent entries returned after fetching an RSS/Atom feed.
 */
data class ParsedRssFeed(
    val feedUrl: String,
    val title: String,
    val siteUrl: String? = null,
    val description: String? = null,
    val entries: List<RssFeedEntry>,
)

/**
 * Manages user-subscribed RSS / Atom feeds and fetches their recent entries
 * over the SSRF-guarded web-article HTTP client.
 */
interface RssFeedRepository {
    val subscriptions: StateFlow<List<RssFeedSubscription>>

    suspend fun subscribe(feedUrl: String): Result<ParsedRssFeed>

    suspend fun fetchFeed(feedUrl: String): Result<ParsedRssFeed>

    suspend fun unsubscribe(feedUrl: String)
}

/**
 * Fallback repository for legacy constructors and tests that do not exercise
 * RSS feed subscriptions.
 */
object NoOpRssFeedRepository : RssFeedRepository {
    override val subscriptions: StateFlow<List<RssFeedSubscription>> = MutableStateFlow(emptyList())

    override suspend fun subscribe(feedUrl: String): Result<ParsedRssFeed> = Result.failure(RssFeedException(RssFeedErrorCode.NETWORK, "RSS feeds are not configured"))

    override suspend fun fetchFeed(feedUrl: String): Result<ParsedRssFeed> = Result.failure(RssFeedException(RssFeedErrorCode.NETWORK, "RSS feeds are not configured"))

    override suspend fun unsubscribe(feedUrl: String) = Unit
}
