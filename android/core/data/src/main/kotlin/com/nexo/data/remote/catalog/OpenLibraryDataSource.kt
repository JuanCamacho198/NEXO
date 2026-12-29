package com.nexo.data.remote.catalog

import com.nexo.domain.discover.DiscoverLanguageFilter
import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.catalogError
import com.nexo.domain.model.isCatalogError
import kotlinx.serialization.json.Json
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

const val OPEN_LIBRARY_BASE_URL = "https://openlibrary.org"
const val OPEN_LIBRARY_COVERS_BASE_URL = "https://covers.openlibrary.org"

data class OpenLibraryCoverSearchQuery(
    val title: String,
    val author: String? = null,
    val isbn13: String? = null,
)

/**
 * Open Library datasource — relevance enrichment + cover fallback.
 * Enforces the 1s anonymous courtesy gap between calls via a rate limiter.
 */
open class OpenLibraryDataSource(
    private val transport: CatalogHttpTransport,
    private val limiter: RateLimiter = RateLimiter(OL_MIN_GAP_MS),
    private val baseUrl: String = OPEN_LIBRARY_BASE_URL,
    private val coversBaseUrl: String = OPEN_LIBRARY_COVERS_BASE_URL,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    /** Search usable-public docs only; borrow-restricted docs are dropped. */
    open suspend fun search(
        query: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
    ): CatalogSearchResult = search(query, page, pageSize, language = null, sort = DiscoverSortOrder.RELEVANCE)

    /** Search usable-public docs with optional ISO-639-1 [language] (mapped to ISO-639-2) and [sort] order. */
    open suspend fun search(
        query: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String?,
        sort: DiscoverSortOrder = DiscoverSortOrder.RELEVANCE,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        limiter.waitForSlot()
        try {
            val olLang = DiscoverLanguageFilter.fromCode(language).iso639_2
            val langParam = olLang?.let { "&language=${it.encode()}" }.orEmpty()
            val sortParam =
                when (sort) {
                    DiscoverSortOrder.RELEVANCE -> ""
                    DiscoverSortOrder.POPULAR -> "&sort=rating"
                    DiscoverSortOrder.NEWEST -> "&sort=new"
                }
            val params = "q=${query.encode()}&page=$page&limit=$size$langParam$sortParam"
            val res = transport.getWithRetry("$baseUrl/search.json?$params")
            val data = json.decodeFromString<OpenLibrarySearchResponse>(res.body)
            val books = data.docs.mapNotNull(::mapOpenLibraryDoc).take(size)
            return CatalogSearchResult(books, data.numFound ?: books.size)
        } catch (err: Throwable) {
            if (isCatalogError(err)) throw err
            throw catalogError(CatalogErrorCode.NETWORK_ERROR, "openlibrary request failed")
        }
    }

    /**
     * Looks up candidate Open Library cover URLs for a book in the user's
     * library by ISBN and/or title + author. Unlike [search], this does not
     * filter by `ebook_access == "public"` because copyrighted library books
     * still have official Open Library covers.
     */
    open suspend fun searchCoverCandidates(query: OpenLibraryCoverSearchQuery): List<String> {
        val candidates = linkedSetOf<String>()
        val rawIsbn = query.isbn13.orEmpty().filter { it.isDigit() || it == 'X' || it == 'x' }
        if (rawIsbn.length == ISBN13_LEN || rawIsbn.length == ISBN10_LEN) {
            candidates.add("$coversBaseUrl/b/isbn/$rawIsbn-L.jpg?default=false")
            candidates.add("$coversBaseUrl/b/isbn/$rawIsbn-M.jpg?default=false")
        }

        val title = query.title.trim()
        val author = query.author?.trim()?.takeIf { it.isNotEmpty() }

        try {
            val docs = queryCoverDocs(title, author, rawIsbn)
            val ranked =
                docs
                    .filter { (it.coverId ?: 0) > 0 }
                    .sortedByDescending { scoreCoverDoc(it, title, author) }
            for (doc in ranked.take(MAX_COVER_DOCS)) {
                val coverId = doc.coverId ?: continue
                candidates.add("$coversBaseUrl/b/id/$coverId-L.jpg?default=false")
                candidates.add("$coversBaseUrl/b/id/$coverId-M.jpg?default=false")
            }
        } catch (err: Throwable) {
            // If we already have ISBN candidates, still let the caller try them.
            if (candidates.isEmpty()) {
                if (isCatalogError(err)) throw err
                throw catalogError(CatalogErrorCode.NETWORK_ERROR, "openlibrary cover search failed")
            }
        }

        return candidates.toList()
    }

    private suspend fun queryCoverDocs(
        title: String,
        author: String?,
        rawIsbn: String,
    ): List<OpenLibraryDoc> {
        if (title.isNotEmpty()) {
            val authorParam = author?.let { "&author=${it.encode()}" }.orEmpty()
            val primaryDocs =
                fetchCoverSearchDocs(
                    "title=${title.encode()}$authorParam&limit=$COVER_SEARCH_LIMIT&fields=${COVER_FIELDS.encode()}",
                )
            if (author != null && primaryDocs.none { (it.coverId ?: 0) > 0 }) {
                return fetchCoverSearchDocs(
                    "title=${title.encode()}&limit=$COVER_SEARCH_LIMIT&fields=${COVER_FIELDS.encode()}",
                )
            }
            return primaryDocs
        }
        if (rawIsbn.length == ISBN13_LEN || rawIsbn.length == ISBN10_LEN) {
            return fetchCoverSearchDocs(
                "q=${"isbn:$rawIsbn".encode()}&limit=$ISBN_SEARCH_LIMIT&fields=${COVER_FIELDS.encode()}",
            )
        }
        return emptyList()
    }

    private suspend fun fetchCoverSearchDocs(queryString: String): List<OpenLibraryDoc> {
        limiter.waitForSlot()
        val res = transport.getWithRetry("$baseUrl/search.json?$queryString")
        return json.decodeFromString<OpenLibrarySearchResponse>(res.body).docs
    }

    private fun scoreCoverDoc(
        doc: OpenLibraryDoc,
        title: String,
        author: String?,
    ): Int {
        var score = 0
        val targetTitle = normalizeCoverToken(title)
        val docTitle = normalizeCoverToken(doc.title)
        if (targetTitle.isNotEmpty() && docTitle.isNotEmpty()) {
            score +=
                when {
                    docTitle == targetTitle -> SCORE_EXACT_TITLE
                    docTitle.contains(targetTitle) || targetTitle.contains(docTitle) -> SCORE_PARTIAL_TITLE
                    else -> 0
                }
        }
        val targetAuthor = author?.let(::normalizeCoverToken).orEmpty()
        if (targetAuthor.isNotEmpty() && doc.authorName.isNotEmpty()) {
            val authorWords = targetAuthor.split(' ').filter { it.isNotEmpty() }
            val matched =
                doc.authorName.any { candidate ->
                    val norm = normalizeCoverToken(candidate)
                    norm.isNotEmpty() &&
                        (
                            norm == targetAuthor ||
                                norm.contains(targetAuthor) ||
                                authorWords.all { word -> norm.contains(word) }
                        )
                }
            if (matched) score += SCORE_AUTHOR_MATCH
        }
        return score
    }

    private fun normalizeCoverToken(value: String): String {
        val decomposed = Normalizer.normalize(value.lowercase(Locale.US), Normalizer.Form.NFD)
        return DIACRITICS_REGEX
            .replace(decomposed, "")
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
    }

    private fun String.encode(): String = URLEncoder.encode(this, Charsets.UTF_8.name())

    private companion object {
        const val COVER_FIELDS = "key,title,author_name,cover_i,isbn"
        const val COVER_SEARCH_LIMIT = 5
        const val ISBN_SEARCH_LIMIT = 3
        const val MAX_COVER_DOCS = 3
        const val ISBN10_LEN = 10
        const val ISBN13_LEN = 13
        const val SCORE_EXACT_TITLE = 100
        const val SCORE_PARTIAL_TITLE = 50
        const val SCORE_AUTHOR_MATCH = 60
        val DIACRITICS_REGEX = Regex("\\p{Mn}+")
        val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
    }
}
