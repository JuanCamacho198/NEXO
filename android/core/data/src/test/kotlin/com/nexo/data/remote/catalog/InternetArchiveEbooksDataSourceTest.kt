package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.CatalogMediaType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class InternetArchiveEbooksDataSourceTest {
    private val searchFixture =
        """
        {
          "response": {
            "numFound": 2,
            "docs": [
              {
                "identifier": "donquijotedelam00cerv",
                "title": "Don Quijote de la Mancha",
                "creator": "Miguel de Cervantes",
                "language": ["spa"],
                "description": "Public domain Spanish classic",
                "subject": ["Spanish literature", "Novels"],
                "format": ["EPUB", "Text PDF", "Metadata"]
              },
              {
                "identifier": "moby_dick_1851",
                "title": "Moby-Dick",
                "creator": ["Herman Melville"],
                "language": "English",
                "format": ["Text PDF"]
              }
            ]
          }
        }
        """.trimIndent()

    private val metadataFixture =
        """
        {
          "metadata": {
            "identifier": "donquijotedelam00cerv",
            "title": "Don Quijote de la Mancha",
            "creator": "Miguel de Cervantes",
            "language": "spa",
            "description": "Edición completa en dominio público",
            "subject": ["Novels", "Classics"]
          },
          "files": [
            {"name": "donquijote_encrypted.epub", "format": "Encrypted EPUB"},
            {"name": "don quijote.epub", "format": "EPUB"},
            {"name": "donquijote.pdf", "format": "Text PDF"},
            {"name": "donquijote_meta.xml", "format": "Metadata"}
          ]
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
    fun queryFiltersTextsEpubOrTextPdfNotInCopyrightAndLanguage() {
        val qEs = buildInternetArchiveEbooksQuery("quijote", "es")
        assertTrue(qEs.contains("mediatype:texts"))
        assertTrue(qEs.contains("""format:(EPUB OR "Text PDF")"""))
        assertTrue(qEs.contains("possible_copyright_status:not_in_copyright"))
        assertTrue(qEs.contains("NOT access-restricted-item:true"))
        assertTrue(qEs.contains("language:(spa OR Spanish)"))

        val qEn = buildInternetArchiveEbooksQuery("", "en")
        assertTrue(qEn.contains("language:(eng OR English)"))
    }

    @Test
    fun searchMapsBooksWithEpubAndPdfHints() =
        runTest {
            val transport = FakeTransport { CatalogHttpResponse(200, searchFixture) }
            val ds = InternetArchiveEbooksDataSource(transport)

            val result = ds.search("quijote", page = 1, language = "es")

            assertEquals(1, transport.urls.size)
            assertTrue(transport.urls.first().contains("/advancedsearch.php?"))
            assertEquals(2, result.totalCount)
            assertEquals(2, result.books.size)

            val first = result.books[0]
            assertEquals("internet-archive-ebooks:donquijotedelam00cerv", first.id)
            assertEquals(BUILTIN_INTERNET_ARCHIVE_EBOOKS, first.provider)
            assertEquals(listOf("es"), first.languages)
            assertEquals(CatalogMediaType.BOOK, first.mediaType)
            assertEquals(true, first.isPublicDomain)
            assertEquals(
                "https://archive.org/download/donquijotedelam00cerv/donquijotedelam00cerv.epub",
                first.downloadUrl,
            )
            assertEquals(listOf("epub", "pdf"), first.downloadOptions.map { it.format })

            val second = result.books[1]
            assertEquals(listOf("en"), second.languages)
            assertEquals(listOf("pdf"), second.downloadOptions.map { it.format })
        }

    @Test
    fun getBookDetailResolvesUnencryptedEpubAndPdfFromMetadata() =
        runTest {
            val transport = FakeTransport { CatalogHttpResponse(200, metadataFixture) }
            val provider = InternetArchiveEbooksCatalogProvider(InternetArchiveEbooksDataSource(transport))

            val book = provider.getDetails("internet-archive-ebooks:donquijotedelam00cerv")

            assertEquals("internet-archive-ebooks:donquijotedelam00cerv", book.id)
            assertEquals(
                "https://archive.org/download/donquijotedelam00cerv/don%20quijote.epub",
                book.downloadUrl,
            )
            assertEquals(
                "https://archive.org/download/donquijotedelam00cerv/donquijote.pdf",
                book.formats["application/pdf"],
            )
            assertEquals(listOf("epub", "pdf"), book.downloadOptions.map { it.format })
            assertEquals(CatalogMediaType.BOOK, book.mediaType)
        }

    @Test
    fun providerRejectsInvalidPrefixWithNotFound() =
        runTest {
            val transport = FakeTransport { CatalogHttpResponse(200, metadataFixture) }
            val provider = InternetArchiveEbooksCatalogProvider(InternetArchiveEbooksDataSource(transport))

            try {
                provider.getDetails("gutendex:123")
                fail("expected CatalogException")
            } catch (err: CatalogException) {
                assertEquals(CatalogErrorCode.NOT_FOUND, err.code)
            }
            assertTrue(transport.urls.isEmpty())
        }

    @Test
    fun searchFiltersOutPdfDriveTitlesCaseInsensitively() =
        runTest {
            val fixtureWithPdfDrive =
                """
                {
                  "response": {
                    "numFound": 3,
                    "docs": [
                      {
                        "identifier": "donquijotedelam00cerv",
                        "title": "Don Quijote de la Mancha",
                        "creator": "Miguel de Cervantes",
                        "language": ["spa"],
                        "format": ["EPUB"]
                      },
                      {
                        "identifier": "atomic_habits_pdfdrive",
                        "title": "Atomic Habits ( PDFDrive )",
                        "creator": "James Clear",
                        "language": "English",
                        "format": ["Text PDF"]
                      },
                      {
                        "identifier": "other_pdfdrive_copy",
                        "title": "Some Book [pdfdrive.com]",
                        "creator": "Anon",
                        "language": "English",
                        "format": ["EPUB"]
                      }
                    ]
                  }
                }
                """.trimIndent()
            val transport = FakeTransport { CatalogHttpResponse(200, fixtureWithPdfDrive) }
            val ds = InternetArchiveEbooksDataSource(transport)

            val result = ds.search("", page = 1)

            assertEquals(
                listOf("internet-archive-ebooks:donquijotedelam00cerv"),
                result.books.map { it.id },
            )
        }

    @Test
    fun searchDropsItemsWithoutUnencryptedDownloadableFormatAndUsesUnifiedLabel() =
        runTest {
            val fixtureWithEncryptedAndMetadataOnly =
                """
                {
                  "response": {
                    "numFound": 3,
                    "docs": [
                      {
                        "identifier": "encrypted_only",
                        "title": "Encrypted Borrowing Book",
                        "creator": "Author",
                        "language": ["eng"],
                        "format": ["Encrypted EPUB", "LCP Encrypted PDF"]
                      },
                      {
                        "identifier": "metadata_only",
                        "title": "Metadata Only Item",
                        "creator": "Author",
                        "language": ["eng"],
                        "format": ["Metadata", "Item Tile"]
                      },
                      {
                        "identifier": "usable_classic",
                        "title": "Usable Public Domain Classic",
                        "creator": "Author",
                        "language": ["eng"],
                        "format": ["EPUB", "Metadata"]
                      }
                    ]
                  }
                }
                """.trimIndent()
            val transport = FakeTransport { CatalogHttpResponse(200, fixtureWithEncryptedAndMetadataOnly) }
            val ds = InternetArchiveEbooksDataSource(transport)

            val result = ds.search("classic", page = 1)

            assertEquals(listOf("internet-archive-ebooks:usable_classic"), result.books.map { it.id })
            val book = result.books.single()
            assertEquals(true, book.isPublicDomain)
            assertTrue(book.downloadUrl!!.startsWith("https://"))
            assertEquals("Internet Archive", PROVIDER_LABEL_INTERNET_ARCHIVE_EBOOKS)
        }

    @Test
    fun resolveFormatsSkipsPrivateAndEncryptedFiles() {
        val files =
            listOf(
                InternetArchiveFileDto(
                    name = "lending.epub",
                    format = "EPUB",
                    isPrivate = kotlinx.serialization.json.JsonPrimitive("true"),
                ),
                InternetArchiveFileDto(
                    name = "drm_encrypted.epub",
                    format = "Encrypted EPUB",
                ),
                InternetArchiveFileDto(
                    name = "public_copy.pdf",
                    format = "Text PDF",
                ),
            )

        val formats = resolveInternetArchiveEbookFormats("sample_id", files)

        assertEquals(1, formats.size)
        assertEquals(
            "https://archive.org/download/sample_id/public_copy.pdf",
            formats["application/pdf"],
        )
    }

    @Test
    fun queryIncludesSubjectAndLocalizedTermsForSpanishAdventure() {
        val q = buildInternetArchiveEbooksQuery("adventure", "es")

        assertTrue(q.contains("""title:("aventura" OR "aventuras" OR "adventure")"""))
        assertTrue(q.contains("""subject:("aventura" OR "aventuras" OR "adventure")"""))
        assertTrue(q.contains("language:(spa OR Spanish)"))
    }

    @Test
    fun queryIncludesSubjectClauseForGenericAndOtherLocalizedTopics() {
        val generic = buildInternetArchiveEbooksQuery("cervantes", "es")
        assertTrue(generic.contains("""subject:("cervantes")"""))

        val frenchScifi = buildInternetArchiveEbooksQuery("science fiction", "fr")
        assertTrue(frenchScifi.contains("""subject:("science-fiction" OR "science fiction")"""))
        assertTrue(frenchScifi.contains("language:(fre OR fra OR French)"))
    }
}
