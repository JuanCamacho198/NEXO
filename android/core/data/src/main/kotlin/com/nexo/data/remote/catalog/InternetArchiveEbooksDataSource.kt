package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogMediaType
import com.nexo.domain.model.catalogError
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLEncoder

const val INTERNET_ARCHIVE_EBOOKS_ID_PREFIX = "internet-archive-ebooks:"

private const val IA_EBOOKS_MEDIATYPE_CLAUSE = "mediatype:texts"
private const val IA_EBOOKS_FORMAT_CLAUSE = """format:(EPUB OR "Text PDF")"""
private const val IA_EBOOKS_COPYRIGHT_CLAUSE = "possible_copyright_status:not_in_copyright"
private const val IA_EBOOKS_UNRESTRICTED_CLAUSE = "NOT access-restricted-item:true"

private const val MIME_EPUB = "application/epub+zip"
private const val MIME_PDF = "application/pdf"

@Serializable
data class InternetArchiveEbookSearchResponse(
    val response: InternetArchiveEbookSearchBody? = null,
)

@Serializable
data class InternetArchiveEbookSearchBody(
    @SerialName("numFound") val numFound: Int = 0,
    val docs: List<InternetArchiveEbookDocDto> = emptyList(),
)

@Serializable
data class InternetArchiveEbookDocDto(
    val identifier: JsonElement? = null,
    val title: JsonElement? = null,
    val creator: JsonElement? = null,
    val language: JsonElement? = null,
    val description: JsonElement? = null,
    val subject: JsonElement? = null,
    val format: JsonElement? = null,
    val downloads: JsonElement? = null,
)

/**
 * Localized equivalents for every closed topic in `TOPIC_ROTATION` so
 * Internet Archive Lucene queries (used as fallback for genre rails and
 * topic sections) find books whose title/subject/description are cataloged in
 * the reader's language (e.g. `"adventure"` + `"es"` → `"aventura" OR "aventuras" OR "adventure"`).
 */
private val LOCALIZED_TOPIC_TERMS: Map<String, Map<String, List<String>>> =
    mapOf(
        "science fiction" to
            mapOf(
                "es" to listOf("ciencia ficción", "ciencia ficcion", "science fiction"),
                "fr" to listOf("science-fiction", "science fiction"),
                "de" to listOf("science-fiction", "science fiction", "utopische"),
                "pt" to listOf("ficção científica", "ficcao cientifica", "science fiction"),
                "it" to listOf("fantascienza", "science fiction"),
            ),
        "adventure" to
            mapOf(
                "es" to listOf("aventura", "aventuras", "adventure"),
                "fr" to listOf("aventure", "aventures", "adventure"),
                "de" to listOf("abenteuer", "adventure"),
                "pt" to listOf("aventura", "aventuras", "adventure"),
                "it" to listOf("avventura", "avventure", "adventure"),
            ),
        "history" to
            mapOf(
                "es" to listOf("historia", "história", "history"),
                "fr" to listOf("histoire", "history"),
                "de" to listOf("geschichte", "history"),
                "pt" to listOf("história", "historia", "history"),
                "it" to listOf("storia", "history"),
            ),
        "travel" to
            mapOf(
                "es" to listOf("viajes", "viaje", "travel"),
                "fr" to listOf("voyage", "voyages", "travel"),
                "de" to listOf("reisen", "reise", "travel"),
                "pt" to listOf("viagem", "viagens", "travel"),
                "it" to listOf("viaggio", "viaggi", "travel"),
            ),
        "poetry" to
            mapOf(
                "es" to listOf("poesía", "poesia", "poemas", "poetry"),
                "fr" to listOf("poésie", "poesie", "poèmes", "poetry"),
                "de" to listOf("gedichte", "lyrik", "poesie", "poetry"),
                "pt" to listOf("poesia", "poemas", "poetry"),
                "it" to listOf("poesia", "poesie", "poetry"),
            ),
        "philosophy" to
            mapOf(
                "es" to listOf("filosofía", "filosofia", "philosophy"),
                "fr" to listOf("philosophie", "philosophy"),
                "de" to listOf("philosophie", "philosophy"),
                "pt" to listOf("filosofia", "philosophy"),
                "it" to listOf("filosofia", "philosophy"),
            ),
        "drama" to
            mapOf(
                "es" to listOf("teatro", "drama", "comedia"),
                "fr" to listOf("théâtre", "theatre", "drame", "drama"),
                "de" to listOf("drama", "theater", "schauspiel"),
                "pt" to listOf("teatro", "drama"),
                "it" to listOf("teatro", "dramma", "drama"),
            ),
        "romance" to
            mapOf(
                "es" to listOf("romance", "novela romántica", "amor"),
                "fr" to listOf("romance", "amour", "roman d'amour"),
                "de" to listOf("liebesroman", "romantik", "romance"),
                "pt" to listOf("romance", "amor"),
                "it" to listOf("romanzo rosa", "amore", "romance"),
            ),
        "mystery" to
            mapOf(
                "es" to listOf("misterio", "policiaca", "detectives", "mystery"),
                "fr" to listOf("mystère", "mystere", "policier", "mystery"),
                "de" to listOf("krimi", "kriminalroman", "geheimnis", "mystery"),
                "pt" to listOf("mistério", "misterio", "policial", "mystery"),
                "it" to listOf("mistero", "giallo", "mystery"),
            ),
        "horror" to
            mapOf(
                "es" to listOf("terror", "horror", "miedo"),
                "fr" to listOf("horreur", "terreur", "fantastique", "horror"),
                "de" to listOf("horror", "grusel", "schauerroman"),
                "pt" to listOf("terror", "horror"),
                "it" to listOf("orrore", "terrore", "horror"),
            ),
    )

