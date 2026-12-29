package com.nexo.data.webarticle

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nexo.domain.webarticle.RssFeedSubscription
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RssFeedsStoreTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RssFeedsStore(context).clear()
    }

    @Test
    fun `upserts deduplicates persists and removes feed subscriptions`() {
        var clock = 1_000L
        val store =
            RssFeedsStore(
                prefs = context.getSharedPreferences("test_rss_store", Context.MODE_PRIVATE),
                nowMillis = { clock },
            )
        store.clear()

        store.upsert(
            RssFeedSubscription(
                feedUrl = "https://blog.example.com/feed",
                title = "Blog Example",
                siteUrl = "https://blog.example.com",
            ),
        )
        clock = 2_000L
        store.upsert(
            RssFeedSubscription(
                feedUrl = "https://substack.example.com/feed",
                title = "Substack Example",
            ),
        )

        // Updating existing feed (even with trailing slash / different case) deduplicates & keeps original timestamp.
        clock = 3_000L
        store.upsert(
            RssFeedSubscription(
                feedUrl = "https://blog.example.com/feed/",
                title = "Blog Example Renamed",
            ),
        )

        val reloaded =
            RssFeedsStore(
                prefs = context.getSharedPreferences("test_rss_store", Context.MODE_PRIVATE),
            ).loadAll()

        assertEquals(2, reloaded.size)
        assertEquals("Substack Example", reloaded[0].title)
        assertEquals("Blog Example Renamed", reloaded[1].title)
        assertEquals(1_000L, reloaded[1].addedAtEpochMillis)

        store.remove("https://substack.example.com/feed")
        assertEquals(1, store.loadAll().size)
        assertEquals("Blog Example Renamed", store.loadAll().first().title)

        store.clear()
        assertTrue(store.loadAll().isEmpty())
    }

    @Test
    fun `repository subscribes via HTML feed auto-discovery and persists subscription`() =
        runTest {
            val blogHtml =
                """
                <html>
                  <head><link rel="alternate" type="application/rss+xml" href="/feed.xml"/></head>
                  <body>Welcome</body>
                </html>
                """.trimIndent()
            val rssXml =
                """
                <rss version="2.0">
                  <channel>
                    <title>Discovered Blog</title>
                    <item>
                      <title>Hello RSS</title>
                      <link>https://discovered.example.com/hello</link>
                    </item>
                  </channel>
                </rss>
                """.trimIndent()
            val fakeFetcher =
                object : WebArticleFetcher {
                    override suspend fun fetchHtml(url: String): FetchedHtmlPage = error("unused")

                    override suspend fun fetchFeed(url: String): FetchedFeedPage =
                        if (url.endsWith("/feed.xml")) {
                            FetchedFeedPage(url, rssXml, "application/rss+xml")
                        } else {
                            FetchedFeedPage(url, blogHtml, "text/html")
                        }

                    override suspend fun fetchImage(
                        url: String,
                        maxBytes: Int,
                    ): FetchedImageAsset? = null
                }

            val store = RssFeedsStore(context)
            val repo = RssFeedRepositoryImpl(fetcher = fakeFetcher, store = store)

            val result = repo.subscribe("https://discovered.example.com")

            assertTrue(result.isSuccess)
            val parsed = result.getOrThrow()
            assertEquals("Discovered Blog", parsed.title)
            assertEquals("https://discovered.example.com/feed.xml", parsed.feedUrl)
            assertEquals(1, parsed.entries.size)
            assertEquals(1, repo.subscriptions.value.size)

            repo.unsubscribe("https://discovered.example.com/feed.xml")
            assertTrue(repo.subscriptions.value.isEmpty())
        }
}
