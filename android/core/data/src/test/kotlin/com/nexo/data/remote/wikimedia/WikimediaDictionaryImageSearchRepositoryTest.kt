package com.nexo.data.remote.wikimedia

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class WikimediaDictionaryImageSearchRepositoryTest {
    private class FakeTransport(
        private val responder: (String) -> WikimediaHttpResponse,
    ) : WikimediaHttpTransport {
        val requestedUrls = mutableListOf<String>()

        override suspend fun get(url: String): WikimediaHttpResponse {
            requestedUrls += url
            return responder(url)
        }
    }

    @Test
    fun `search combines Wikipedia summary and Commons raster images and strips HTML attribution`() =
        runTest {
            val wikiJson =
                """
                {
                  "title": "Faro",
                  "thumbnail": { "source": "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Faro_hero.jpg/320px-Faro_hero.jpg" },
                  "originalimage": { "source": "https://upload.wikimedia.org/wikipedia/commons/a/a1/Faro_hero.jpg" }
                }
                """.trimIndent()
            val commonsJson =
                """
                {
                  "query": {
                    "pages": {
                      "101": {
                        "index": 2,
                        "title": "File:Lighthouse_at_sunset.png",
                        "imageinfo": [{
                          "url": "https://upload.wikimedia.org/wikipedia/commons/b/b2/Lighthouse_at_sunset.png",
                          "thumburl": "https://upload.wikimedia.org/wikipedia/commons/thumb/b/b2/Lighthouse_at_sunset.png/480px-Lighthouse_at_sunset.png",
                          "mime": "image/png",
                          "extmetadata": {
                            "Artist": { "value": "<a href=\"https://commons.wikimedia.org/wiki/User:Jane\">Jane &amp; Doe</a>" },
                            "LicenseShortName": { "value": "CC BY-SA 4.0" }
                          }
                        }]
                      },
                      "102": {
                        "index": 1,
                        "title": "File:Coastal_beacon.webp",
                        "imageinfo": [{
                          "url": "https://upload.wikimedia.org/wikipedia/commons/c/c3/Coastal_beacon.webp",
                          "thumburl": "https://upload.wikimedia.org/wikipedia/commons/thumb/c/c3/Coastal_beacon.webp/480px-Coastal_beacon.webp",
                          "mime": "image/webp",
                          "extmetadata": {
                            "LicenseShortName": { "value": "CC0" }
                          }
                        }]
                      }
                    }
                  }
                }
                """.trimIndent()

            val transport =
                FakeTransport { url ->
                    if (url.contains("wikipedia.org")) {
                        WikimediaHttpResponse(200, wikiJson)
                    } else {
                        WikimediaHttpResponse(200, commonsJson)
                    }
                }
            val repo = WikimediaDictionaryImageSearchRepository(transport)

            val results = repo.search("Faro", language = "es").getOrThrow()

            assertEquals(3, results.size)
            assertEquals("https://upload.wikimedia.org/wikipedia/commons/a/a1/Faro_hero.jpg", results[0].url)
            assertEquals("Wikipedia (ES)", results[0].attribution)
            // Commons results preserve `index` order (102 before 101)
            assertEquals("Coastal beacon", results[1].title)
            assertEquals("CC0", results[1].attribution)
            assertEquals("Lighthouse at sunset", results[2].title)
            assertEquals("Jane & Doe · CC BY-SA 4.0", results[2].attribution)
            assertTrue(transport.requestedUrls[0].startsWith("https://es.wikipedia.org/api/rest_v1/page/summary/Faro"))
            assertTrue(transport.requestedUrls[1].contains("gsrnamespace=6"))
            assertTrue(transport.requestedUrls[1].contains("iiurlwidth=480"))
            assertTrue(transport.requestedUrls[1].contains("gsrlimit=8"))
        }

    @Test
    fun `search filters out non-raster MIME types and SVG Wikipedia images`() =
        runTest {
            val wikiSvg =
                """
                {
                  "title": "Icon",
                  "thumbnail": { "source": "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Icon.svg/320px-Icon.svg.png" },
                  "originalimage": { "source": "https://upload.wikimedia.org/wikipedia/commons/a/a1/Icon.svg" }
                }
                """.trimIndent()
            val commonsMixed =
                """
                {
                  "query": {
                    "pages": {
                      "1": { "index": 1, "title": "File:Vector.svg", "imageinfo": [{ "url": "https://upload.wikimedia.org/Vector.svg", "mime": "image/svg+xml" }] },
                      "2": { "index": 2, "title": "File:Doc.pdf", "imageinfo": [{ "url": "https://upload.wikimedia.org/Doc.pdf", "mime": "application/pdf" }] },
                      "3": { "index": 3, "title": "File:Anim.gif", "imageinfo": [{ "url": "https://upload.wikimedia.org/Anim.gif", "mime": "image/gif" }] },
                      "4": { "index": 4, "title": "File:Photo.jpg", "imageinfo": [{ "url": "https://upload.wikimedia.org/Photo.jpg", "mime": "image/jpeg" }] }
                    }
                  }
                }
                """.trimIndent()

            val repo =
                WikimediaDictionaryImageSearchRepository(
                    FakeTransport { url ->
                        if (url.contains("wikipedia.org")) {
                            WikimediaHttpResponse(200, wikiSvg)
                        } else {
                            WikimediaHttpResponse(200, commonsMixed)
                        }
                    },
                )

            val results = repo.search("icon", "en").getOrThrow()

            assertEquals(1, results.size)
            assertEquals("https://upload.wikimedia.org/Photo.jpg", results.single().url)
            assertEquals("Wikimedia Commons", results.single().attribution)
        }

    @Test
    fun `search deduplicates matching files across Wikipedia and Commons and caps at 6`() =
        runTest {
            val wikiJson =
                """
                {
                  "title": "Tree",
                  "thumbnail": { "source": "https://upload.wikimedia.org/thumb/Oak.jpg/320px-Oak.jpg" },
                  "originalimage": { "source": "https://upload.wikimedia.org/Oak.jpg" }
                }
                """.trimIndent()
            val pagesJson =
                (1..8).joinToString(",") { idx ->
                    val fileName = if (idx == 1) "Oak.jpg" else "Tree_$idx.jpg"
                    """
                    "$idx": {
                      "index": $idx,
                      "title": "File:$fileName",
                      "imageinfo": [{
                        "url": "https://upload.wikimedia.org/$fileName",
                        "thumburl": "https://upload.wikimedia.org/thumb/$fileName/480px-$fileName",
                        "mime": "image/jpeg"
                      }]
                    }
                    """.trimIndent()
                }
            val commonsJson = """{"query":{"pages":{$pagesJson}}}"""

            val repo =
                WikimediaDictionaryImageSearchRepository(
                    FakeTransport { url ->
                        if (url.contains("wikipedia.org")) {
                            WikimediaHttpResponse(200, wikiJson)
                        } else {
                            WikimediaHttpResponse(200, commonsJson)
                        }
                    },
                )

            val results = repo.search("tree", "en").getOrThrow()

            assertEquals(6, results.size)
            assertEquals("https://upload.wikimedia.org/Oak.jpg", results[0].url)
            assertEquals("https://upload.wikimedia.org/Tree_2.jpg", results[1].url)
            assertEquals("https://upload.wikimedia.org/Tree_6.jpg", results[5].url)
        }

    @Test
    fun `search still returns Commons results when Wikipedia returns 404`() =
        runTest {
            val commonsJson =
                """
                {
                  "query": {
                    "pages": {
                      "1": {
                        "index": 1,
                        "title": "File:Sample.jpg",
                        "imageinfo": [{ "url": "https://upload.wikimedia.org/Sample.jpg", "mime": "image/jpeg" }]
                      }
                    }
                  }
                }
                """.trimIndent()
            val repo =
                WikimediaDictionaryImageSearchRepository(
                    FakeTransport { url ->
                        if (url.contains("wikipedia.org")) {
                            WikimediaHttpResponse(404, """{"type":"not_found"}""")
                        } else {
                            WikimediaHttpResponse(200, commonsJson)
                        }
                    },
                )

            val results = repo.search("efimero", "es").getOrThrow()
            assertEquals(1, results.size)
            assertEquals("https://upload.wikimedia.org/Sample.jpg", results.single().url)
        }

    @Test
    fun `search returns failure when both endpoints throw transport errors`() =
        runTest {
            val repo =
                WikimediaDictionaryImageSearchRepository(
                    FakeTransport { throw IOException("offline") },
                )

            val result = repo.search("faro", "es")
            assertTrue(result.isFailure)
        }

    @Test
    fun `search returns empty list for blank query without making HTTP requests`() =
        runTest {
            val transport = FakeTransport { error("should not be called") }
            val repo = WikimediaDictionaryImageSearchRepository(transport)

            val result = repo.search("   ", "es").getOrThrow()
            assertTrue(result.isEmpty())
            assertTrue(transport.requestedUrls.isEmpty())
        }
}