private fun localizedQueryTerms(
    trimmedQuery: String,
    language: String?,
): List<String> {
    val lang =
        language
            ?.trim()
            ?.lowercase()
            ?.substringBefore('-')
            ?.substringBefore('_')
            ?.takeIf { it.isNotEmpty() }
            ?: return listOf(trimmedQuery)
    val localized = LOCALIZED_TOPIC_TERMS[trimmedQuery.lowercase()]?.get(lang)
    return localized?.distinct() ?: listOf(trimmedQuery)
}

/**
 * Builds the Lucene query against `archive.org/advancedsearch.php` restricted
 * strictly to DRM-free public-domain eBooks (`mediatype:texts`, EPUB/Text PDF,
 * `possible_copyright_status:not_in_copyright`).
 */
fun buildInternetArchiveEbooksQuery(
    query: String,
    language: String?,
): String {
    val clauses =
        mutableListOf(
            IA_EBOOKS_MEDIATYPE_CLAUSE,
            IA_EBOOKS_FORMAT_CLAUSE,
            IA_EBOOKS_COPYRIGHT_CLAUSE,
            IA_EBOOKS_UNRESTRICTED_CLAUSE,
        )
    val trimmedQuery = query.trim()
    if (trimmedQuery.isNotEmpty()) {
        val terms = localizedQueryTerms(trimmedQuery, language)
        val termExpr = terms.joinToString(" OR ") { "\"${it.replace("\"", "\\\"")}\"" }
        clauses += "(title:($termExpr) OR creator:($termExpr) OR description:($termExpr) OR subject:($termExpr))"
    }
    internetArchiveLanguageClause(language)?.let { clauses += "language:$it" }
    return clauses.joinToString(" AND ")
}

/** Builds the advanced-search URL for Internet Archive eBooks. */
fun buildInternetArchiveEbooksSearchUrl(
    query: String,
    page: Int,
    pageSize: Int,
    language: String?,
    baseUrl: String = INTERNET_ARCHIVE_BASE_URL,
    featuredSort: CatalogFeaturedSort? = null,
): String {
    val fields = listOf("identifier", "title", "creator", "language", "description", "subject", "format", "downloads")
    val fieldParams = fields.joinToString("&") { "fl[]=$it" }
    val encodedQuery = buildInternetArchiveEbooksQuery(query, language).encodeIaParam()
    val effectiveSort = featuredSort ?: if (query.isBlank()) CatalogFeaturedSort.POPULAR else null
    val sortParam =
        effectiveSort?.let { "&sort%5B%5D=${iaEbooksSortClause(it).encodeIaParam()}" }.orEmpty()
    return "$baseUrl/advancedsearch.php?q=$encodedQuery&$fieldParams$sortParam&page=$page&rows=$pageSize&output=json"
}

private fun iaEbooksSortClause(sort: CatalogFeaturedSort): String =
    when (sort) {
        CatalogFeaturedSort.POPULAR -> "downloads desc"
        CatalogFeaturedSort.NEWEST -> "publicdate desc"
    }

/**
 * Datasource for Internet Archive DRM-free public-domain eBooks (EPUB / Text PDF).
 * Supports ES, EN, and all other languages mapped by [internetArchiveLanguageClause].
 */
