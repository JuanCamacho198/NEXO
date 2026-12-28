package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogMediaType
import com.nexo.domain.model.catalogError
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder

const val DOAB_BASE_URL = "https://directory.doabooks.org"
const val OAPEN_OPDS_URL = "https://library.oapen.org/opds"
const val DOAB_OAPEN_ID_PREFIX = "doab-oapen:"

private const val OAPEN_SUBPREFIX = "oapen:"
private const val OAPEN_ACCEPT = "application/atom+xml, application/xml;q=0.9, */*;q=0.8"
private const val MIME_EPUB = "application/epub+zip"
private const val MIME_PDF = "application/pdf"

private val DOAB_LANGUAGE_CLAUSES =
    mapOf(
        "es" to """dc.language:(spa OR Spanish OR es)""",
        "en" to """dc.language:(eng OR English OR en)""",
        "fr" to """dc.language:(fre OR fra OR French OR fr)""",
        "de" to """dc.language:(ger OR deu OR German OR de)""",
        "pt" to """dc.language:(por OR Portuguese OR pt)""",
        "it" to """dc.language:(ita OR Italian OR it)""",
    )

@Serializable
data class DoabMetadataEntry(
    val key: String = "",
    val value: String = "",
    val language: String? = null,
)

@Serializable
data class DoabBitstream(
    val name: String = "",
    val mimeType: String = "",
    val retrieveLink: String = "",
    val bundleName: String = "",
)

@Serializable
data class DoabItemDto(
    val uuid: String = "",
    val handle: String = "",
    val name: String = "",
    val metadata: List<DoabMetadataEntry> = emptyList(),
    val bitstreams: List<DoabBitstream> = emptyList(),
)

/**
 * Builds the Lucene query for DOAB REST search (`https://directory.doabooks.org/rest/search`).
 * Defaults to ES + EN Open Access books when no language filter is provided.
 */
fun buildDoabSearchQuery(
    query: String,
    language: String?,
): String {
    val clauses = mutableListOf<String>()
    val trimmed = query.trim()
    if (trimmed.isNotEmpty()) {
        val escaped = trimmed.replace("\"", "\\\"")
        clauses += """(dc.title:("$escaped") OR dc.contributor.author:("$escaped") OR dc.subject:("$escaped"))"""
    }
    val langCode = normalizeOpdsLanguage(language)
    val langClause =
        if (langCode != null) {
            DOAB_LANGUAGE_CLAUSES[langCode] ?: """dc.language:($langCode)"""
        } else {
            """dc.language:(spa OR Spanish OR es OR eng OR English OR en)"""
        }
    clauses += langClause
    return clauses.joinToString(" AND ")
}

/**
 * Open Access eBooks datasource combining:
 * - **DOAB REST JSON API** (`https://directory.doabooks.org/rest/search`) for
 *   keyword and language-filtered search (ES + EN, EPUB & PDF).
 * - **OAPEN OPDS 1.2 feed** (`https://library.oapen.org/opds`) reusing
 *   [OpdsCatalogParser] for featured / catalog browsing.
 */
open class DoabOapenDataSource(
    private val transport: CatalogHttpTransport,
    private val doabBaseUrl: String = DOAB_BASE_URL,
    private val oapenOpdsUrl: String = OAPEN_OPDS_URL,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    open suspend fun search(
        query: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        val offset = (page - 1) * size
        val lucene = buildDoabSearchQuery(query, language)
        val url =
            "$doabBaseUrl/rest/search?query=${lucene.encodeDoabParam()}" +
                "&expand=metadata,bitstreams&limit=$size&offset=$offset"
        val res = transport.getWithRetry(url)
        val items = json.decodeFromString<List<DoabItemDto>>(res.body)
        val books = items.mapNotNull { mapDoabItem(it, doabBaseUrl) }.take(size)
        val total = if (items.size >= size) offset + books.size + 1 else offset + books.size
        return CatalogSearchResult(books, total)
    }

    /**
     * Featured / browse shelf powered by the OAPEN OPDS 1.2 feed (reusing
     * [OpdsCatalogParser]), with optional ES/EN language filtering.
     */
    open suspend fun featured(
        @Suppress("UNUSED_PARAMETER") sort: CatalogFeaturedSort,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult {
        if (page > 1) return CatalogSearchResult(emptyList(), 0)
        val size = clampPageSize(pageSize)
        val normalizedLang = normalizeOpdsLanguage(language)
        val res = transport.getWithRetry(oapenOpdsUrl, extraHeaders = mapOf("Accept" to OAPEN_ACCEPT))
        val feed = OpdsCatalogParser.parse(res.body, baseUrl = oapenOpdsUrl)
        val books =
            feed.entries
                .mapNotNull { entry -> mapOapenOpdsEntry(entry) }
                .filter { book ->
                    normalizedLang == null ||
                        book.languages.isEmpty() ||
                        normalizedLang in book.languages
                }.take(size)
        val total = feed.totalResults ?: books.size
        return CatalogSearchResult(books, total)
    }

    open suspend fun getById(rawId: String): CatalogBook {
        val trimmed = rawId.trim()
        if (trimmed.isEmpty()) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown doab/oapen id $rawId")
        }
        if (trimmed.startsWith(OAPEN_SUBPREFIX)) {
            val res = transport.getWithRetry(oapenOpdsUrl, extraHeaders = mapOf("Accept" to OAPEN_ACCEPT))
            val feed = OpdsCatalogParser.parse(res.body, baseUrl = oapenOpdsUrl)
            val targetId = DOAB_OAPEN_ID_PREFIX + trimmed
            return feed.entries
                .mapNotNull(::mapOapenOpdsEntry)
                .firstOrNull { it.id == targetId }
                ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "oapen book unavailable: $rawId")
        }
        val url = "$doabBaseUrl/rest/items/${trimmed.encodeDoabParam()}?expand=metadata,bitstreams"
        val res = transport.getWithRetry(url)
        val item = json.decodeFromString<DoabItemDto>(res.body)
        return mapDoabItem(item, doabBaseUrl)
            ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "doab book unavailable: $rawId")
    }
}

