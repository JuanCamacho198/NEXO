package com.nexo.data.remote.catalog

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CustomOpdsTest {
    private val komgaRootFeed =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom">
          <title>Komga OPDS</title>
          <link rel="search" type="application/opensearchdescription+xml" href="/opds/v1.2/search"/>
          <entry>
            <id>komga:lib:1</id>
            <title>Manga Library</title>
            <link rel="subsection" type="application/atom+xml;profile=opds-catalog;kind=navigation" href="/opds/v1.2/libraries/1"/>
          </entry>
          <entry>
            <id>komga:book:42</id>
            <title>One Piece #1</title>
            <author><name>Eiichiro Oda</name></author>
            <link rel="http://opds-spec.org/acquisition" type="application/vnd.comicbook+zip" href="/opds/v1.2/books/42/file/one_piece_01.cbz"/>
            <link rel="http://opds-spec.org/image/thumbnail" type="image/jpeg" href="/opds/v1.2/books/42/thumbnail"/>
          </entry>
        </feed>
        """.trimIndent()

    private val openSearchXml =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/">
          <ShortName>Komga</ShortName>
          <Url type="application/atom+xml;profile=opds-catalog" template="/opds/v1.2/catalog?search={searchTerms}"/>
        </OpenSearchDescription>
        """.trimIndent()

    @Test
    fun `CustomOpdsStore adds, updates, persists, and removes servers with Basic Auth header`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_custom_opds_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = CustomOpdsStore(prefs)

        assertTrue(store.list().isEmpty())

        val added =
            store.add(
                name = "Home Komga",
                url = "http://192.168.1.50:25600/opds/v1.2/catalog",
                username = "reader",
                password = "secret",
            )
        assertEquals("Home Komga", added.name)
        assertTrue(added.hasCredentials)
        assertEquals("Basic cmVhZGVyOnNlY3JldA==", added.basicAuthHeader())
        assertEquals(1, store.servers.value.size)

        // Fresh store instance reads persisted state
        val reloaded = CustomOpdsStore(prefs)
        assertEquals(listOf(added), reloaded.list())

        val updated = store.update(added.copy(name = "My Komga", username = null, password = null))
        assertFalse(updated.hasCredentials)
        assertNull(updated.basicAuthHeader())
        assertEquals("My Komga", store.list().single().name)

        store.remove(added.id)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `CustomOpdsStore rejects invalid URLs and schemes`() {
        val invalid = listOf("", "   ", "ftp://example.com/opds", "not-a-url", "https://")
        for (candidate in invalid) {
            try {
                CustomOpdsStore.normalizeOpdsUrl(candidate)
                fail("Expected IllegalArgumentException for '$candidate'")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }
        assertEquals(
            "http://192.168.1.10:5000/opds",
            CustomOpdsStore.normalizeOpdsUrl("  http://192.168.1.10:5000/opds  "),
        )
    }

    @Test
    fun `OpdsCatalogParser parses LAN HTTP feeds, subsections, search link, and CBZ links when allowHttp is true`() {
        val baseUrl = "http://192.168.1.50:25600/opds/v1.2/catalog"
        val feed = OpdsCatalogParser.parse(komgaRootFeed, baseUrl = baseUrl, allowHttp = true)

        assertEquals("Komga OPDS", feed.title)
        assertEquals("http://192.168.1.50:25600/opds/v1.2/search", feed.searchUrl)
        assertEquals(2, feed.entries.size)

        val navEntry = feed.entries[0]
        assertEquals("http://192.168.1.50:25600/opds/v1.2/libraries/1", navEntry.navigationHref)
        assertTrue(navEntry.acquisitionLinks.isEmpty())

        val comicEntry = feed.entries[1]
        assertEquals("http://192.168.1.50:25600/opds/v1.2/books/42/thumbnail", comicEntry.coverUrl)
        val downloadLinks = CustomOpdsDataSource.extractDownloadableLinks(comicEntry)
        assertEquals(1, downloadLinks.size)
        assertEquals("cbz", CustomOpdsDataSource.inferFileExtension(downloadLinks[0]))
    }

    @Test
    fun `CustomOpdsDataSource sends Basic Auth, tests connection, browses, and resolves OpenSearch`() =
        runTest {
            val capturedRequests = mutableListOf<Pair<String, Map<String, String>>>()
            val transport =
                object : CatalogHttpTransport {
                    override suspend fun get(
                        url: String,
                        extraHeaders: Map<String, String>,
                    ): CatalogHttpResponse {
                        capturedRequests += url to extraHeaders
                        return when {
                            url.endsWith("/opds/v1.2/search") -> CatalogHttpResponse(200, openSearchXml)
                            url.contains("search=one%20piece") -> CatalogHttpResponse(200, komgaRootFeed)
                            else -> CatalogHttpResponse(200, komgaRootFeed)
                        }
                    }
                }

            val server =
                CustomOpdsServer(
                    id = "s1",
                    name = "Komga",
                    url = "http://192.168.1.50:25600/opds/v1.2/catalog",
                    username = "reader",
                    password = "secret",
                )
            val dataSource = CustomOpdsDataSource(transport)

            val connection = dataSource.testConnection(server)
            assertTrue(connection.success)
            assertEquals("Komga OPDS", connection.feedTitle)
            assertEquals(2, connection.entryCount)
            assertEquals("Basic cmVhZGVyOnNlY3JldA==", capturedRequests.last().second["Authorization"])

            val searchFeed = dataSource.search(server, "one piece")
            assertNotNull(searchFeed)
            assertEquals(2, searchFeed.entries.size)
            assertTrue(
                capturedRequests.any { it.first == "http://192.168.1.50:25600/opds/v1.2/catalog?search=one%20piece" },
            )
        }
}
