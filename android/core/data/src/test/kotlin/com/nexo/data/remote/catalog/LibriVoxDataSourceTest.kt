package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LibriVoxDataSourceTest {
    @Test
    fun `search queries title and author in parallel, deduplicates, and prioritizes title matches`() =
        runTest {
            val transport =
                FakeCatalogHttpTransport(
                    handler = { url ->
                        when {
                            url.contains("title=") ->
                                CatalogHttpResponse(
                                    200,
                                    """
                                    {
                                      "books": [
                                        {"id": "10", "title": "Sobre Cervantes", "language": "Spanish", "authors": [{"last_name": "Otro"}]},
                                        {"id": "20", "title": "Cervantes", "language": "Spanish", "authors": [{"last_name": "Biografo"}]}
                                      ]
                                    }
                                    """.trimIndent(),
                                )
                            url.contains("author=") ->
                                CatalogHttpResponse(
                                    200,
                                    """
                                    {
                                      "books": [
                                        {"id": "10", "title": "Sobre Cervantes", "language": "Spanish", "authors": [{"last_name": "Otro"}]},
                                        {"id": "30", "title": "Don Quijote de la Mancha", "language": "Spanish", "authors": [{"first_name": "Miguel de", "last_name": "Cervantes"}]}
                                      ]
                                    }
                                    """.trimIndent(),
                                )
                            else -> CatalogHttpResponse(200, """{"books":[]}""")
                        }
                    },
                )
            val ds = LibriVoxDataSource(transport)

            val result = ds.search("Cervantes", page = 1, pageSize = 24, language = "es")

            assertEquals(2, transport.requestedUrls.size)
            assertTrue(transport.requestedUrls.any { it.contains("title=Cervantes") && it.contains("language=Spanish") })
            assertTrue(transport.requestedUrls.any { it.contains("author=Cervantes") && it.contains("language=Spanish") })
            assertEquals(listOf("librivox:20", "librivox:10", "librivox:30"), result.books.map { it.id })
        }

    @Test
    fun `search tolerates one parallel request failing and throws when both fail`() =
        runTest {
            val partialTransport =
                FakeCatalogHttpTransport(
                    handler = { url ->
                        if (url.contains("title=")) {
                            CatalogHttpResponse(404, """{"error":"Audiobooks could not be found"}""")
                        } else {
                            CatalogHttpResponse(
                                200,
                                """
                                {
                                  "books": [
                                    {"id": "42", "title": "Pride and Prejudice", "authors": [{"first_name": "Jane", "last_name": "Austen"}]}
                                  ]
                                }
                                """.trimIndent(),
                            )
                        }
                    },
                )
            val partialResult = LibriVoxDataSource(partialTransport).search("Jane Austen", page = 1)
            assertEquals(listOf("librivox:42"), partialResult.books.map { it.id })

            val failingTransport =
                FakeCatalogHttpTransport(
                    handler = { CatalogHttpResponse(502, "") },
                )
            try {
                LibriVoxDataSource(failingTransport).search("Jane Austen", page = 1)
                fail("expected CatalogException when both parallel requests fail")
            } catch (_: CatalogException) {
                // expected
            }
        }

    @Test
    fun `featured respects sort order for NEWEST and POPULAR`() =
        runTest {
            val body =
                """
                {
                  "books": [
                    {"id": "100", "title": "Short Poem", "language": "Spanish", "totaltimesecs": 180},
                    {"id": "500", "title": "New Release", "language": "Spanish", "totaltimesecs": 3600},
                    {"id": "250", "title": "Epic Novel", "language": "Spanish", "totaltimesecs": 28800}
                  ]
                }
                """.trimIndent()
            val transport = FakeCatalogHttpTransport(handler = { CatalogHttpResponse(200, body) })
            val ds = LibriVoxDataSource(transport)

            val newest = ds.featured(CatalogFeaturedSort.NEWEST, page = 1, language = "es")
            assertEquals(listOf("librivox:500", "librivox:250", "librivox:100"), newest.books.map { it.id })

            val popular = ds.featured(CatalogFeaturedSort.POPULAR, page = 1, language = "es")
            assertEquals(listOf("librivox:250", "librivox:500", "librivox:100"), popular.books.map { it.id })
        }

    @Test
    fun `language filter strictly excludes non-matching and unlabeled books from LibriVox feed`() =
        runTest {
            val mixedFeed =
                """
                {
                  "books": [
                    {"id": "1", "title": "El Quijote", "language": "Spanish"},
                    {"id": "2", "title": "Faust", "language": "German"},
                    {"id": "3", "title": "Les Miserables", "language": "French"},
                    {"id": "4", "title": "Moby Dick", "language": "English"},
                    {"id": "5", "title": "Dutch Tale", "language": "Dutch"},
                    {"id": "6", "title": "Unknown Language Book", "language": ""}
                  ]
                }
                """.trimIndent()
            val transport = FakeCatalogHttpTransport(handler = { CatalogHttpResponse(200, mixedFeed) })
            val ds = LibriVoxDataSource(transport)

            val spanishBrowse = ds.search("", page = 1, pageSize = 24, language = "es")
            assertEquals(listOf("librivox:1"), spanishBrowse.books.map { it.id })

            val englishBrowse = ds.search("", page = 1, pageSize = 24, language = "en")
            assertEquals(listOf("librivox:4"), englishBrowse.books.map { it.id })

            val spanishFeatured = ds.featured(CatalogFeaturedSort.POPULAR, page = 1, language = "es")
            assertEquals(listOf("librivox:1"), spanishFeatured.books.map { it.id })

            val unfiltered = ds.search("", page = 1, pageSize = 24, language = null)
            assertEquals(6, unfiltered.books.size)
        }
}
