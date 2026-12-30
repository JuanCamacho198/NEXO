@file:Suppress("TooManyFunctions")

package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogAudioTrack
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
import kotlin.math.roundToLong

const val INTERNET_ARCHIVE_BASE_URL = "https://archive.org"
const val INTERNET_ARCHIVE_ID_PREFIX = "archive:"

private const val IA_COLLECTION_QUERY = "collection:(audio_bookspoetry)"
private const val IA_MEDIATYPE_AUDIO_QUERY = "mediatype:(audio)"
private const val IA_EXCLUDE_LIBRIVOX_QUERY = "NOT collection:(librivoxaudio)"

/** Minimum duration (5 minutes) for featured/browse audiobook shelves. */
const val MIN_FEATURED_AUDIOBOOK_SECONDS = 300

/** Minimum total item size (500 KB) for featured/browse audiobook shelves. */
const val MIN_FEATURED_AUDIOBOOK_BYTES = 500_000L

private val OBVIOUS_NOISE_TITLE_RE =
    Regex(
        "(?i)\\b(test\\s+(?:recording|audio|upload|file)|(?:audio|mic|sound)\\s+test|prueba\\s+de\\s+(?:audio|sonido)|sound\\s+effects?|ringtones?)\\b|^untitled$",
    )

private val PLACEHOLDER_AUTHOR_RE = Regex("(?i)^(unknown|n/?a|none|null|undefined|-+)$")

private val IA_LANGUAGE_CLAUSES =
    mapOf(
        "en" to "(eng OR English)",
        "es" to "(spa OR Spanish)",
        "fr" to "(fre OR fra OR French)",
        "de" to "(ger OR deu OR German)",
        "pt" to "(por OR Portuguese)",
        "it" to "(ita OR Italian)",
    )

private val IA_LANGUAGE_CODES =
    mapOf(
        "en" to "en",
        "eng" to "en",
        "english" to "en",
        "es" to "es",
        "spa" to "es",
        "spanish" to "es",
        "fr" to "fr",
        "fre" to "fr",
        "fra" to "fr",
        "french" to "fr",
        "de" to "de",
        "ger" to "de",
        "deu" to "de",
        "german" to "de",
        "pt" to "pt",
        "por" to "pt",
        "portuguese" to "pt",
        "it" to "it",
        "ita" to "it",
        "italian" to "it",
    )

private val IA_AUDIO_FORMAT_PREFERENCE =
    listOf(
        "VBR MP3",
        "128Kbps MP3",
        "64Kbps MP3",
        "M4B",
        "MP3",
    )

private val IA_BITRATE_TOKEN = Regex("(?i)(^|[_\\-. ])(vbr|\\d+\\s*kbps|\\d+kb|\\d+k)(?=$|[_\\-. ])")

@Serializable
data class InternetArchiveSearchResponse(
    val response: InternetArchiveSearchBody? = null,
)

@Serializable
data class InternetArchiveSearchBody(
    @SerialName("numFound") val numFound: Int = 0,
    val docs: List<InternetArchiveDocDto> = emptyList(),
)

@Serializable
data class InternetArchiveDocDto(
    val identifier: JsonElement? = null,
    val title: JsonElement? = null,
    val creator: JsonElement? = null,
    val language: JsonElement? = null,
    val description: JsonElement? = null,
    val downloads: JsonElement? = null,
    val runtime: JsonElement? = null,
    @SerialName("item_size") val itemSize: JsonElement? = null,
)

@Serializable
data class InternetArchiveMetadataResponse(
    val metadata: InternetArchiveMetadataDto? = null,
    val files: List<InternetArchiveFileDto> = emptyList(),
)

@Serializable
data class InternetArchiveMetadataDto(
    val identifier: String = "",
    val title: JsonElement? = null,
    val creator: JsonElement? = null,
    val language: JsonElement? = null,
    val description: JsonElement? = null,
    val subject: JsonElement? = null,
)

@Serializable
data class InternetArchiveFileDto(
    val name: String = "",
    val format: String = "",
    val title: JsonElement? = null,
    val track: JsonElement? = null,
    val length: JsonElement? = null,
    val size: JsonElement? = null,
    val artist: JsonElement? = null,
    val album: JsonElement? = null,
    @SerialName("private") val isPrivate: JsonElement? = null,
)

