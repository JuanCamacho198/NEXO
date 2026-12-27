package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.CatalogMediaType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WikisourceDataSourceTest {
    private val esPagesFixture =
        """
        {
          "query": {
            "pages": {
              "101": {
                "pageid": 101,
                "title": "Don Quijote de la Mancha",
                "extract": "En un lugar de la Mancha, de cuyo nombre no quiero acordarme.",
                "thumbnail": {
                  "source": "https://upload.wikimedia.org/wikipedia/commons/quijote.jpg"
                },
                "categories": [
                  {"title": "Categoría:Novelas"}
                ]
              },
              "102": {
                "pageid": 102,
                "title": "Obra sin portada",
                "extract": "Texto sin imagen asociada."
              },
              "103": {
                "pageid": 103,
                "title": "Don Quijote de la Mancha/Capítulo I",
                "thumbnail": {
                  "source": "https://upload.wikimedia.org/wikipedia/commons/cap1.jpg"
                }
              }
            }
          }
        }
        """.trimIndent()

    private val enPagesFixture =
        """
        {
          "query": {
            "pages": {
              "202": {
                "pageid": 202,
                "title": "Pride and Prejudice",
                "extract": "It is a truth universally acknowledged.",
                "thumbnail": {
                  "source": "https://upload.wikimedia.org/wikipedia/commons/pride.jpg"
                }
              },
              "203": {
                "pageid": 203,
                "title": "No Cover Book",
                "extract": "Missing thumbnail should be excluded from rails and search."
              }
            }
          }
        }
        """.trimIndent()

    private val detailWithoutCoverFixture =
        """
        {
          "query": {
            "pages": {
              "102": {
                "pageid": 102,
                "title": "Obra sin portada",
                "extract": "Texto disponible en detalle aunque no tenga portada."
              }
            }
          }
        }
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
    fun wsExportUrlFollowsExactFormatContract() {
        assertEquals(
            "https://ws-export.wmcloud.org/?lang=es&format=epub&page=Don_Quijote_de_la_Mancha",
            wikisourceEpubUrl("es", "Don Quijote de la Mancha"),
        )
        assertEquals(
            "https://ws-export.wmcloud.org/?lang=en&format=epub&page=Pride_and_Prejudice",
            wikisourceEpubUrl("en", "Pride and Prejudice"),
        )
    }

    @Test
    fun searchFiltersOutPagesWithoutCoverAndRequestsLimit50() =
        runTest {
            val transport = FakeTransport { CatalogHttpResponse(200, esPagesFixture) }
            val ds = WikisourceDataSource(transport)

            val result = ds.search("Mancha", page = 1, language = "es")

            assertEquals(1, transport.urls.size)
            val requestUrl = transport.urls.first()
            assertTrue(requestUrl.startsWith("https://es.wikisource.org/w/api.php?"))
            assertTrue(requestUrl.contains("generator=search"))
            assertTrue(requestUrl.contains("gsrlimit=50"))
            assertTrue(requestUrl.contains("pilimit=50"))

            assertEquals(1, result.books.size)
            val book = result.books.first()
            assertEquals("wikisource:es:Don_Quijote_de_la_Mancha", book.id)
            assertEquals(BUILTIN_WIKISOURCE, book.provider)
            assertEquals(listOf("es"), book.languages)
            assertEquals("https://upload.wikimedia.org/wikipedia/commons/quijote.jpg", book.coverUrl)
            assertEquals(listOf("Novelas"), book.subjects)
            assertEquals(
                "https://ws-export.wmcloud.org/?lang=es&format=epub&page=Don_Quijote_de_la_Mancha",
                book.downloadUrl,
            )
            assertEquals("En un lugar de la Mancha, de cuyo nombre no quiero acordarme.", book.description)
            assertEquals(CatalogMediaType.BOOK, book.mediaType)
            assertEquals(true, book.isPublicDomain)
        }

    @Test
    fun featuredUsesCategoryMembersLimit50AndExcludesCoverlessPagesAcrossEsAndEn() =
        runTest {
            val transport =
                FakeTransport { url ->
                    if (url.contains("es.wikisource.org")) {
                        CatalogHttpResponse(200, esPagesFixture)
                    } else {
                        CatalogHttpResponse(200, enPagesFixture)
                    }
                }
            val ds = WikisourceDataSource(transport)

            val result = ds.featured(CatalogFeaturedSort.POPULAR, page = 1, language = null)

            assertEquals(2, transport.urls.size)
            assertTrue(transport.urls.all { it.contains("generator=categorymembers") })
            assertTrue(transport.urls.all { it.contains("gcmlimit=50") && it.contains("pilimit=50") })

            assertEquals(2, result.books.size)
            assertEquals(listOf("Don Quijote de la Mancha", "Pride and Prejudice"), result.books.map { it.title })
            assertTrue(result.books.all { !it.coverUrl.isNullOrBlank() })
        }

    @Test
    fun getByIdStillSucceedsWhenPageHasNoCoverAndRejectsMalformedIds() =
        runTest {
            val transport = FakeTransport { CatalogHttpResponse(200, detailWithoutCoverFixture) }
            val provider = WikisourceCatalogProvider(WikisourceDataSource(transport))

            val book = provider.getDetails("wikisource:es:Obra_sin_portada")

            assertTrue(transport.urls.first().startsWith("https://es.wikisource.org/w/api.php?"))
            assertEquals("Obra sin portada", book.title)
            assertNull(book.coverUrl)
            assertEquals("Texto disponible en detalle aunque no tenga portada.", book.description)
            assertEquals(
                "https://ws-export.wmcloud.org/?lang=es&format=epub&page=Obra_sin_portada",
                book.downloadUrl,
            )

            try {
                provider.getDetails("wikisource:malformed")
                fail("expected CatalogException")
            } catch (err: CatalogException) {
                assertEquals(CatalogErrorCode.NOT_FOUND, err.code)
            }
        }
}
