package com.nexo.data.remote.catalog

import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.catalogError

/**
 * Built-in CatalogProvider adapters over the raw datasources.
 * Gutendex is metadata/download authority; Open Library enriches + cover
 * fallback at the composite level. Book-id formats stay byte-for-byte:
 * `gutendex:<numericId>` / `openlibrary:<key>` / `standard-ebooks:<slug>`.
 * Mirrors desktop `BuiltInCatalogProviders.ts`.
 */
open class GutendexCatalogProvider(
    private val ds: GutendexDataSource,
) : CatalogProvider {
    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult {
        val result = ds.search(query, page)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        val result =
            if (language.isNullOrBlank() && sort == DiscoverSortOrder.RELEVANCE) {
                ds.search(query, page)
            } else {
                ds.search(query, page, language = language, sort = sort)
            }
        return toPagedResult(result.books, page, result.totalCount)
    }

    /** Featured rails are served by Gutendex alone (POPULAR / NEWEST). */
    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
    ): PagedResult {
        val result = ds.featured(sort, page)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
    ): PagedResult {
        val result =
            if (language.isNullOrBlank()) {
                ds.featured(sort, page)
            } else {
                ds.featured(sort, page, language = language)
            }
        return toPagedResult(result.books, page, result.totalCount)
    }

    override fun supportsFeatured(): Boolean = true

    /** Topic rails are served by the Gutendex `?topic=` selector. */
    override suspend fun topic(
        term: String,
        page: Int,
    ): PagedResult {
        val result = ds.topic(term, page)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun topic(
        term: String,
        page: Int,
        language: String?,
    ): PagedResult = topic(term, page, language, DiscoverSortOrder.RELEVANCE)

    override suspend fun topic(
        term: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        val result = ds.topic(term, page, language = language?.takeIf { it.isNotBlank() }, sort = sort)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override fun supportsTopic(): Boolean = true

    /** Gutendex detail by numeric id; malformed ids reject NOT_FOUND. */
    override suspend fun getDetails(id: String): CatalogBook {
        if (!id.startsWith("gutendex:")) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        val numericId = id.removePrefix("gutendex:").toIntOrNull()
        if (numericId == null || numericId < 1) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        return ds.getById(numericId)
    }

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    override fun listSources(): List<CatalogSourceInfo> =
        listOf(
            CatalogSourceInfo(BUILTIN_GUTENDEX, PROVIDER_LABEL_GUTENDEX, CatalogSourceKind.BUILTIN),
        )
}

open class OpenLibraryCatalogProvider(
    private val ds: OpenLibraryDataSource,
) : CatalogProvider {
    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult {
        val result = ds.search(query, page)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        val result =
            if (language.isNullOrBlank() && sort == DiscoverSortOrder.RELEVANCE) {
                ds.search(query, page)
            } else {
                ds.search(query, page, language = language, sort = sort)
            }
        return toPagedResult(result.books, page, result.totalCount)
    }

    // NOTE: `featured` / `supportsFeatured` are deliberately left at the
    // fail-closed defaults. `/trending/*.json` returns 100 works but is dominated
    // by borrow-restricted in-copyright titles that mapOpenLibraryDoc drops, its
    // payloads are 274-319 KB, and the endpoint proved flaky - so no OL rail,
    // no new OL endpoint, and the rail simply auto-hides.

    /** OL ids are not detail-resolvable (NOT_FOUND — preserved contract). */
    override suspend fun getDetails(id: String): CatalogBook = throw catalogError(CatalogErrorCode.NOT_FOUND, "openlibrary ids are not detail-resolvable: $id")

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    override fun listSources(): List<CatalogSourceInfo> =
        listOf(
            CatalogSourceInfo(BUILTIN_OPENLIBRARY, PROVIDER_LABEL_OPENLIBRARY, CatalogSourceKind.BUILTIN),
        )
}

/**
 * Standard Ebooks: a first-party catalog over the public Atom acquisition feed.
 *
 * The two search doors stay distinct on purpose. `search` fails closed for a
 * keyword query (the feed has no query parameter, so it cannot honor one) and
 * answers the published shelf only for the blank term — which is exactly what
 * the composite's [CompositeCatalogProvider.searchSource] passes, because it
 * routes a per-source request through the owner's `search`. `supportsSearch`
 * is false, so no user search ever reaches this provider.
 *
 * `featured` stays at the fail-closed default: this source has no
 * [CatalogFeaturedSort] ordering, and the popular rail must stay Gutendex-only.
 */
open class StandardEbooksCatalogProvider(
    private val ds: StandardEbooksDataSource,
) : CatalogProvider {
    /** A keyword search cannot be honored (empty page, no I/O); blank = the shelf. */
    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult = search(query, page, language = null, sort = DiscoverSortOrder.RELEVANCE)

    /**
     * Standard Ebooks is English-only (`en`): skip network fetch and return
     * empty cleanly whenever a non-English language filter is active.
     */
    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        val normalizedLang = language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (normalizedLang != null && normalizedLang != "en" && normalizedLang != "eng") {
            return PagedResult(emptyList(), null, 0)
        }
        return if (query.isBlank()) {
            val result = ds.newest(page)
            toPagedResult(result.books, page, result.totalCount)
        } else {
            PagedResult(emptyList(), null, 0)
        }
    }

    /** Detail by namespaced id; malformed or unknown ids reject NOT_FOUND. */
    override suspend fun getDetails(id: String): CatalogBook {
        if (!id.startsWith(STANDARD_EBOOKS_ID_PREFIX)) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        return ds.getById(id)
    }

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    override fun supportsSearch(): Boolean = false

    override fun listSources(): List<CatalogSourceInfo> =
        listOf(
            CatalogSourceInfo(BUILTIN_STANDARD_EBOOKS, PROVIDER_LABEL_STANDARD_EBOOKS, CatalogSourceKind.BUILTIN),
        )
}

