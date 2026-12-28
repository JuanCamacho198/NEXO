package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogMediaType
import com.nexo.domain.model.catalogError
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLDecoder
import java.net.URLEncoder

const val WIKISOURCE_ID_PREFIX = "wikisource:"
const val WIKISOURCE_WS_EXPORT_BASE_URL = "https://ws-export.wmcloud.org"

/**
 * MediaWiki `pilimit` caps at 50 for non-bot requests; requesting 50 items
 * per call compensates for pages filtered out when they carry no cover image.
 */
const val WIKISOURCE_MEDIAWIKI_FETCH_LIMIT = 50

private const val MIME_EPUB = "application/epub+zip"
private const val WIKISOURCE_MAX_SUBJECTS = 8
private val WIKISOURCE_DEFAULT_LANGUAGES = listOf("es", "en")
private val WIKISOURCE_FEATURED_CATEGORY_BY_LANG =
    mapOf(
        "es" to "Categoría:Novelas",
        "en" to "Category:Novels",
        "fr" to "Catégorie:Romans",
        "de" to "Kategorie:Roman",
        "pt" to "Categoria:Romances",
        "it" to "Categoria:Romanzi",
    )

@Serializable
data class MediaWikiCategory(
    val title: String = "",
)

@Serializable
data class MediaWikiThumbnail(
    val source: String? = null,
    val width: Int? = null,
    val height: Int? = null,
)

@Serializable
data class MediaWikiPageDetail(
    @SerialName("pageid") val pageId: Int? = null,
    val title: String = "",
    val extract: String? = null,
    val thumbnail: MediaWikiThumbnail? = null,
    val categories: List<MediaWikiCategory> = emptyList(),
    val missing: String? = null,
)

@Serializable
data class MediaWikiQueryBody(
    val pages: Map<String, MediaWikiPageDetail> = emptyMap(),
)

@Serializable
data class MediaWikiContinue(
    @SerialName("gsroffset") val gsrOffset: Int? = null,
    @SerialName("gcmcontinue") val gcmContinue: String? = null,
)

@Serializable
data class MediaWikiPageDetailResponse(
    val query: MediaWikiQueryBody? = null,
    @SerialName("continue") val continueToken: MediaWikiContinue? = null,
)

/** Builds the direct DRM-free EPUB export URL on Wikimedia `ws-export`. */
fun wikisourceEpubUrl(
    lang: String,
    title: String,
    exportBaseUrl: String = WIKISOURCE_WS_EXPORT_BASE_URL,
): String {
    val cleanLang = normalizeWikisourceLang(lang)
    val pageSlug = title.trim().replace(Regex("\\s+"), "_")
    return "$exportBaseUrl/?lang=${cleanLang.encodeWsParam()}&format=epub&page=${pageSlug.encodeWsParam()}"
}

/** Encodes a Wikisource book id (`wikisource:{lang}:{encodedTitle}`). */
fun wikisourceBookId(
    lang: String,
    title: String,
): String {
    val cleanLang = normalizeWikisourceLang(lang)
    val pageSlug = title.trim().replace(Regex("\\s+"), "_")
    return "$WIKISOURCE_ID_PREFIX$cleanLang:${pageSlug.encodeWsParam()}"
}

/** Parses `rawId` (`{lang}:{encodedTitle}`) into `(lang, decodedTitle)`. */
fun parseWikisourceRawId(rawId: String): Pair<String, String>? {
    val colonIndex = rawId.indexOf(':')
    if (colonIndex <= 0 || colonIndex == rawId.lastIndex) return null
    val lang = normalizeWikisourceLang(rawId.substring(0, colonIndex))
    val encodedTitle = rawId.substring(colonIndex + 1).trim()
    if (encodedTitle.isEmpty()) return null
    val decoded =
        try {
            URLDecoder.decode(encodedTitle, Charsets.UTF_8.name()).replace('_', ' ').trim()
        } catch (_: IllegalArgumentException) {
            return null
        }
    if (decoded.isEmpty()) return null
    return lang to decoded
}

/**
 * Datasource for Wikisource (`es.wikisource.org` / `en.wikisource.org`) over
 * the MediaWiki Action API (`generator=search` & `generator=categorymembers`
 * with `prop=pageimages|extracts|categories`), delivering direct EPUB downloads
 * via `https://ws-export.wmcloud.org/?lang={lang}&format=epub&page={encodedTitle}`.
 *
 * Listing methods (`search` and `featured`) exclude entries without an HTTPS
 * `thumbnail.source` cover image and request up to 50 candidates (`pilimit=50`)
 * to keep shelves full; [getById] still succeeds when a page has no cover.
 */
