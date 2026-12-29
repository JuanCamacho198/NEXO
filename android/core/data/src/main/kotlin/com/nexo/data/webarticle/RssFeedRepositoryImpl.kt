package com.nexo.data.webarticle

import com.nexo.domain.webarticle.ParsedRssFeed
import com.nexo.domain.webarticle.RssFeedErrorCode
import com.nexo.domain.webarticle.RssFeedException
import com.nexo.domain.webarticle.RssFeedRepository
import com.nexo.domain.webarticle.RssFeedSubscription
import com.nexo.domain.webarticle.WebArticleErrorCode
import com.nexo.domain.webarticle.WebArticleException
import com.nexo.domain.webarticle.WebArticleUrlNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Fetches, parses, and persists RSS 2.0 / Atom 1.0 feed subscriptions over the
 * shared SSRF-guarded [WebArticleFetcher] (2 MiB cap, `allowLocal = false`).
 */
class RssFeedRepositoryImpl(
    private val fetcher: WebArticleFetcher,
    private val store: RssFeedsStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RssFeedRepository {
    private val _subscriptions = MutableStateFlow(store.loadAll())
    override val subscriptions: StateFlow<List<RssFeedSubscription>> = _subscriptions.asStateFlow()

    override suspend fun subscribe(feedUrl: String): Result<ParsedRssFeed> =
        withContext(ioDispatcher) {
            fetchAndParse(feedUrl).onSuccess { parsed ->
                val updated =
                    store.upsert(
                        RssFeedSubscription(
                            feedUrl = parsed.feedUrl,
                            title = parsed.title,
                            siteUrl = parsed.siteUrl,
                            description = parsed.description,
                        ),
                    )
                _subscriptions.value = updated
            }
        }

    override suspend fun fetchFeed(feedUrl: String): Result<ParsedRssFeed> =
        withContext(ioDispatcher) {
            fetchAndParse(feedUrl).onSuccess { parsed ->
                val isStored =
                    _subscriptions.value.any {
                        it.feedUrl.equals(parsed.feedUrl, ignoreCase = true) ||
                            it.feedUrl.equals(feedUrl.trim(), ignoreCase = true)
                    }
                if (isStored) {
                    _subscriptions.value =
                        store.upsert(
                            RssFeedSubscription(
                                feedUrl = parsed.feedUrl,
                                title = parsed.title,
                                siteUrl = parsed.siteUrl,
                                description = parsed.description,
                            ),
                        )
                }
            }
        }

    override suspend fun unsubscribe(feedUrl: String) {
        withContext(ioDispatcher) {
            _subscriptions.value = store.remove(feedUrl)
        }
    }

    private suspend fun fetchAndParse(rawUrl: String): Result<ParsedRssFeed> =
        try {
            val normalizedUrl = WebArticleUrlNormalizer.normalize(rawUrl)
            val page = fetcher.fetchFeed(normalizedUrl)
            val parsed = parseOrDiscover(page)
            Result.success(parsed)
        } catch (err: CancellationException) {
            throw err
        } catch (err: RssFeedException) {
            Result.failure(err)
        } catch (err: WebArticleException) {
            Result.failure(mapWebArticleError(err))
        } catch (err: Throwable) {
            Result.failure(
                RssFeedException(
                    code = RssFeedErrorCode.NETWORK,
                    message = err.message ?: "Failed to load RSS feed",
                    cause = err,
                ),
            )
        }

    private suspend fun parseOrDiscover(page: FetchedFeedPage): ParsedRssFeed =
        try {
            RssFeedParser.parse(page.body, page.finalUrl)
        } catch (parseErr: RssFeedException) {
            val discoveredUrl =
                RssFeedParser.discoverFeedUrlFromHtml(page.body, page.finalUrl)
                    ?: throw parseErr
            if (discoveredUrl.equals(page.finalUrl, ignoreCase = true)) {
                throw parseErr
            }
            val discoveredPage = fetcher.fetchFeed(discoveredUrl)
            RssFeedParser.parse(discoveredPage.body, discoveredPage.finalUrl)
        }

    private fun mapWebArticleError(err: WebArticleException): RssFeedException {
        val code =
            when (err.code) {
                WebArticleErrorCode.INVALID_URL -> RssFeedErrorCode.INVALID_URL
                WebArticleErrorCode.BLOCKED_ADDRESS -> RssFeedErrorCode.BLOCKED_ADDRESS
                WebArticleErrorCode.TOO_LARGE -> RssFeedErrorCode.TOO_LARGE
                else -> RssFeedErrorCode.NETWORK
            }
        return RssFeedException(code = code, message = err.message, cause = err)
    }
}