/**
 * LibriVox: public-domain audiobooks over the JSON feed and per-book RSS feeds.
 * Search/browse answers the feed page; detail fetches the JSON record plus its
 * RSS track list. Featured/topic fail closed like the other built-ins without
 * a verified ordering.
 */
open class LibriVoxCatalogProvider(
    private val ds: LibriVoxDataSource,
) : CatalogProvider {
    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult {
        val result = ds.search(query, page)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        val result =
            if (query.isBlank() && sort != DiscoverSortOrder.RELEVANCE) {
                val featuredSort =
                    if (sort == DiscoverSortOrder.NEWEST) CatalogFeaturedSort.NEWEST else CatalogFeaturedSort.POPULAR
                ds.featured(featuredSort, page, language = language)
            } else {
                ds.search(query, page, language = language)
            }
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
    ): PagedResult = featured(sort, page, language = null)

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
    ): PagedResult {
        val result = ds.featured(sort, page, language = language)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override fun supportsFeatured(): Boolean = true

    override suspend fun getDetails(id: String): CatalogBook {
        if (!id.startsWith(LIBRIVOX_ID_PREFIX)) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        val rawId = id.removePrefix(LIBRIVOX_ID_PREFIX)
        val numericId = rawId.toIntOrNull()
        if (numericId == null || numericId < 1) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        return ds.getBookDetail(rawId)
    }

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    override fun supportsSearch(): Boolean = true

    override fun listSources(): List<CatalogSourceInfo> =
        listOf(
            CatalogSourceInfo(BUILTIN_LIBRIVOX, PROVIDER_LABEL_LIBRIVOX, CatalogSourceKind.BUILTIN),
        )
}

/**
 * Internet Archive: public-domain `audio_bookspoetry` items (excluding the
 * LibriVox collection so the two built-ins do not duplicate each other).
 */