open class InternetArchiveEbooksDataSource(
    private val transport: CatalogHttpTransport,
    private val baseUrl: String = INTERNET_ARCHIVE_BASE_URL,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    open suspend fun search(
        query: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult = searchInternal(query, page, pageSize, language, featuredSort = null)

    open suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult = searchInternal("", page, pageSize, language, featuredSort = sort)

    private suspend fun searchInternal(
        query: String,
        page: Int,
        pageSize: Int,
        language: String?,
        featuredSort: CatalogFeaturedSort?,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        val url = buildInternetArchiveEbooksSearchUrl(query, page, size, language, baseUrl, featuredSort)
        val res = transport.getWithRetry(url)
        val parsed = json.decodeFromString<InternetArchiveEbookSearchResponse>(res.body)
        val docs = parsed.response?.docs.orEmpty()
        val books = docs.mapNotNull { mapInternetArchiveEbookSearchDoc(it, baseUrl) }.take(size)
        val total = parsed.response?.numFound ?: books.size
        return CatalogSearchResult(books, total)
    }

    /**
     * Resolves exact EPUB and Text PDF download URLs from the item's
     * `/metadata/{identifier}` manifest.
     */
    open suspend fun getBookDetail(identifier: String): CatalogBook {
        val id = identifier.trim()
        if (id.isEmpty() || id.contains('/')) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown internet archive ebook id $identifier")
        }
        val res = transport.getWithRetry("$baseUrl/metadata/${id.encodeIaParam()}")
        val parsed = json.decodeFromString<InternetArchiveMetadataResponse>(res.body)
        return mapInternetArchiveEbookDetail(id, parsed.metadata, parsed.files, baseUrl)
            ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "internet archive ebook $id unavailable")
    }
}

fun mapInternetArchiveEbookSearchDoc(
    doc: InternetArchiveEbookDocDto,
    baseUrl: String = INTERNET_ARCHIVE_BASE_URL,
): CatalogBook? {
    val identifier =
        doc.identifier
            .iaFirstString()
            ?.trim()
            .orEmpty()
    val title =
        doc.title
            .iaFirstString()
            ?.trim()
            .orEmpty()
    if (identifier.isEmpty() || title.isEmpty()) return null
    if (title.contains("pdfdrive", ignoreCase = true)) return null

    val advertisedFormats =
        doc.format
            .iaStringList()
            .map { it.lowercase() }
            .filterNot { it.contains("encrypted") || it.contains("lcp") }
    val normalizedBaseUrl = baseUrl.replaceFirst("http://", "https://")
    val formats = linkedMapOf<String, String>()
    if (advertisedFormats.any { it == "epub" || it.contains("epub") }) {
        formats[MIME_EPUB] = "$normalizedBaseUrl/download/${identifier.encodeIaParam()}/${identifier.encodeIaParam()}.epub"
    }
    if (advertisedFormats.any { it == "text pdf" || it == "additional text pdf" || it == "pdf" }) {
        formats[MIME_PDF] = "$normalizedBaseUrl/download/${identifier.encodeIaParam()}/${identifier.encodeIaParam()}.pdf"
    }
    val options = extractCatalogDownloadOptions(formats)
    val primaryDownloadUrl = options.firstOrNull()?.url ?: return null

    return CatalogBook(
        id = INTERNET_ARCHIVE_EBOOKS_ID_PREFIX + identifier,
        provider = BUILTIN_INTERNET_ARCHIVE_EBOOKS,
        title = title,
        authors = doc.creator.iaStringList(),
        coverUrl = "$normalizedBaseUrl/services/img/${identifier.encodeIaParam()}",
        languages =
            doc.language
                .iaStringList()
                .mapNotNull(::internetArchiveLanguageCode)
                .distinct(),
        subjects = doc.subject.iaStringList().take(8),
        downloadUrl = primaryDownloadUrl,
        description = doc.description.iaFirstString()?.takeIf { it.isNotBlank() },
        isPublicDomain = true,
        formats = formats,
        downloadOptions = options,
        internetArchiveId = identifier,
        mediaType = CatalogMediaType.BOOK,
    )
}

