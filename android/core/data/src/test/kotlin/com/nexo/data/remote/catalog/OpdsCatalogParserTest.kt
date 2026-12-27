package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogMediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpdsCatalogParserTest {
    private val opdsFixture =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <feed xmlns="http://www.w3.org/2005/Atom"
              xmlns:dcterms="http://purl.org/dc/terms/"
              xmlns:opensearch="http://a9.com/-/spec/opensearch/1.1/">
          <title>Sample OPDS 1.2 Catalog</title>
          <opensearch:totalResults>42</opensearch:totalResults>
          <link rel="next" type="application/atom+xml;profile=opds-catalog" href="/catalog?page=2"/>
          <entry>
            <id>urn:uuid:book-1</id>
            <title>Don Quijote de la Mancha</title>
            <author>
              <name>Miguel de Cervantes Saavedra</name>
            </author>
            <dcterms:language>spa</dcterms:language>
            <summary type="html">&lt;p&gt;Classic &amp;amp; timeless novel.&lt;/p&gt;</summary>
            <category term="fiction" label="Fiction"/>
            <category term="classics" label="Classics"/>
            <link rel="http://opds-spec.org/image" type="image/jpeg" href="/covers/quijote.jpg"/>
            <link rel="http://opds-spec.org/image/thumbnail" type="image/jpeg" href="/covers/quijote-thumb.jpg"/>
            <link rel="http://opds-spec.org/acquisition/open-access" type="application/epub+zip" href="/books/quijote.epub"/>
            <link rel="http://opds-spec.org/acquisition" type="application/pdf" href="/books/quijote.pdf"/>
            <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="http://insecure.example.org/quijote.epub"/>
          </entry>
          <entry>
            <id>urn:uuid:book-2</id>
            <title>Cleartext Only</title>
            <author><name>Anon</name></author>
            <link rel="http://opds-spec.org/acquisition" type="application/epub+zip" href="http://insecure.example.org/only.epub"/>
          </entry>
        </feed>
        """.trimIndent()

    @Test
    fun parsesFeedMetadataEntriesAndRelativeHttpsLinks() {
        val feed = OpdsCatalogParser.parse(opdsFixture, baseUrl = "https://catalog.example.org/opds/")

        assertEquals("Sample OPDS 1.2 Catalog", feed.title)
        assertEquals(42, feed.totalResults)
        assertEquals("https://catalog.example.org/catalog?page=2", feed.nextPageUrl)
        assertEquals(2, feed.entries.size)

        val first = feed.entries[0]
        assertEquals("urn:uuid:book-1", first.id)
        assertEquals("Don Quijote de la Mancha", first.title)
        assertEquals(listOf("Miguel de Cervantes Saavedra"), first.authors)
        assertEquals(listOf("es"), first.languages)
        assertEquals("Classic & timeless novel.", first.summary)
        assertEquals(listOf("Fiction", "Classics"), first.subjects)
        assertEquals("https://catalog.example.org/covers/quijote.jpg", first.coverUrl)
        assertEquals(2, first.acquisitionLinks.size)
        assertEquals("https://catalog.example.org/books/quijote.epub", first.acquisitionLinks[0].href)
        assertEquals("https://catalog.example.org/books/quijote.pdf", first.acquisitionLinks[1].href)

        val book =
            first.toCatalogBook(
                idPrefix = "sample:",
                provider = "builtin:sample",
                rawId = "book-1",
            )
        requireNotNull(book)
        assertEquals("sample:book-1", book.id)
        assertEquals("https://catalog.example.org/books/quijote.epub", book.downloadUrl)
        assertEquals(listOf("epub", "pdf"), book.downloadOptions.map { it.format })
        assertEquals(CatalogMediaType.BOOK, book.mediaType)
        assertEquals(true, book.isPublicDomain)

        val secondBook =
            feed.entries[1].toCatalogBook(
                idPrefix = "sample:",
                provider = "builtin:sample",
                rawId = "book-2",
            )
        assertNull(secondBook)
    }

    @Test
    fun malformedXmlCollapsesCleanlyToEmptyFeed() {
        val feed = OpdsCatalogParser.parse("<feed><entry><title>broken", baseUrl = "https://catalog.example.org/")
        assertTrue(feed.entries.isEmpty())
        assertNull(feed.nextPageUrl)
    }
}
