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
class DoabOapenDataSourceTest {
    private val doabSearchFixture =
        """
        [
          {
            "uuid": "item-uuid-1",
            "handle": "20.500.12854/10001",
            "name": "Historia de la Ciencia Abierta",
            "metadata": [
              {"key": "dc.title", "value": "Historia de la Ciencia Abierta"},
              {"key": "dc.contributor.author", "value": "Ana García"},
              {"key": "dc.language", "value": "spa"},
              {"key": "dc.subject", "value": "Open Access"},
              {"key": "dc.description.abstract", "value": "Monografía académica en acceso abierto."},
              {"key": "dc.identifier.isbn", "value": "978-84-123456-7-8"}
            ],
            "bitstreams": [
              {
                "name": "cover.jpg",
                "mimeType": "image/jpeg",
                "retrieveLink": "/bitstream/20.500.12854/10001/1/cover.jpg",
                "bundleName": "THUMBNAIL"
              },
              {
                "name": "ciencia-abierta.epub",
                "mimeType": "application/epub+zip",
                "retrieveLink": "/bitstream/20.500.12854/10001/2/ciencia-abierta.epub",
                "bundleName": "ORIGINAL"
              },
              {
                "name": "ciencia-abierta.pdf",
                "mimeType": "application/pdf",
                "retrieveLink": "/bitstream/20.500.12854/10001/3/ciencia-abierta.pdf",
                "bundleName": "ORIGINAL"
              }
            ]
          },
          {
            "uuid": "item-uuid-no-file",
            "name": "Metadata Only Entry",
            "metadata": [{"key": "dc.title", "value": "Metadata Only Entry"}],
            "bitstreams": []
          }
        ]
        """.trimIndent()

    private val oapenOpdsFixture =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom"
              xmlns:dcterms="http://purl.org/dc/terms/">
          <title>OAPEN Library</title>
          <entry>
            <id>https://library.oapen.org/handle/20.500.12657/50001</id>
            <title>Open Knowledge Foundations</title>
            <author><name>Jane Doe</name></author>
            <dcterms:language>en</dcterms:language>
            <summary>Peer-reviewed open access monograph.</summary>
            <link rel="http://opds-spec.org/image/thumbnail" type="image/jpeg" href="/bitstream/50001/thumb.jpg"/>
            <link rel="http://opds-spec.org/acquisition/open-access" type="application/pdf" href="/bitstream/50001/book.pdf"/>
          </entry>
        </feed>
        """.trimIndent()

    private class FakeTransport(
        private val responder: (String) -> CatalogHttpResponse,
    ) : CatalogHttpTransport {
        val urls = mutableListOf<String>()

        override suspend fun get(
            url: String,
            extraHeaders: Map<String, String>,
        ): CatalogHttpResponse {
            urls += url
            return responder(url)
        }
    }

    @Test
    fun doabSearchParsesJsonBitstreamsIsbnAndFiltersOutItemsWithoutDownloads() =
        runTest {
            val transport = FakeTransport { CatalogHttpResponse(200, doabSearchFixture) }
            val ds = DoabOapenDataSource(transport)

            val result = ds.search("ciencia", page = 1, language = "es")

            assertEquals(1, transport.urls.size)
            assertTrue(transport.urls.first().startsWith("https://directory.doabooks.org/rest/search?"))
            assertEquals(1, result.books.size)

            val book = result.books.first()
            assertEquals("doab-oapen:item-uuid-1", book.id)
            assertEquals(BUILTIN_DOAB_OAPEN, book.provider)
            assertEquals("Historia de la Ciencia Abierta", book.title)
            assertEquals(listOf("Ana García"), book.authors)
            assertEquals(listOf("es"), book.languages)
            assertEquals("9788412345678", book.isbn13)
            assertEquals(
                "https://directory.doabooks.org/bitstream/20.500.12854/10001/1/cover.jpg",
                book.coverUrl,
            )
            assertEquals(
                "https://directory.doabooks.org/bitstream/20.500.12854/10001/2/ciencia-abierta.epub",
                book.downloadUrl,
            )
            assertEquals(listOf("epub", "pdf"), book.downloadOptions.map { it.format })
            assertEquals(CatalogMediaType.BOOK, book.mediaType)
            assertEquals(true, book.isPublicDomain)
        }

    @Test
    fun featuredUsesOapenOpdsFeedViaOpdsCatalogParser() =
        runTest {
            val transport = FakeTransport { CatalogHttpResponse(200, oapenOpdsFixture) }
            val provider = DoabOapenCatalogProvider(DoabOapenDataSource(transport))

            val page = provider.featured(CatalogFeaturedSort.POPULAR, page = 1, language = "en")

            assertEquals(OAPEN_OPDS_URL, transport.urls.first())
            assertEquals(1, page.results.size)
            val book = page.results.first()
            assertEquals("doab-oapen:oapen:50001", book.id)
            assertEquals("Open Knowledge Foundations", book.title)
            assertEquals("https://library.oapen.org/bitstream/50001/book.pdf", book.downloadUrl)
            assertEquals("https://library.oapen.org/bitstream/50001/thumb.jpg", book.coverUrl)
        }

    @Test
    fun getDetailsRoutesOapenAndDoabIdsAndRejectsUnknownPrefix() =
        runTest {
            val transport = FakeTransport { CatalogHttpResponse(200, oapenOpdsFixture) }
            val provider = DoabOapenCatalogProvider(DoabOapenDataSource(transport))

            val book = provider.getDetails("doab-oapen:oapen:50001")
            assertEquals("Open Knowledge Foundations", book.title)

            try {
                provider.getDetails("gutendex:1")
                fail("expected CatalogException")
            } catch (err: CatalogException) {
                assertEquals(CatalogErrorCode.NOT_FOUND, err.code)
            }
        }
}