open class WikisourceDataSource(
    private val transport: CatalogHttpTransport,
    private val exportBaseUrl: String = WIKISOURCE_WS_EXPORT_BASE_URL,
    private val apiBaseUrlForLang: (String) -> String = { lang -> "https://$lang.wikisource.org" },
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    open suspend fun search(
        query: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) {
            return featured(CatalogFeaturedSort.POPULAR, page, pageSize, language)
        }
        val size = clampPageSize(pageSize)
        val langs = resolveLanguages(language)
        if (langs.size == 1) {
            return searchOneLang(langs.first(), trimmedQuery, page, size)
        }

        val perLangBooks = mutableListOf<List<CatalogBook>>()
        var total = 0
        var lastError: Throwable? = null
        for (lang in langs) {
            try {
                val res = searchOneLang(lang, trimmedQuery, page, size)
                perLangBooks += res.books
                total += res.totalCount
            } catch (err: Throwable) {
                lastError = err
            }
        }
        if (perLangBooks.isEmpty() && lastError != null) throw lastError
        return CatalogSearchResult(interleaveBooks(perLangBooks, size), total)
    }

    open suspend fun featured(
        @Suppress("UNUSED_PARAMETER") sort: CatalogFeaturedSort,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult {
        if (page > 1) return CatalogSearchResult(emptyList(), 0)
        val size = clampPageSize(pageSize)
        val langs = resolveLanguages(language)
        if (langs.size == 1) {
            return categoryOneLang(langs.first(), size)
        }

        val perLangBooks = mutableListOf<List<CatalogBook>>()
        var total = 0
        var lastError: Throwable? = null
        for (lang in langs) {
            try {
                val res = categoryOneLang(lang, size)
                perLangBooks += res.books
                total += res.totalCount
            } catch (err: Throwable) {
                lastError = err
            }
        }
        if (perLangBooks.isEmpty() && lastError != null) throw lastError
        return CatalogSearchResult(interleaveBooks(perLangBooks, size), total)
    }

    /**
     * Fetches detail metadata for a single Wikisource page. Succeeds even when
     * the page carries no cover thumbnail.
     */
    open suspend fun getById(rawId: String): CatalogBook {
        val (lang, title) =
            parseWikisourceRawId(rawId)
                ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown wikisource id $rawId")
        val url = buildDetailUrl(lang, title)
        val res = transport.getWithRetry(url)
        val parsed = json.decodeFromString<MediaWikiPageDetailResponse>(res.body)
        val page =
            parsed.query
                ?.pages
                ?.values
                ?.firstOrNull { it.missing == null && (it.pageId ?: -1) > 0 }
                ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "wikisource page unavailable: $rawId")
        return mapWikisourcePageDetail(lang, page, exportBaseUrl, requireCover = false)
            ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "wikisource page unavailable: $rawId")
    }

    private suspend fun searchOneLang(
        lang: String,
        query: String,
        page: Int,
        size: Int,
    ): CatalogSearchResult {
        val offset = (page.coerceAtLeast(1) - 1) * WIKISOURCE_MEDIAWIKI_FETCH_LIMIT
        val url = buildSearchUrl(lang, query, WIKISOURCE_MEDIAWIKI_FETCH_LIMIT, offset)
        val res = transport.getWithRetry(url)
        val parsed = json.decodeFromString<MediaWikiPageDetailResponse>(res.body)
        val books =
            parsed.query
                ?.pages
                ?.values
                .orEmpty()
                .mapNotNull { mapWikisourcePageDetail(lang, it, exportBaseUrl, requireCover = true) }
                .take(size)
        val pageOffset = (page.coerceAtLeast(1) - 1) * size
        val hasMore = parsed.continueToken?.gsrOffset != null
        val total = if (hasMore) pageOffset + books.size + 1 else pageOffset + books.size
        return CatalogSearchResult(books, total)
    }

    private suspend fun categoryOneLang(
        lang: String,
        size: Int,
    ): CatalogSearchResult {
        val category = WIKISOURCE_FEATURED_CATEGORY_BY_LANG[lang] ?: "Category:Novels"
        val url = buildCategoryUrl(lang, category, WIKISOURCE_MEDIAWIKI_FETCH_LIMIT)
        val res = transport.getWithRetry(url)
        val parsed = json.decodeFromString<MediaWikiPageDetailResponse>(res.body)
        val books =
            parsed.query
                ?.pages
                ?.values
                .orEmpty()
                .mapNotNull { mapWikisourcePageDetail(lang, it, exportBaseUrl, requireCover = true) }
                .take(size)
        return CatalogSearchResult(books, books.size)
    }

    internal fun buildSearchUrl(
        lang: String,
        query: String,
        limit: Int = WIKISOURCE_MEDIAWIKI_FETCH_LIMIT,
        offset: Int = 0,
    ): String {
        val base = apiBaseUrlForLang(lang)
        val clamped = limit.coerceIn(1, WIKISOURCE_MEDIAWIKI_FETCH_LIMIT)
        return "$base/w/api.php?action=query&generator=search&gsrsearch=${query.encodeWsParam()}" +
            "&gsrnamespace=0&gsrlimit=$clamped&gsroffset=$offset" +
            "&prop=pageimages|extracts|categories&exintro=1&explaintext=1&exchars=320" +
            "&piprop=thumbnail&pithumbsize=400&pilimit=$clamped&cllimit=$WIKISOURCE_MAX_SUBJECTS&format=json"
    }

    internal fun buildCategoryUrl(
        lang: String,
        categoryTitle: String,
        limit: Int = WIKISOURCE_MEDIAWIKI_FETCH_LIMIT,
    ): String {
        val base = apiBaseUrlForLang(lang)
        val clamped = limit.coerceIn(1, WIKISOURCE_MEDIAWIKI_FETCH_LIMIT)
        return "$base/w/api.php?action=query&generator=categorymembers&gcmtitle=${categoryTitle.encodeWsParam()}" +
            "&gcmnamespace=0&gcmtype=page&gcmlimit=$clamped" +
            "&prop=pageimages|extracts|categories&exintro=1&explaintext=1&exchars=320" +
            "&piprop=thumbnail&pithumbsize=400&pilimit=$clamped&cllimit=$WIKISOURCE_MAX_SUBJECTS&format=json"
    }

    internal fun buildDetailUrl(
        lang: String,
        title: String,
    ): String {
        val base = apiBaseUrlForLang(lang)
        return "$base/w/api.php?action=query&titles=${title.encodeWsParam()}" +
            "&prop=info|extracts|pageimages|categories&exintro=1&explaintext=1" +
            "&piprop=thumbnail&pithumbsize=400&cllimit=$WIKISOURCE_MAX_SUBJECTS&format=json"
    }

    private fun resolveLanguages(language: String?): List<String> {
        val normalized = normalizeOpdsLanguage(language)
        return if (normalized != null) listOf(normalized) else WIKISOURCE_DEFAULT_LANGUAGES
    }

    private fun interleaveBooks(
        lists: List<List<CatalogBook>>,
        limit: Int,
    ): List<CatalogBook> {
        val out = mutableListOf<CatalogBook>()
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) {
                    out += list[i]
                    if (out.size >= limit) return out
                }
            }
        }
        return out
    }
}

