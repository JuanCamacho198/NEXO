package com.nexo.domain.discover

import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogDownloadOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverFiltersTest {
    private fun sampleBook(
        id: String = "gutendex:1",
        languages: List<String> = listOf("en"),
        downloadUrl: String? = null,
        downloadOptions: List<CatalogDownloadOption> = emptyList(),
    ) = CatalogBook(
        id = id,
        provider = "builtin:gutendex",
        title = "Title",
        authors = listOf("Author"),
        coverUrl = null,
        languages = languages,
        subjects = emptyList(),
        downloadUrl = downloadUrl,
        downloadOptions = downloadOptions,
    )

    @Test
    fun languageFilter_mapsIso639_1AndIso639_2Codes() {
        assertEquals(DiscoverLanguageFilter.ES, DiscoverLanguageFilter.fromCode("es"))
        assertEquals(DiscoverLanguageFilter.ES, DiscoverLanguageFilter.fromCode("spa"))
        assertEquals(DiscoverLanguageFilter.ES, DiscoverLanguageFilter.fromCode("es-MX"))
        assertEquals(DiscoverLanguageFilter.EN, DiscoverLanguageFilter.fromCode("en"))
        assertEquals(DiscoverLanguageFilter.EN, DiscoverLanguageFilter.fromCode("eng"))
        assertEquals(DiscoverLanguageFilter.FR, DiscoverLanguageFilter.fromCode("fr"))
        assertEquals(DiscoverLanguageFilter.FR, DiscoverLanguageFilter.fromCode("fre"))
        assertEquals(DiscoverLanguageFilter.DE, DiscoverLanguageFilter.fromCode("de"))
        assertEquals(DiscoverLanguageFilter.DE, DiscoverLanguageFilter.fromCode("ger"))
        assertEquals(DiscoverLanguageFilter.PT, DiscoverLanguageFilter.fromCode("pt"))
        assertEquals(DiscoverLanguageFilter.PT, DiscoverLanguageFilter.fromCode("por"))
        assertEquals(DiscoverLanguageFilter.IT, DiscoverLanguageFilter.fromCode("it"))
        assertEquals(DiscoverLanguageFilter.IT, DiscoverLanguageFilter.fromCode("ita"))
        assertEquals(DiscoverLanguageFilter.ALL, DiscoverLanguageFilter.fromCode(null))
        assertEquals(DiscoverLanguageFilter.ALL, DiscoverLanguageFilter.fromCode("xx"))
    }

    @Test
    fun filters_activeCountAndHasActiveFiltersReflectNonDefaults() {
        val defaults = DiscoverFilters()
        assertEquals(0, defaults.activeCount)
        assertFalse(defaults.hasActiveFilters)

        val partial =
            DiscoverFilters(
                language = DiscoverLanguageFilter.ES,
                downloadableOnly = true,
            )
        assertEquals(2, partial.activeCount)
        assertTrue(partial.hasActiveFilters)

        val allSet =
            DiscoverFilters(
                language = DiscoverLanguageFilter.FR,
                downloadableOnly = true,
                format = DiscoverFormatFilter.EPUB,
                sort = DiscoverSortOrder.NEWEST,
            )
        assertEquals(4, allSet.activeCount)
        assertTrue(allSet.hasActiveFilters)
    }

    @Test
    fun clientFilters_applyDownloadableOnlyAndFormatCleanly() {
        val epubOpt = CatalogDownloadOption("epub", "https://example.org/1.epub", "EPUB", isRecommended = true)
        val pdfOpt = CatalogDownloadOption("pdf", "https://example.org/2.pdf", "PDF")

        val epubBook = sampleBook(id = "1", downloadUrl = epubOpt.url, downloadOptions = listOf(epubOpt))
        val pdfBook = sampleBook(id = "2", downloadUrl = pdfOpt.url, downloadOptions = listOf(pdfOpt))
        val metadataOnly = sampleBook(id = "3", downloadUrl = null, downloadOptions = emptyList())
        val books = listOf(epubBook, pdfBook, metadataOnly)

        val downloadable = books.applyClientFilters(DiscoverFilters(downloadableOnly = true))
        assertEquals(listOf("1", "2"), downloadable.map { it.id })

        val epubOnly = books.applyClientFilters(DiscoverFilters(format = DiscoverFormatFilter.EPUB))
        assertEquals(listOf("1"), epubOnly.map { it.id })

        val pdfOnly = books.applyClientFilters(DiscoverFilters(downloadableOnly = true, format = DiscoverFormatFilter.PDF))
        assertEquals(listOf("2"), pdfOnly.map { it.id })
    }

    @Test
    fun matchesLanguage_filtersWhenBookLanguagesNonEmptyAndKeepsUnknown() {
        val esBook = sampleBook(id = "1", languages = listOf("es"))
        val enBook = sampleBook(id = "2", languages = listOf("en"))
        val unknownLangBook = sampleBook(id = "3", languages = emptyList())

        assertTrue(esBook.matchesLanguage("es"))
        assertFalse(enBook.matchesLanguage("es"))
        assertTrue(unknownLangBook.matchesLanguage("es"))
        assertTrue(enBook.matchesLanguage(null))
    }
}
