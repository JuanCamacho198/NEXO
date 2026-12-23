package com.nexo.data.remote.catalog

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class InternetArchiveDataSourceTest {
    @Test
    fun `search query excludes librivox and forwards language filter`() =
        runTest {
            val body =
                """
                {
                  "response": {
                    "numFound": 2,
                    "docs": [
                      {
                        "identifier": "odyssey_audio",
                        "title": "The Odyssey",
                        "creator": ["Homer", "Translator"],
                        "language": ["English", "eng"],
                        "description": "An epic poem."
                      },
                      {
                        "identifier": "es_cuentos",
                        "title": "Cuentos",
                        "creator": "Anonimo",
                        "language": "Spanish"
                      }
                    ]
                  }
                }
                """.trimIndent()
            val transport = FakeCatalogHttpTransport(handler = { CatalogHttpResponse(200, body) })
            val ds = InternetArchiveDataSource(transport)

            val result = ds.search("odyssey", page = 2, language = "es")

            val requestUrl = transport.requestedUrls.single()
            val query =
                URLDecoder.decode(
                    requestUrl.substringAfter("q=").substringBefore("&"),
                    Charsets.UTF_8.name(),
                )
            assertTrue(query.contains("collection:(audio_bookspoetry)"))
            assertTrue(query.contains("NOT collection:(librivoxaudio)"))
            assertTrue(query.contains("language:(spa OR Spanish)"))
            assertTrue(query.contains("title:(\"odyssey\")"))
            assertTrue(requestUrl.contains("fl[]=identifier"))
            assertTrue(requestUrl.contains("page=2"))
            assertTrue(requestUrl.contains("rows="))
            assertTrue(requestUrl.contains("output=json"))

            assertEquals(2, result.totalCount)
            assertEquals(2, result.books.size)
            val first = result.books.first()
            assertEquals("archive:odyssey_audio", first.id)
            assertEquals(BUILTIN_INTERNET_ARCHIVE, first.provider)
            assertEquals(listOf("Homer", "Translator"), first.authors)
            assertEquals("https://archive.org/services/img/odyssey_audio", first.coverUrl)
        }

    @Test
    fun `search query base always includes the exclusion even for blank query`() {
        val query = buildInternetArchiveQuery("", null)
        assertTrue(query.contains("collection:(audio_bookspoetry)"))
        assertTrue(query.contains("NOT collection:(librivoxaudio)"))
    }

    private fun j(value: String): JsonPrimitive = JsonPrimitive(value)

    @Test
    fun `track mapping prefers best bitrate and dedupes bitrate variants of one track`() {
        val files =
            listOf(
                InternetArchiveFileDto(name = "book_02_64kb.mp3", format = "64Kbps MP3", title = j("Chapter 2"), track = null, length = j("1:05"), size = j("100")),
                InternetArchiveFileDto(name = "book_01_64kb.mp3", format = "64Kbps MP3", title = j("Chapter 1"), track = j("1"), length = j("00:30.5"), size = j("90")),
                InternetArchiveFileDto(name = "book_01_128kb.mp3", format = "128Kbps MP3", title = j("Chapter 1"), track = j("1"), length = j("30.5"), size = j("120")),
                InternetArchiveFileDto(name = "book_01_vbr.mp3", format = "VBR MP3", title = j("Chapter 1"), track = j("1"), length = j("30.5"), size = j("140")),
                InternetArchiveFileDto(name = "book_02_128kb.mp3", format = "128Kbps MP3", title = j("Chapter 2"), track = null, length = j("1:05"), size = j("130")),
                InternetArchiveFileDto(name = "book_cover.jpg", format = "JPEG", title = j("Cover")),
            )

        val tracks = mapInternetArchiveTracks(files, "odyssey_audio")

        assertEquals(listOf("Chapter 1", "Chapter 2"), tracks.map { it.title })
        assertEquals("https://archive.org/download/odyssey_audio/book_01_vbr.mp3", tracks[0].remoteUrl)
        assertEquals("https://archive.org/download/odyssey_audio/book_02_128kb.mp3", tracks[1].remoteUrl)
        assertEquals(30_500L, tracks[0].durationMs)
        assertEquals(65_000L, tracks[1].durationMs)
        assertEquals(140L, tracks[0].byteSize)
        assertEquals(listOf(0, 1), tracks.map { it.index })
    }

    @Test
    fun `track mapping encodes spaces in remote urls and sorts natural track order`() {
        val files =
            listOf(
                InternetArchiveFileDto(name = "chapter 10.mp3", format = "VBR MP3", title = j("Ten")),
                InternetArchiveFileDto(name = "chapter 1.mp3", format = "VBR MP3", title = j("One")),
                InternetArchiveFileDto(name = "chapter 2.mp3", format = "VBR MP3", title = j("Two")),
            )
        val tracks = mapInternetArchiveTracks(files, "item-1")
        assertEquals(listOf("One", "Two", "Ten"), tracks.map { it.title })
        assertEquals("https://archive.org/download/item-1/chapter%201.mp3", tracks[0].remoteUrl)
    }

    @Test
    fun `getBookDetail maps metadata, cover, and playable tracks`() =
        runTest {
            val body =
                """
                {
                  "metadata": {
                    "identifier": "odyssey_audio",
                    "title": "The Odyssey",
                    "creator": "Homer",
                    "language": "English",
                    "description": "An epic poem.",
                    "subject": ["Poetry", "Classics"]
                  },
                  "files": [
                    {"name": "01.mp3", "format": "VBR MP3", "title": "Book 1", "track": "1", "length": "2:00", "size": "1000"},
                    {"name": "02.m4b", "format": "M4B", "title": "Book 2", "track": "2", "length": "90.0", "size": "2000"},
                    {"name": "cover.jpg", "format": "JPEG"}
                  ]
                }
                """.trimIndent()
            val transport = FakeCatalogHttpTransport(handler = { CatalogHttpResponse(200, body) })
            val provider = InternetArchiveCatalogProvider(InternetArchiveDataSource(transport))

            val book = provider.getDetails("archive:odyssey_audio")

            assertEquals("archive:odyssey_audio", book.id)
            assertEquals(BUILTIN_INTERNET_ARCHIVE, book.provider)
            assertEquals("The Odyssey", book.title)
            assertEquals(listOf("Homer"), book.authors)
            assertEquals("https://archive.org/services/img/odyssey_audio", book.coverUrl)
            assertEquals(listOf("en"), book.languages)
            assertEquals(listOf("Poetry", "Classics"), book.subjects)
            assertNotNull(book.tracks)
            assertEquals(2, book.tracks.size)
            assertEquals("Book 1", book.tracks[0].title)
            assertEquals(120_000L, book.tracks[0].durationMs)
            assertEquals(90_000L, book.tracks[1].durationMs)
            assertEquals(2, book.chapterCount)
            assertEquals(210, book.durationSeconds)
        }
}