/** Builds the Lucene query used against `archive.org/advancedsearch.php`. */
fun buildInternetArchiveQuery(
    query: String,
    language: String?,
): String {
    val clauses = mutableListOf(IA_COLLECTION_QUERY, IA_MEDIATYPE_AUDIO_QUERY, IA_EXCLUDE_LIBRIVOX_QUERY)
    val trimmedQuery = query.trim()
    if (trimmedQuery.isNotEmpty()) {
        val escaped = trimmedQuery.replace("\"", "\\\"")
        clauses += "(title:(\"$escaped\") OR creator:(\"$escaped\") OR description:(\"$escaped\"))"
    }
    internetArchiveLanguageClause(language)?.let { clauses += "language:$it" }
    return clauses.joinToString(" AND ")
}

fun internetArchiveLanguageClause(language: String?): String? {
    val code =
        language
            ?.trim()
            ?.lowercase()
            ?.substringBefore('-')
            ?.takeIf { it.isNotEmpty() } ?: return null
    return IA_LANGUAGE_CLAUSES[code]
}

/** Builds the advanced-search URL, forwarding all required display fields. */
fun buildInternetArchiveSearchUrl(
    query: String,
    page: Int,
    pageSize: Int,
    language: String?,
    baseUrl: String = INTERNET_ARCHIVE_BASE_URL,
    featuredSort: CatalogFeaturedSort? = null,
): String {
    val fields = listOf("identifier", "title", "creator", "language", "description", "downloads", "runtime", "item_size")
    val fieldParams = fields.joinToString("&") { "fl[]=$it" }
    val encodedQuery = buildInternetArchiveQuery(query, language).encodeParam()
    val effectiveSort = featuredSort ?: CatalogFeaturedSort.POPULAR
    val sortParam = "&sort%5B%5D=${internetArchiveFeaturedSortClause(effectiveSort).encodeParam()}"
    return "$baseUrl/advancedsearch.php?q=$encodedQuery&$fieldParams$sortParam&page=$page&rows=$pageSize&output=json"
}

private fun internetArchiveFeaturedSortClause(sort: CatalogFeaturedSort): String =
    when (sort) {
        CatalogFeaturedSort.POPULAR -> "downloads desc"
        CatalogFeaturedSort.NEWEST -> "publicdate desc"
    }

/** Datasource for Internet Archive audio_bookspoetry items (excluding LibriVox). */
open class InternetArchiveDataSource(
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

    /** Featured/popular audiobooks rail over the same collection and language clauses. */
    open suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult = searchInternal(query = "", page = page, pageSize = pageSize, language = language, featuredSort = sort)

    private suspend fun searchInternal(
        query: String,
        page: Int,
        pageSize: Int,
        language: String?,
        featuredSort: CatalogFeaturedSort?,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        val safePage = page.coerceAtLeast(1)
        val url = buildInternetArchiveSearchUrl(query, safePage, size, language, baseUrl, featuredSort)
        val res = transport.getWithRetry(url)
        val parsed = json.decodeFromString<InternetArchiveSearchResponse>(res.body)
        val isFeatured = featuredSort != null || query.trim().isEmpty()
        val books = filterInternetArchiveSearchDocs(parsed.response?.docs.orEmpty(), isFeatured, baseUrl)
        val total = parsed.response?.numFound?.takeIf { it > 0 } ?: books.size
        return CatalogSearchResult(books, total)
    }

    open suspend fun getBookDetail(identifier: String): CatalogBook {
        val id = identifier.trim()
        if (id.isEmpty() || id.contains('/')) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown internet archive id $identifier")
        }
        val res = transport.getWithRetry("$baseUrl/metadata/${id.encodeParam()}")
        val parsed = json.decodeFromString<InternetArchiveMetadataResponse>(res.body)
        return mapInternetArchiveBook(id, parsed.metadata, parsed.files, baseUrl)
            ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "internet archive item $id unavailable")
    }
}

fun mapInternetArchiveSearchDoc(
    doc: InternetArchiveDocDto,
    baseUrl: String = INTERNET_ARCHIVE_BASE_URL,
): CatalogBook? {
    val identifier =
        doc.identifier
            .firstString()
            ?.trim()
            .orEmpty()
    val title =
        doc.title
            .firstString()
            ?.trim()
            .orEmpty()
    if (identifier.isEmpty() || title.isEmpty()) return null
    val runtimeSeconds =
        (parseInternetArchiveLengthMs(doc.runtime.firstString()) / 1000L)
            .toInt()
            .takeIf { it > 0 }
    return CatalogBook(
        id = INTERNET_ARCHIVE_ID_PREFIX + identifier,
        provider = BUILTIN_INTERNET_ARCHIVE,
        title = title,
        authors = doc.creator.stringList(),
        coverUrl = "$baseUrl/services/img/${identifier.encodeParam()}",
        languages =
            doc.language
                .stringList()
                .mapNotNull(::internetArchiveLanguageCode)
                .distinct(),
        subjects = emptyList(),
        downloadUrl = null,
        description = doc.description.firstString()?.takeIf { it.isNotBlank() },
        mediaType = CatalogMediaType.AUDIOBOOK,
        durationSeconds = runtimeSeconds,
    )
}