open class InternetArchiveCatalogProvider(
    private val ds: InternetArchiveDataSource,
) : CatalogProvider {
    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult {
        val result = ds.search(query, page)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        val result =
            if (query.isBlank() && sort != DiscoverSortOrder.RELEVANCE) {
                val featuredSort =
                    if (sort == DiscoverSortOrder.NEWEST) CatalogFeaturedSort.NEWEST else CatalogFeaturedSort.POPULAR
                ds.featured(featuredSort, page, language = language)
            } else {
                ds.search(query, page, language = language)
            }
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
    ): PagedResult = featured(sort, page, language = null)

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
    ): PagedResult {
        val result = ds.featured(sort, page, language = language)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override fun supportsFeatured(): Boolean = true

    override suspend fun getDetails(id: String): CatalogBook {
        if (!id.startsWith(INTERNET_ARCHIVE_ID_PREFIX)) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        val rawId = id.removePrefix(INTERNET_ARCHIVE_ID_PREFIX).trim()
        if (rawId.isEmpty() || rawId.contains('/')) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        return ds.getBookDetail(rawId)
    }

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    override fun supportsSearch(): Boolean = true

    override fun listSources(): List<CatalogSourceInfo> =
        listOf(
            CatalogSourceInfo(BUILTIN_INTERNET_ARCHIVE, PROVIDER_LABEL_INTERNET_ARCHIVE, CatalogSourceKind.BUILTIN),
        )
}

/**
 * Internet Archive eBooks: DRM-free public-domain texts (EPUB / Text PDF) from
 * `archive.org/advancedsearch.php` with `/metadata/{id}` file resolution.
 */
open class InternetArchiveEbooksCatalogProvider(
    private val ds: InternetArchiveEbooksDataSource,
) : CatalogProvider {
    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult {
        val result = ds.search(query, page)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        val result =
            if (query.isBlank() && sort != DiscoverSortOrder.RELEVANCE) {
                val featuredSort =
                    if (sort == DiscoverSortOrder.NEWEST) CatalogFeaturedSort.NEWEST else CatalogFeaturedSort.POPULAR
                ds.featured(featuredSort, page, language = language)
            } else {
                ds.search(query, page, language = language)
            }
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
    ): PagedResult = featured(sort, page, language = null)

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
    ): PagedResult {
        val result = ds.featured(sort, page, language = language)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override fun supportsFeatured(): Boolean = true

    override suspend fun getDetails(id: String): CatalogBook {
        if (!id.startsWith(INTERNET_ARCHIVE_EBOOKS_ID_PREFIX)) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        val rawId = id.removePrefix(INTERNET_ARCHIVE_EBOOKS_ID_PREFIX).trim()
        if (rawId.isEmpty() || rawId.contains('/')) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        return ds.getBookDetail(rawId)
    }

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    override fun supportsSearch(): Boolean = true

    override fun listSources(): List<CatalogSourceInfo> =
        listOf(
            CatalogSourceInfo(
                BUILTIN_INTERNET_ARCHIVE_EBOOKS,
                PROVIDER_LABEL_INTERNET_ARCHIVE_EBOOKS,
                CatalogSourceKind.BUILTIN,
            ),
        )
}

/**
 * Official Project Gutenberg OPDS 1.2 catalog provider.
 */