fun mapInternetArchiveEbookDetail(
    identifier: String,
    metadata: InternetArchiveMetadataDto?,
    files: List<InternetArchiveFileDto>,
    baseUrl: String = INTERNET_ARCHIVE_BASE_URL,
): CatalogBook? {
    val rawId = metadata?.identifier?.takeIf { it.isNotBlank() } ?: identifier
    val title =
        metadata
            ?.title
            .iaFirstString()
            ?.trim()
            .orEmpty()
            .ifEmpty { rawId }
    val formats = resolveInternetArchiveEbookFormats(rawId, files, baseUrl)
    val options = extractCatalogDownloadOptions(formats)
    if (options.isEmpty()) return null

    return CatalogBook(
        id = INTERNET_ARCHIVE_EBOOKS_ID_PREFIX + rawId,
        provider = BUILTIN_INTERNET_ARCHIVE_EBOOKS,
        title = title,
        authors = metadata?.creator.iaStringList().orEmpty(),
        coverUrl = "$baseUrl/services/img/${rawId.encodeIaParam()}",
        languages =
            metadata
                ?.language
                .iaStringList()
                .orEmpty()
                .mapNotNull(::internetArchiveLanguageCode)
                .distinct(),
        subjects =
            metadata
                ?.subject
                .iaStringList()
                .orEmpty()
                .take(8),
        downloadUrl = options.firstOrNull()?.url,
        description = metadata?.description.iaFirstString()?.takeIf { it.isNotBlank() },
        isPublicDomain = true,
        formats = formats,
        downloadOptions = options,
        internetArchiveId = rawId,
        mediaType = CatalogMediaType.BOOK,
    )
}

/**
 * Picks the best DRM-free EPUB and Text PDF file URLs from an Internet Archive
 * item's `files` array. Encrypted/LCP files are skipped.
 */
fun resolveInternetArchiveEbookFormats(
    identifier: String,
    files: List<InternetArchiveFileDto>,
    baseUrl: String = INTERNET_ARCHIVE_BASE_URL,
): Map<String, String> {
    val usable =
        files.filter { file ->
            val lowerName = file.name.lowercase()
            val lowerFormat = file.format.lowercase()
            val isPrivate = file.isPrivate.iaFirstString()?.equals("true", ignoreCase = true) == true
            file.name.isNotBlank() &&
                !isPrivate &&
                !lowerName.contains("_encrypted") &&
                !lowerFormat.contains("encrypted") &&
                !lowerFormat.contains("lcp")
        }

    val bestEpub =
        usable
            .filter { file ->
                file.format.equals("EPUB", ignoreCase = true) || file.name.lowercase().endsWith(".epub")
            }.minByOrNull { file ->
                when {
                    file.format.equals("EPUB", ignoreCase = true) -> 0
                    else -> 1
                }
            }

    val bestPdf =
        usable
            .filter { file ->
                file.format.equals("Text PDF", ignoreCase = true) ||
                    file.format.equals("Additional Text PDF", ignoreCase = true) ||
                    file.format.equals("PDF", ignoreCase = true) ||
                    file.name.lowercase().endsWith(".pdf")
            }.minByOrNull { file ->
                when {
                    file.format.equals("Text PDF", ignoreCase = true) -> 0
                    file.format.equals("Additional Text PDF", ignoreCase = true) -> 1
                    else -> 2
                }
            }

    val normalizedBaseUrl = baseUrl.replaceFirst("http://", "https://")
    val encodedId = identifier.encodeIaParam()
    val formats = linkedMapOf<String, String>()
    bestEpub?.let { file ->
        formats[MIME_EPUB] = "$normalizedBaseUrl/download/$encodedId/${file.name.encodeIaPath()}"
    }
    bestPdf?.let { file ->
        formats[MIME_PDF] = "$normalizedBaseUrl/download/$encodedId/${file.name.encodeIaPath()}"
    }
    return formats
}

private fun JsonElement?.iaFirstString(): String? =
    when (this) {
        is JsonPrimitive -> contentOrNull
        is JsonArray -> firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull }
        else -> null
    }

private fun JsonElement?.iaStringList(): List<String> =
    when (this) {
        is JsonPrimitive ->
            contentOrNull
                ?.split(';', ',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        is JsonArray ->
            flatMap { element ->
                when (element) {
                    is JsonPrimitive -> element.contentOrNull?.let { listOf(it.trim()) }.orEmpty()
                    is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                    else -> emptyList()
                }
            }.filter { it.isNotEmpty() }
        else -> emptyList()
    }

private fun String.encodeIaParam(): String = URLEncoder.encode(this, Charsets.UTF_8.name()).replace("+", "%20")

private fun String.encodeIaPath(): String =
    split('/').joinToString("/") { segment ->
        URLEncoder.encode(segment, Charsets.UTF_8.name()).replace("+", "%20")
    }