/**
 * Post-response quality filter for Internet Archive audiobook listings.
 * - Featured/browse (`isFeatured = true`): drops clips shorter than 5 minutes
 *   or smaller than 500 KB, drops obvious noise titles, and prefers entries
 *   with a useful author when at least one survives.
 * - Direct search (`isFeatured = false`): stays flexible on duration/size,
 *   drops obvious noise only when clean results exist, and stably ranks entries
 *   with a useful author ahead of authorless uploads.
 */
fun filterInternetArchiveSearchDocs(
    docs: List<InternetArchiveDocDto>,
    isFeatured: Boolean,
    baseUrl: String = INTERNET_ARCHIVE_BASE_URL,
): List<CatalogBook> {
    val candidates =
        docs.mapNotNull { doc ->
            mapInternetArchiveSearchDoc(doc, baseUrl)?.let { doc to it }
        }
    if (candidates.isEmpty()) return emptyList()

    if (isFeatured) {
        val nonNoise =
            candidates.filter { (doc, book) ->
                !isTooShortForFeatured(doc) && !isNoiseDoc(book)
            }
        val withAuthor = nonNoise.filter { (_, book) -> hasUsefulAuthor(book.authors) }
        val chosen = if (withAuthor.isNotEmpty()) withAuthor else nonNoise
        return chosen.map { it.second }
    }

    val nonNoise = candidates.filter { (_, book) -> !isNoiseDoc(book) }
    val pool = if (nonNoise.isNotEmpty()) nonNoise else candidates
    val withAuthor = pool.filter { (_, book) -> hasUsefulAuthor(book.authors) }
    val withoutAuthor = pool.filter { (_, book) -> !hasUsefulAuthor(book.authors) }
    return (withAuthor + withoutAuthor).map { it.second }
}

private fun hasUsefulAuthor(authors: List<String>): Boolean =
    authors.any { author ->
        val trimmed = author.trim()
        trimmed.isNotEmpty() && !PLACEHOLDER_AUTHOR_RE.matches(trimmed)
    }

private fun isNoiseDoc(book: CatalogBook): Boolean = OBVIOUS_NOISE_TITLE_RE.containsMatchIn(book.title)

private fun isTooShortForFeatured(doc: InternetArchiveDocDto): Boolean {
    val runtimeMs = parseInternetArchiveLengthMs(doc.runtime.firstString())
    if (runtimeMs > 0L && runtimeMs / 1000L < MIN_FEATURED_AUDIOBOOK_SECONDS) return true
    val itemSize =
        doc.itemSize
            .firstString()
            ?.trim()
            ?.toLongOrNull() ?: 0L
    if (itemSize > 0L && itemSize < MIN_FEATURED_AUDIOBOOK_BYTES) return true
    return false
}

fun mapInternetArchiveBook(
    identifier: String,
    metadata: InternetArchiveMetadataDto?,
    files: List<InternetArchiveFileDto>,
    baseUrl: String = INTERNET_ARCHIVE_BASE_URL,
): CatalogBook? {
    val rawId = metadata?.identifier?.takeIf { it.isNotBlank() } ?: identifier
    val title =
        metadata
            ?.title
            .firstString()
            ?.trim()
            .orEmpty()
            .ifEmpty { rawId }
    val tracks = mapInternetArchiveTracks(files, rawId, baseUrl)
    return CatalogBook(
        id = INTERNET_ARCHIVE_ID_PREFIX + rawId,
        provider = BUILTIN_INTERNET_ARCHIVE,
        title = title,
        authors = metadata?.creator.stringList().orEmpty(),
        coverUrl = "$baseUrl/services/img/${rawId.encodeParam()}",
        languages =
            metadata
                ?.language
                .stringList()
                .orEmpty()
                .mapNotNull(::internetArchiveLanguageCode)
                .distinct(),
        subjects = metadata?.subject.stringList().orEmpty(),
        downloadUrl = null,
        description = metadata?.description.firstString()?.takeIf { it.isNotBlank() },
        mediaType = CatalogMediaType.AUDIOBOOK,
        durationSeconds = (tracks.sumOf { it.durationMs } / 1000L).toInt().takeIf { it > 0 },
        chapterCount = tracks.size.takeIf { it > 0 },
        tracks = tracks,
    )
}

