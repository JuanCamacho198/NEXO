package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.catalogError
import java.net.URLEncoder

const val GUTENBERG_OPDS_CATALOG_URL = "https://m.gutenberg.org/ebooks.opds/"
const val GUTENBERG_OPDS_SEARCH_URL = "https://www.gutenberg.org/ebooks/search.opds/"
const val GUTENBERG_OPDS_BASE_URL = "https://www.gutenberg.org"
const val GUTENBERG_OPDS_ID_PREFIX = "gutenberg-opds:"

private const val GUTENBERG_OPDS_ACCEPT = "application/atom+xml, application/xml;q=0.9, */*;q=0.8"
private const val MIME_EPUB = "application/epub+zip"
private val GUTENBERG_ID_REGEX = Regex("/ebooks/(\\d+)")

/**
 * Extracts the numeric Project Gutenberg ebook id from an OPDS entry `<id>`
 * or `<link>` URL (e.g. `https://www.gutenberg.org/ebooks/2000.opds` -> `2000`).
 */
fun extractGutenbergOpdsNumericId(raw: String): Int? =
    GUTENBERG_ID_REGEX
        .find(raw)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()
        ?.takeIf { it >= 1 }

/**
 * Official Project Gutenberg OPDS 1.2 datasource backed by [OpdsCatalogParser].
 *
 * - Root / browse catalog: `https://m.gutenberg.org/ebooks.opds/`
 * - Search / featured: `https://www.gutenberg.org/ebooks/search.opds/?query=...`
 * - Item detail: `https://www.gutenberg.org/ebooks/{id}.opds`
 */
open class ProjectGutenbergOpdsDataSource(
    private val transport: CatalogHttpTransport,
    private val catalogUrl: String = GUTENBERG_OPDS_CATALOG_URL,
    private val searchUrl: String = GUTENBERG_OPDS_SEARCH_URL,
    private val baseUrl: String = GUTENBERG_OPDS_BASE_URL,
) {
    open suspend fun search(
        query: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        val normalizedLang = normalizeOpdsLanguage(language)
        val trimmedQuery = query.trim()

        val url = buildSearchUrl(trimmedQuery, page, size, normalizedLang)
        val res = transport.getWithRetry(url, extraHeaders = mapOf("Accept" to GUTENBERG_OPDS_ACCEPT))
        val feed = OpdsCatalogParser.parse(res.body, baseUrl = url)
        val books =
            feed.entries
                .mapNotNull { entry -> mapGutenbergOpdsEntry(entry, baseUrl) }
                .filter { book ->
                    normalizedLang == null ||
                        book.languages.isEmpty() ||
                        normalizedLang in book.languages
                }.take(size)
        val total = feed.totalResults ?: computeTotalFromOpds(page, size, books.size, feed.nextPageUrl != null)
        return CatalogSearchResult(books, total)
    }

    open suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        val normalizedLang = normalizeOpdsLanguage(language)
        val sortParam =
            when (sort) {
                CatalogFeaturedSort.POPULAR -> "downloads"
                CatalogFeaturedSort.NEWEST -> "release_date"
            }
        val params = mutableListOf("sort_order=$sortParam")
        if (normalizedLang != null) {
            params += "query=${"l.$normalizedLang".encodeQuery()}"
        }
        if (page > 1) {
            params += "start_index=${(page - 1) * size + 1}"
        }
        val url = "$searchUrl?${params.joinToString("&")}"
        val res = transport.getWithRetry(url, extraHeaders = mapOf("Accept" to GUTENBERG_OPDS_ACCEPT))
        val feed = OpdsCatalogParser.parse(res.body, baseUrl = url)
        val books =
            feed.entries
                .mapNotNull { entry -> mapGutenbergOpdsEntry(entry, baseUrl) }
                .take(size)
        val total = feed.totalResults ?: computeTotalFromOpds(page, size, books.size, feed.nextPageUrl != null)
        return CatalogSearchResult(books, total)
    }

    open suspend fun getById(numericId: Int): CatalogBook {
        if (numericId < 1) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown gutenberg opds id $numericId")
        }
        val url = "$baseUrl/ebooks/$numericId.opds"
        val res = transport.getWithRetry(url, extraHeaders = mapOf("Accept" to GUTENBERG_OPDS_ACCEPT))
        val feed = OpdsCatalogParser.parse(res.body, baseUrl = url)
        val entry =
            feed.entries.firstOrNull { extractGutenbergOpdsNumericId(it.id) == numericId }
                ?: feed.entries.firstOrNull()
                ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "gutenberg opds book $numericId unavailable")
        return mapGutenbergOpdsEntry(entry, baseUrl, fallbackNumericId = numericId)
            ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "gutenberg opds book $numericId unavailable")
    }

    internal fun buildSearchUrl(
        trimmedQuery: String,
        page: Int,
        pageSize: Int,
        normalizedLang: String?,
    ): String {
        if (trimmedQuery.isEmpty() && normalizedLang == null && page <= 1) {
            return catalogUrl
        }
        val effectiveQuery =
            when {
                trimmedQuery.isNotEmpty() && normalizedLang != null -> "$trimmedQuery l.$normalizedLang"
                trimmedQuery.isNotEmpty() -> trimmedQuery
                normalizedLang != null -> "l.$normalizedLang"
                else -> ""
            }
        val params = mutableListOf<String>()
        if (effectiveQuery.isNotEmpty()) {
            params += "query=${effectiveQuery.encodeQuery()}"
        }
        if (page > 1) {
            params += "start_index=${(page - 1) * pageSize + 1}"
        }
        return if (params.isEmpty()) catalogUrl else "$searchUrl?${params.joinToString("&")}"
    }

    private fun computeTotalFromOpds(
        page: Int,
        pageSize: Int,
        countOnPage: Int,
        hasNext: Boolean,
    ): Int {
        val offset = (page - 1) * pageSize
        return if (hasNext) offset + countOnPage + 1 else offset + countOnPage
    }

    private fun String.encodeQuery(): String = URLEncoder.encode(this, Charsets.UTF_8.name()).replace("+", "%20")
}

fun mapGutenbergOpdsEntry(
    entry: OpdsEntry,
    baseUrl: String = GUTENBERG_OPDS_BASE_URL,
    fallbackNumericId: Int? = null,
): CatalogBook? {
    val numericId =
        extractGutenbergOpdsNumericId(entry.id)
            ?: entry.alternateUrl?.let(::extractGutenbergOpdsNumericId)
            ?: fallbackNumericId
            ?: return null

    // Gutenberg OPDS search entries sometimes point to the detail entry instead
    // of inlining the EPUB enclosure; fall back to the canonical DRM-free EPUB3
    // endpoint when no acquisition link was inlined.
    val fallbackFormats =
        if (entry.acquisitionLinks.isEmpty()) {
            mapOf(MIME_EPUB to "$baseUrl/ebooks/$numericId.epub3.images")
        } else {
            emptyMap()
        }

    return entry.toCatalogBook(
        idPrefix = GUTENBERG_OPDS_ID_PREFIX,
        provider = BUILTIN_GUTENBERG_OPDS,
        rawId = numericId.toString(),
        isPublicDomain = true,
        coverFallback = gutenbergCoverUrl(numericId),
        extraFormats = fallbackFormats,
        requireDownload = true,
    )
}
