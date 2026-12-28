package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.CatalogMediaType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProjectGutenbergOpdsDataSourceTest {
    private val searchOpdsFixture =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom"
              xmlns:dcterms="http://purl.org/dc/terms/">
          <title>Project Gutenberg Search</title>
          <link rel="next" href="/ebooks/search.opds/?query=quijote&amp;start_index=26"/>
          <entry>
            <id>https://www.gutenberg.org/ebooks/2000.opds</id>
            <title>Don Quijote</title>
            <author><name>Miguel de Cervantes Saavedra</name></author>
            <dcterms:language>es</dcterms:language>
            <link rel="http://opds-spec.org/image/thumbnail" type="image/jpeg" href="https://www.gutenberg.org/cache/epub/2000/pg2000.cover.medium.jpg"/>
            <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="/ebooks/2000.epub3.images"/>
          </entry>
          <entry>
            <id>https://www.gutenberg.org/ebooks/1342.opds</id>
            <title>Pride and Prejudice</title>
            <author><name>Jane Austen</name></author>
            <dcterms:language>en</dcterms:language>
          </entry>
        </feed>
        """.trimIndent()

    private class FakeTransport(
        private val body: String,
        private val status: Int = 200,
    ) : CatalogHttpTransport {
        val urls = mutableListOf<String>()
        val headers = mutableListOf<Map<String, String>>()

        override suspend fun get(
            url: String,
            extraHeaders: Map<String, String>,
        ): CatalogHttpResponse {
            urls += url
            headers += extraHeaders
            return CatalogHttpResponse(status, body)
        }
    }

    @Test
    fun searchUsesOfficialOpdsSearchEndpointAndFiltersByLanguage() =
        runTest {
            val transport = FakeTransport(searchOpdsFixture)
            val ds = ProjectGutenbergOpdsDataSource(transport)

            val result = ds.search("quijote", page = 1, language = "es")

            assertEquals(1, transport.urls.size)
            assertEquals(
                "https://www.gutenberg.org/ebooks/search.opds/?query=quijote%20l.es",
                transport.urls.first(),
            )
            assertTrue(
                transport.headers
                    .first()["Accept"]
                    .orEmpty()
                    .contains("application/atom+xml"),
            )
            assertEquals(1, result.books.size)

            val book = result.books.first()
            assertEquals("gutenberg-opds:2000", book.id)
            assertEquals(BUILTIN_GUTENBERG_OPDS, book.provider)
            assertEquals("https://www.gutenberg.org/ebooks/2000.epub3.images", book.downloadUrl)
            assertEquals(listOf("es"), book.languages)
            assertEquals(CatalogMediaType.BOOK, book.mediaType)
            assertEquals(true, book.isPublicDomain)
        }

    @Test
    fun blankFirstPageHitsMobileOpdsCatalogUrlAndSynthesizesEpubFallback() =
        runTest {
            val transport = FakeTransport(searchOpdsFixture)
            val ds = ProjectGutenbergOpdsDataSource(transport)

            val result = ds.search("", page = 1)

            assertEquals(GUTENBERG_OPDS_CATALOG_URL, transport.urls.first())
            assertEquals(2, result.books.size)
            val pride = result.books[1]
            assertEquals("gutenberg-opds:1342", pride.id)
            assertEquals("https://www.gutenberg.org/ebooks/1342.epub3.images", pride.downloadUrl)
            assertEquals(gutenbergCoverUrl(1342), pride.coverUrl)
        }

    @Test
    fun providerGetDetailsFetchesNumericOpdsEntryAndRejectsInvalidId() =
        runTest {
            val transport = FakeTransport(searchOpdsFixture)
            val provider = ProjectGutenbergOpdsCatalogProvider(ProjectGutenbergOpdsDataSource(transport))

            val book = provider.getDetails("gutenberg-opds:2000")
            assertEquals("https://www.gutenberg.org/ebooks/2000.opds", transport.urls.first())
            assertEquals("Don Quijote", book.title)

            try {
                provider.getDetails("gutenberg-opds:not-a-number")
                fail("expected CatalogException")
            } catch (err: CatalogException) {
                assertEquals(CatalogErrorCode.NOT_FOUND, err.code)
            }
        }
}