fun mapWikisourcePageDetail(
    lang: String,
    page: MediaWikiPageDetail,
    exportBaseUrl: String = WIKISOURCE_WS_EXPORT_BASE_URL,
    requireCover: Boolean = false,
): CatalogBook? {
    if (page.missing != null) return null
    val title = page.title.trim()
    if (title.isEmpty() || title.contains('/')) return null

    val cover =
        page.thumbnail
            ?.source
            ?.trim()
            ?.takeIf { it.startsWith("https://") }
    if (requireCover && cover == null) return null

    val cleanLang = normalizeWikisourceLang(lang)
    val epubUrl = wikisourceEpubUrl(cleanLang, title, exportBaseUrl)
    val formats = mapOf(MIME_EPUB to epubUrl)
    val options = extractCatalogDownloadOptions(formats)
    val subjects =
        page.categories
            .mapNotNull { cat ->
                val raw = cat.title.trim()
                val clean = raw.substringAfter(':', raw).trim()
                clean.takeIf { it.isNotEmpty() }
            }.distinct()
            .take(WIKISOURCE_MAX_SUBJECTS)

    return CatalogBook(
        id = wikisourceBookId(cleanLang, title),
        provider = BUILTIN_WIKISOURCE,
        title = title,
        authors = emptyList(),
        coverUrl = cover,
        languages = listOf(cleanLang),
        subjects = subjects,
        downloadUrl = epubUrl,
        description = page.extract?.trim()?.takeIf { it.isNotEmpty() },
        isPublicDomain = true,
        formats = formats,
        downloadOptions = options,
        mediaType = CatalogMediaType.BOOK,
    )
}

private fun normalizeWikisourceLang(raw: String): String = normalizeOpdsLanguage(raw) ?: "en"

private fun String.encodeWsParam(): String = URLEncoder.encode(this, Charsets.UTF_8.name()).replace("+", "%20")