/** Filters playable audio files, dedupes bitrates per track, and orders by track/filename. */
fun mapInternetArchiveTracks(
    files: List<InternetArchiveFileDto>,
    identifier: String,
    baseUrl: String = INTERNET_ARCHIVE_BASE_URL,
): List<CatalogAudioTrack> {
    val playable =
        files.filter { file ->
            file.name.isNotBlank() && formatPriority(file.format) != null
        }
    if (playable.isEmpty()) return emptyList()
    val chosenByTrack = linkedMapOf<String, InternetArchiveFileDto>()
    for (file in playable) {
        val key = internetArchiveTrackKey(file)
        val existing = chosenByTrack[key]
        if (existing == null || formatPriority(file.format)!! < formatPriority(existing.format)!!) {
            chosenByTrack[key] = file
        }
    }
    val ordered =
        chosenByTrack.values.sortedWith(
            compareBy(
                { internetArchiveTrackSortNumber(it) },
                { it.name.lowercase() },
            ),
        )
    return ordered.mapIndexed { index, file ->
        val encodedName = file.name.encodePathSegment()
        CatalogAudioTrack(
            index = index,
            title =
                file.title
                    .firstString()
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: file.name.substringBeforeLast('.').ifBlank { "Chapter ${index + 1}" },
            remoteUrl = "$baseUrl/download/${identifier.encodeParam()}/$encodedName",
            durationMs = parseInternetArchiveLengthMs(file.length.firstString()),
            byteSize =
                file.size
                    .firstString()
                    ?.trim()
                    ?.toLongOrNull() ?: 0L,
        )
    }
}

fun internetArchiveTrackKey(file: InternetArchiveFileDto): String {
    val trackValue =
        file.track
            .firstString()
            ?.trim()
            ?.substringBefore('/')
            ?.toIntOrNull()
    if (trackValue != null) return "track:$trackValue"
    val base = file.name.substringBeforeLast('.').lowercase()
    val cleaned =
        base
            .replace(IA_BITRATE_TOKEN) { match ->
                val prefix = match.groupValues[1]
                prefix
            }.trim('_', '-', '.', ' ')
    return "name:${cleaned.ifEmpty { base }}"
}

fun internetArchiveTrackSortNumber(file: InternetArchiveFileDto): Int {
    val trackValue =
        file.track
            .firstString()
            ?.trim()
            ?.substringBefore('/')
            ?.toIntOrNull()
    if (trackValue != null) return trackValue
    val match =
        Regex("(\\d+)")
            .find(file.name)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
    return match ?: Int.MAX_VALUE
}

fun parseInternetArchiveLengthMs(raw: String?): Long {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
    if (':' in value) {
        val parts = value.split(':').mapNotNull { it.trim().toDoubleOrNull() }
        if (parts.isEmpty()) return 0L
        var seconds = 0.0
        for (part in parts) {
            seconds = seconds * 60.0 + part
        }
        return (seconds * 1000.0).roundToLong().coerceAtLeast(0L)
    }
    val seconds = value.toDoubleOrNull() ?: return 0L
    return (seconds * 1000.0).roundToLong().coerceAtLeast(0L)
}

fun internetArchiveLanguageCode(raw: String?): String? {
    val normalized = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return IA_LANGUAGE_CODES[normalized]
}

private fun formatPriority(format: String): Int? {
    val normalized = format.trim()
    if (normalized.isEmpty()) return null
    val index = IA_AUDIO_FORMAT_PREFERENCE.indexOfFirst { it.equals(normalized, ignoreCase = true) }
    return if (index >= 0) index else null
}

private fun JsonElement?.firstString(): String? =
    when (this) {
        is JsonPrimitive -> contentOrNull
        is JsonArray -> firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull }
        else -> null
    }

private fun JsonElement?.stringList(): List<String> =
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

private fun String.encodeParam(): String = URLEncoder.encode(this, Charsets.UTF_8.name()).replace("+", "%20")

private fun String.encodePathSegment(): String = URLEncoder.encode(this, Charsets.UTF_8.name()).replace("+", "%20")
