package com.nexo.data.remote.catalog

import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.catalogError
import kotlinx.serialization.json.Json
import java.net.URLEncoder

const val GUTENDEX_BASE_URL = "https://gutendex.com"

/**
 * Gutendex datasource — metadata/download authority (`copyright=false`).
 * Ktor transport + identified UA; PD filtering happens in the mapper.
 */
open class GutendexDataSource(
    private val transport: CatalogHttpTransport,
    private val baseUrl: String = GUTENDEX_BASE_URL,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    /** Search PD books; in-copyright records are excluded by the mapper. */
    open suspend fun search(
        query: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
    ): CatalogSearchResult = search(query, page, pageSize, language = null, sort = DiscoverSortOrder.RELEVANCE)

    /** Search PD books with optional ISO-639-1 [language] and [sort] order. */
    open suspend fun search(
        query: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String?,
        sort: DiscoverSortOrder = DiscoverSortOrder.RELEVANCE,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        val langParam =
            language
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?.let { "&languages=${it.encode()}" }
                .orEmpty()
        val sortParam =
            when (sort) {
                DiscoverSortOrder.RELEVANCE -> ""
                DiscoverSortOrder.POPULAR -> "&sort=popular"
                DiscoverSortOrder.NEWEST -> "&sort=descending"
            }
        val params = "search=${query.encode()}&page=$page$langParam$sortParam"
        val res = transport.getWithRetry("$baseUrl/books/?$params")
        val data = json.decodeFromString<GutendexSearchResponse>(res.body)
        val books = data.results.mapNotNull(::mapGutendexBook).take(size)
        return CatalogSearchResult(books, data.count ?: books.size)
    }

    /**
     * Featured rail page. The ordering is a closed enum because an invalid
     * upstream `sort` value hangs the call; only verified literals are emitted.
     */
    open suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
    ): CatalogSearchResult = featured(sort, page, pageSize, language = null)

    /** Featured rail page with optional ISO-639-1 [language] filter. */
    open suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String?,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        val sortParam =
            when (sort) {
                CatalogFeaturedSort.POPULAR -> "sort=popular"
                CatalogFeaturedSort.NEWEST -> "sort=descending"
            }
        val langParam =
            language
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?.let { "&languages=${it.encode()}" }
                .orEmpty()
        val params = "$sortParam&page=$page$langParam"
        val res = transport.getWithRetry("$baseUrl/books/?$params")
        val data = json.decodeFromString<GutendexSearchResponse>(res.body)
        val books = data.results.mapNotNull(::mapGutendexBook).take(size)
        CatalogRailLog.responded(
            "gutendex:featured:$sort",
            params,
            res.status,
            data.results.size,
            books.size,
        )
        return CatalogSearchResult(books, data.count ?: books.size)
    }

    /**
     * Topic shelf page: Gutendex's own `?topic=` selector. This is a DIFFERENT
     * parameter from `search` and it is not interchangeable: measured live,
     * `?topic=science%20fiction` answers 3 530 books while
     * `?search=science%20fiction` answers 6. The term must come from the closed
     * [com.nexo.domain.discover.TOPIC_ROTATION] table — like `sort`, `topic` is a
     * parameter where an unverified literal is not a filter but a full scan.
     */
    open suspend fun topic(
        term: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
    ): CatalogSearchResult = topic(term, page, pageSize, language = null)

    /** Topic shelf page with optional ISO-639-1 [language] filter and [sort] order. */
    open suspend fun topic(
        term: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String?,
        sort: DiscoverSortOrder = DiscoverSortOrder.RELEVANCE,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        val langParam =
            language
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
                ?.let { "&languages=${it.encode()}" }
                .orEmpty()
        val sortParam =
            when (sort) {
                DiscoverSortOrder.RELEVANCE -> ""
                DiscoverSortOrder.POPULAR -> "&sort=popular"
                DiscoverSortOrder.NEWEST -> "&sort=descending"
            }
        val params = "topic=${term.encode()}&page=$page$langParam$sortParam"
        val res = transport.getWithRetry("$baseUrl/books/?$params")
        val data = json.decodeFromString<GutendexSearchResponse>(res.body)
        val books = data.results.mapNotNull(::mapGutendexBook).take(size)
        CatalogRailLog.responded("gutendex:topic:$term", params, res.status, data.results.size, books.size)
        return CatalogSearchResult(books, data.count ?: books.size)
    }

    /** Fetch one book by numeric id; unknown ids surface NOT_FOUND. */
    open suspend fun getById(numericId: Int): CatalogBook {
        val res = transport.getWithRetry("$baseUrl/books/$numericId/")
        val record = json.decodeFromString<GutendexRecord>(res.body)
        return mapGutendexBook(record)
            ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "gutendex book $numericId unavailable")
    }

    private fun String.encode(): String = URLEncoder.encode(this, Charsets.UTF_8.name())
}