fun mapDoabItem(
    item: DoabItemDto,
    doabBaseUrl: String = DOAB_BASE_URL,
): CatalogBook? {
    val rawId = item.uuid.trim().ifEmpty { item.handle.trim() }
    val title =
        item.metadata
            .firstOrNull { it.key == "dc.title" }
            ?.value
            ?.trim()
            .orEmpty()
            .ifEmpty { item.name.trim() }
    if (rawId.isEmpty() || title.isEmpty()) return null

    val authors =
        item.metadata
            .filter { it.key == "dc.contributor.author" || it.key == "dc.contributor.editor" }
            .map { it.value.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    val description =
        item.metadata
            .firstOrNull { it.key == "dc.description.abstract" || it.key == "dc.description" }
            ?.value
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    val languages =
        item.metadata
            .filter { it.key == "dc.language" || it.key == "dc.language.iso" }
            .mapNotNull { normalizeOpdsLanguage(it.value) }
            .distinct()

    val subjects =
        item.metadata
            .filter { it.key == "dc.subject" || it.key == "dc.subject.classification" }
            .map { it.value.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(8)

    val isbns =
        item.metadata
            .filter { it.key == "dc.identifier.isbn" || it.key == "oapen.identifier.isbn" }
            .map { it.value.trim() }

    val formats = linkedMapOf<String, String>()
    var coverUrl: String? = null
    for (bitstream in item.bitstreams) {
        val url = resolveHttpsUrl(doabBaseUrl, bitstream.retrieveLink.trim()) ?: continue
        val mime =
            bitstream.mimeType
                .substringBefore(';')
                .trim()
                .lowercase()
        val lowerName = bitstream.name.lowercase()
        when {
            bitstream.bundleName.equals("THUMBNAIL", ignoreCase = true) || mime.startsWith("image/") -> {
                if (coverUrl == null) coverUrl = url
            }
            mime == MIME_EPUB || lowerName.endsWith(".epub") -> {
                if (!formats.containsKey(MIME_EPUB)) formats[MIME_EPUB] = url
            }
            mime == MIME_PDF || lowerName.endsWith(".pdf") -> {
                if (!formats.containsKey(MIME_PDF)) formats[MIME_PDF] = url
            }
        }
    }

    val options = extractCatalogDownloadOptions(formats)
    if (options.isEmpty()) return null

    return CatalogBook(
        id = DOAB_OAPEN_ID_PREFIX + rawId,
        provider = BUILTIN_DOAB_OAPEN,
        title = title,
        authors = authors,
        coverUrl = coverUrl,
        languages = languages,
        subjects = subjects,
        downloadUrl = options.firstOrNull()?.url,
        description = description,
        isPublicDomain = true,
        formats = formats,
        downloadOptions = options,
        isbn13 = firstIsbn13(isbns),
        isbn10 = firstIsbn10(isbns),
        mediaType = CatalogMediaType.BOOK,
    )
}

fun mapOapenOpdsEntry(entry: OpdsEntry): CatalogBook? {
    val slug =
        entry.id
            .trim()
            .substringAfterLast('/')
            .substringAfterLast(':')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
    if (slug.isEmpty()) return null
    return entry.toCatalogBook(
        idPrefix = DOAB_OAPEN_ID_PREFIX + OAPEN_SUBPREFIX,
        provider = BUILTIN_DOAB_OAPEN,
        rawId = slug,
        isPublicDomain = true,
        requireDownload = true,
    )
}

private fun String.encodeDoabParam(): String = URLEncoder.encode(this, Charsets.UTF_8.name()).replace("+", "%20")