open class ProjectGutenbergOpdsCatalogProvider(
    private val ds: ProjectGutenbergOpdsDataSource,
) : CatalogProvider {
    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult {
        val result = ds.search(query, page)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        val result =
            if (query.isBlank() && sort != DiscoverSortOrder.RELEVANCE) {
                val featuredSort =
                    if (sort == DiscoverSortOrder.NEWEST) CatalogFeaturedSort.NEWEST else CatalogFeaturedSort.POPULAR
                ds.featured(featuredSort, page, language = language)
            } else {
                ds.search(query, page, language = language)
            }
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
    ): PagedResult = featured(sort, page, language = null)

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
    ): PagedResult {
        val result = ds.featured(sort, page, language = language)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override fun supportsFeatured(): Boolean = true

    override suspend fun getDetails(id: String): CatalogBook {
        if (!id.startsWith(GUTENBERG_OPDS_ID_PREFIX)) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        val numericId = id.removePrefix(GUTENBERG_OPDS_ID_PREFIX).toIntOrNull()
        if (numericId == null || numericId < 1) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        return ds.getById(numericId)
    }

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    override fun supportsSearch(): Boolean = true

    override fun listSources(): List<CatalogSourceInfo> =
        listOf(
            CatalogSourceInfo(
                BUILTIN_GUTENBERG_OPDS,
                PROVIDER_LABEL_GUTENBERG_OPDS,
                CatalogSourceKind.BUILTIN,
            ),
        )
}

/**
 * Wikisource MediaWiki + `ws-export` EPUB provider (`es.wikisource.org` /
 * `en.wikisource.org`).
 */
open class WikisourceCatalogProvider(
    private val ds: WikisourceDataSource,
) : CatalogProvider {
    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult {
        val result = ds.search(query, page)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        val result =
            if (query.isBlank() && sort != DiscoverSortOrder.RELEVANCE) {
                val featuredSort =
                    if (sort == DiscoverSortOrder.NEWEST) CatalogFeaturedSort.NEWEST else CatalogFeaturedSort.POPULAR
                ds.featured(featuredSort, page, language = language)
            } else {
                ds.search(query, page, language = language)
            }
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
    ): PagedResult = featured(sort, page, language = null)

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
    ): PagedResult {
        val result = ds.featured(sort, page, language = language)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override fun supportsFeatured(): Boolean = true

    override suspend fun getDetails(id: String): CatalogBook {
        if (!id.startsWith(WIKISOURCE_ID_PREFIX)) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        val rawId = id.removePrefix(WIKISOURCE_ID_PREFIX).trim()
        if (rawId.isEmpty()) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        return ds.getById(rawId)
    }

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    override fun supportsSearch(): Boolean = true

    override fun listSources(): List<CatalogSourceInfo> =
        listOf(
            CatalogSourceInfo(
                BUILTIN_WIKISOURCE,
                PROVIDER_LABEL_WIKISOURCE,
                CatalogSourceKind.BUILTIN,
            ),
        )
}

/**
 * DOAB / OAPEN Open Access eBooks provider (EPUB / PDF in ES + EN).
 */
open class DoabOapenCatalogProvider(
    private val ds: DoabOapenDataSource,
) : CatalogProvider {
    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult {
        val result = ds.search(query, page)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        val result =
            if (query.isBlank() && sort != DiscoverSortOrder.RELEVANCE) {
                val featuredSort =
                    if (sort == DiscoverSortOrder.NEWEST) CatalogFeaturedSort.NEWEST else CatalogFeaturedSort.POPULAR
                ds.featured(featuredSort, page, language = language)
            } else {
                ds.search(query, page, language = language)
            }
        return toPagedResult(result.books, page, result.totalCount)
    }

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
    ): PagedResult = featured(sort, page, language = null)

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
    ): PagedResult {
        val result = ds.featured(sort, page, language = language)
        return toPagedResult(result.books, page, result.totalCount)
    }

    override fun supportsFeatured(): Boolean = true

    override suspend fun getDetails(id: String): CatalogBook {
        if (!id.startsWith(DOAB_OAPEN_ID_PREFIX)) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        val rawId = id.removePrefix(DOAB_OAPEN_ID_PREFIX).trim()
        if (rawId.isEmpty()) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        }
        return ds.getById(rawId)
    }

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    override fun supportsSearch(): Boolean = true

    override fun listSources(): List<CatalogSourceInfo> =
        listOf(
            CatalogSourceInfo(
                BUILTIN_DOAB_OAPEN,
                PROVIDER_LABEL_DOAB_OAPEN,
                CatalogSourceKind.BUILTIN,
            ),
        )
}
