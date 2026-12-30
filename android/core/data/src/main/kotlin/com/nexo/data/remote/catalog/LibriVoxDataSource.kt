package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogAudioTrack
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogMediaType
import com.nexo.domain.model.catalogError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.StringReader
import java.net.URLEncoder
import kotlin.math.roundToLong

const val LIBRIVOX_BASE_URL = "https://librivox.org"
const val LIBRIVOX_ID_PREFIX = "librivox:"

private const val LIBRIVOX_ARCHIVE_COVER_BASE = "https://archive.org/services/img/"
private const val LIBRIVOX_LANGUAGE_QUERY_EN = "English"
private const val LIBRIVOX_LANGUAGE_QUERY_ES = "Spanish"
private const val LIBRIVOX_LANGUAGE_QUERY_FR = "French"
private const val LIBRIVOX_LANGUAGE_QUERY_DE = "German"
private const val LIBRIVOX_LANGUAGE_QUERY_PT = "Portuguese"
private const val LIBRIVOX_LANGUAGE_QUERY_IT = "Italian"

private val LIBRIVOX_LANGUAGE_NAMES =
    mapOf(
        "en" to LIBRIVOX_LANGUAGE_QUERY_EN,
        "es" to LIBRIVOX_LANGUAGE_QUERY_ES,
        "fr" to LIBRIVOX_LANGUAGE_QUERY_FR,
        "de" to LIBRIVOX_LANGUAGE_QUERY_DE,
        "pt" to LIBRIVOX_LANGUAGE_QUERY_PT,
        "it" to LIBRIVOX_LANGUAGE_QUERY_IT,
    )

private val LIBRIVOX_LANGUAGE_CODES = LIBRIVOX_LANGUAGE_NAMES.entries.associate { (code, name) -> name.lowercase() to code }

@Serializable
data class LibriVoxAuthorDto(
    @SerialName("first_name") val firstName: String = "",
    @SerialName("last_name") val lastName: String = "",
)

@Serializable
data class LibriVoxBookDto(
    val id: String = "",
    val title: String = "",
    val description: String? = null,
    val language: String = "",
    @SerialName("url_rss") val urlRss: String = "",
    @SerialName("url_librivox") val urlLibrivox: String? = null,
    @SerialName("url_iarchive") val urlIarchive: String? = null,
    val totaltime: String? = null,
    val totaltimesecs: JsonElement? = null,
    @SerialName("num_sections") val numSections: JsonElement? = null,
    val authors: List<LibriVoxAuthorDto> = emptyList(),
)

@Serializable
data class LibriVoxFeedResponse(
    val books: List<LibriVoxBookDto> = emptyList(),
)

/** LibriVox display language name for an ISO-639-1 code, or null when unmapped. */
fun librivoxLanguageName(code: String?): String? {
    val normalized =
        code
            ?.trim()
            ?.lowercase()
            ?.substringBefore('-')
            ?.takeIf { it.isNotEmpty() } ?: return null
    return LIBRIVOX_LANGUAGE_NAMES[normalized]
}

/** ISO-639-1 code for a LibriVox display language name, or null when unmapped. */
fun librivoxLanguageCode(name: String?): String? {
    val normalized = name?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return LIBRIVOX_LANGUAGE_CODES[normalized]
}

/**
 * Strict client-side language check for LibriVox feed records.
 *
 * The LibriVox `/api/feed/audiobooks/` endpoint ignores `&language=` on browse
 * queries and returns audiobooks in every language (DE, FR, EN, NL, etc.). When
 * a supported [requestedLanguage] is supplied, only records whose `language`
 * field explicitly includes that language survive; blank or unmapped languages
 * are rejected so non-matching books can never leak into a language-scoped rail.
 */
internal fun matchesLibriVoxLanguage(
    recordLanguage: String,
    requestedLanguage: String?,
): Boolean {
    val targetCode =
        requestedLanguage
            ?.trim()
            ?.lowercase()
            ?.substringBefore('-')
            ?.substringBefore('_')
            ?.takeIf { it.isNotEmpty() } ?: return true
    if (targetCode !in LIBRIVOX_LANGUAGE_NAMES) return true
    val raw = recordLanguage.trim()
    if (raw.isEmpty()) return false
    return targetCode in libriVoxLanguageCodes(raw)
}

/**
 * LibriVox datasource over the public JSON feed and each book's RSS enclosure
 * list. Search/browse pages the feed by limit/offset; detail fetches the JSON
 * record plus its `url_rss` XML. Pure mapping helpers are exposed for offline
 * contract tests.
 */
open class LibriVoxDataSource(
    private val transport: CatalogHttpTransport,
    private val baseUrl: String = LIBRIVOX_BASE_URL,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    open suspend fun search(
        query: String,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        val offset = ((page - 1).coerceAtLeast(0)) * size
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) {
            val params = buildFeedParams(size, offset, language)
            val res = transport.getWithRetry("$baseUrl/api/feed/audiobooks/?$params")
            val records = json.decodeFromString<LibriVoxFeedResponse>(res.body).books
            val books =
                records
                    .filter { matchesLibriVoxLanguage(it.language, language) }
                    .mapNotNull { mapLibriVoxBook(it) }
            val totalCount = offset + books.size + if (records.size >= size) 1 else 0
            return CatalogSearchResult(books, totalCount)
        }

        val titleParams = buildFeedParams(size, offset, language, extra = "&title=${trimmedQuery.encode()}")
        val authorParams = buildFeedParams(size, offset, language, extra = "&author=${trimmedQuery.encode()}")
        val (titleResult, authorResult) =
            coroutineScope {
                val titleDeferred = async { fetchFeedBooks(titleParams, language) }
                val authorDeferred = async { fetchFeedBooks(authorParams, language) }
                titleDeferred.await() to authorDeferred.await()
            }
        if (titleResult.isFailure && authorResult.isFailure) {
            throw titleResult.exceptionOrNull()!!
        }
        val titleBooks = titleResult.getOrDefault(emptyList())
        val authorBooks = authorResult.getOrDefault(emptyList())
        val books = mergeLibriVoxSearchResults(trimmedQuery, titleBooks, authorBooks, size)
        val hasMore = titleBooks.size >= size || authorBooks.size >= size
        val totalCount = offset + books.size + if (hasMore) 1 else 0
        return CatalogSearchResult(books, totalCount)
    }

    /**
     * Featured/popular audiobooks rail. Forwards the active language filter and
     * orders the page according to [sort].
     */
    open suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        language: String? = null,
    ): CatalogSearchResult {
        val size = clampPageSize(pageSize)
        val safePage = page.coerceAtLeast(1)
        val offset = (safePage - 1) * size
        val params = buildFeedParams(size, offset, language)
        val res = transport.getWithRetry("$baseUrl/api/feed/audiobooks/?$params")
        val records = json.decodeFromString<LibriVoxFeedResponse>(res.body).books
        val books =
            sortLibriVoxFeatured(
                records
                    .filter { matchesLibriVoxLanguage(it.language, language) }
                    .mapNotNull { mapLibriVoxBook(it) },
                sort,
            )
        val totalCount = offset + books.size + if (records.size >= size) 1 else 0
        return CatalogSearchResult(books, totalCount)
    }

    private fun buildFeedParams(
        size: Int,
        offset: Int,
        language: String?,
        extra: String = "",
    ): String =
        buildString {
            append("format=json&extended=1&limit=$size&offset=$offset")
            append(extra)
            librivoxLanguageName(language)?.let { append("&language=${it.encode()}") }
        }

    private suspend fun fetchFeedBooks(
        params: String,
        language: String?,
    ): Result<List<CatalogBook>> =
        try {
            val res = transport.getWithRetry("$baseUrl/api/feed/audiobooks/?$params")
            val records = json.decodeFromString<LibriVoxFeedResponse>(res.body).books
            Result.success(
                records
                    .filter { matchesLibriVoxLanguage(it.language, language) }
                    .mapNotNull { mapLibriVoxBook(it) },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }

    open suspend fun getBookDetail(id: String): CatalogBook {
        val numericId = id.removePrefix(LIBRIVOX_ID_PREFIX).trim()
        if (numericId.isEmpty() || numericId.any { !it.isDigit() }) {
            throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown librivox id $id")
        }
        val res = transport.getWithRetry("$baseUrl/api/feed/audiobooks/?format=json&extended=1&id=${numericId.encode()}")
        val records = json.decodeFromString<LibriVoxFeedResponse>(res.body).books
        val record = records.firstOrNull { it.id == numericId } ?: records.firstOrNull()
        if (record == null) throw catalogError(CatalogErrorCode.NOT_FOUND, "librivox book $numericId unavailable")
        val rssUrl = record.urlRss.trim()
        val rssXml = if (rssUrl.isEmpty()) null else transport.getWithRetry(rssUrl).body
        return mapLibriVoxBook(record, rssXml)
            ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "librivox book $numericId unavailable")
    }

    open suspend fun getById(id: String): CatalogBook = getBookDetail(id)

    private fun String.encode(): String = URLEncoder.encode(this, Charsets.UTF_8.name())
}

/**
 * Merges parallel title and author search results, deduplicating by book id
 * while prioritizing exact/prefix title matches first and capping to [limit].
 */
fun mergeLibriVoxSearchResults(
    query: String,
    titleBooks: List<CatalogBook>,
    authorBooks: List<CatalogBook>,
    limit: Int,
): List<CatalogBook> {
    val queryLower = query.trim().lowercase()
    val rankedTitle = titleBooks.sortedBy { titleMatchRank(it.title, queryLower) }
    val seen = HashSet<String>()
    val merged = ArrayList<CatalogBook>(limit.coerceAtLeast(0))
    for (book in rankedTitle + authorBooks) {
        if (!seen.add(book.id)) continue
        merged.add(book)
        if (merged.size >= limit) break
    }
    return merged
}

/**
 * Orders a LibriVox featured page according to [sort]:
 * - [CatalogFeaturedSort.NEWEST]: descending numeric LibriVox id.
 * - [CatalogFeaturedSort.POPULAR]: descending duration (`totaltimesecs`) so
 *   full-length audiobooks surface ahead of short clips, tie-breaking by newer id.
 */
fun sortLibriVoxFeatured(
    books: List<CatalogBook>,
    sort: CatalogFeaturedSort,
): List<CatalogBook> =
    when (sort) {
        CatalogFeaturedSort.NEWEST ->
            books.sortedByDescending { numericLibriVoxId(it) }
        CatalogFeaturedSort.POPULAR ->
            books.sortedWith(
                compareByDescending<CatalogBook> { it.durationSeconds ?: 0 }
                    .thenByDescending { numericLibriVoxId(it) },
            )
    }

private fun numericLibriVoxId(book: CatalogBook): Long =
    book.id
        .removePrefix(LIBRIVOX_ID_PREFIX)
        .trim()
        .toLongOrNull() ?: 0L

private fun titleMatchRank(
    title: String,
    queryLower: String,
): Int {
    val normalized = title.trim().lowercase()
    return when {
        normalized == queryLower -> 0
        normalized.startsWith(queryLower) -> 1
        else -> 2
    }
}

/** Normalize one LibriVox feed record, optionally enriched by its RSS track list. */
fun mapLibriVoxBook(
    record: LibriVoxBookDto,
    rssXml: String? = null,
): CatalogBook? {
    val rawId = record.id.trim()
    if (rawId.isEmpty() || record.title.isBlank()) return null
    val tracks = rssXml?.let(::mapLibriVoxTracks).orEmpty()
    val chapterCount = tracks.size.takeIf { it > 0 } ?: record.numSections.intOrNull()
    return CatalogBook(
        id = LIBRIVOX_ID_PREFIX + rawId,
        provider = BUILTIN_LIBRIVOX,
        title = record.title.trim(),
        authors =
            record.authors.mapNotNull { author ->
                listOf(author.firstName.trim(), author.lastName.trim())
                    .filter { it.isNotEmpty() }
                    .joinToString(" ")
                    .takeIf { it.isNotEmpty() }
            },
        coverUrl = librivoxCoverUrl(record.urlIarchive),
        languages = libriVoxLanguageCodes(record.language),
        subjects = emptyList(),
        downloadUrl = null,
        description = record.description?.takeIf { it.isNotBlank() },
        mediaType = CatalogMediaType.AUDIOBOOK,
        durationSeconds = record.totaltimesecs.intOrNull(),
        chapterCount = chapterCount,
        tracks = tracks,
    )
}

fun librivoxCoverUrl(urlIarchive: String?): String? {
    val raw = urlIarchive?.trim().orEmpty()
    val marker = "/details/"
    val at = raw.indexOf(marker)
    if (at < 0) return null
    val identifier =
        raw
            .substring(at + marker.length)
            .substringBefore('/')
            .substringBefore('?')
            .trim()
    if (identifier.isEmpty()) return null
    return LIBRIVOX_ARCHIVE_COVER_BASE + identifier
}

/** Parse every `<item>` of a LibriVox RSS feed into tracks in feed order. */
fun mapLibriVoxTracks(xml: String): List<CatalogAudioTrack> =
    try {
        parseLibriVoxRss(xml)
    } catch (_: XmlPullParserException) {
        emptyList()
    } catch (_: IOException) {
        emptyList()
    }

private fun parseLibriVoxRss(xml: String): List<CatalogAudioTrack> {
    val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
    parser.setInput(StringReader(xml))
    val tracks = mutableListOf<CatalogAudioTrack>()
    var inItem = false
    var itemDepth = 0
    var activeField: RssField = RssField.NONE
    val title = StringBuilder()
    val duration = StringBuilder()
    var remoteUrl = ""
    var byteSize = 0L
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        when (event) {
            XmlPullParser.START_TAG -> {
                val name = parser.name.substringAfter(':').lowercase()
                if (!inItem && name == RSS_ITEM) {
                    inItem = true
                    itemDepth = parser.depth
                    activeField = RssField.NONE
                    title.setLength(0)
                    duration.setLength(0)
                    remoteUrl = ""
                    byteSize = 0L
                } else if (inItem && parser.depth == itemDepth + 1) {
                    when (name) {
                        RSS_TITLE -> activeField = RssField.TITLE
                        RSS_DURATION -> activeField = RssField.DURATION
                        RSS_ENCLOSURE -> {
                            remoteUrl = attribute(parser, "url").orEmpty().trim()
                            byteSize = attribute(parser, "length")?.trim()?.toLongOrNull() ?: 0L
                        }
                        else -> Unit
                    }
                }
            }
            XmlPullParser.TEXT -> {
                if (inItem) {
                    when (activeField) {
                        RssField.TITLE -> title.append(parser.text)
                        RssField.DURATION -> duration.append(parser.text)
                        RssField.NONE -> Unit
                    }
                }
            }
            XmlPullParser.END_TAG -> {
                val name = parser.name.substringAfter(':').lowercase()
                if (inItem && parser.depth == itemDepth + 1) {
                    if (name == RSS_TITLE || name == RSS_DURATION) activeField = RssField.NONE
                } else if (inItem && name == RSS_ITEM && parser.depth == itemDepth) {
                    tracks.add(
                        CatalogAudioTrack(
                            index = tracks.size,
                            title = title.toString().trim(),
                            remoteUrl = remoteUrl,
                            durationMs = parseLibriVoxDurationMs(duration.toString()),
                            byteSize = byteSize,
                        ),
                    )
                    inItem = false
                    activeField = RssField.NONE
                }
            }
            else -> Unit
        }
        event = parser.next()
    }
    return tracks
}

/**
 * Parse `<itunes:duration>`: `HH:MM:SS`, `MM:SS`, or raw seconds. Returns 0
 * for blank/malformed input so one bad item never drops the rest of the feed.
 */
fun parseLibriVoxDurationMs(raw: String): Long {
    val text = raw.trim()
    if (text.isEmpty()) return 0L
    val parts = text.split(':')
    val seconds =
        when (parts.size) {
            1 ->
                parts[0].toDoubleOrNull() ?: return 0L
            2 -> {
                val minutes = parts[0].toDoubleOrNull() ?: return 0L
                val secs = parts[1].toDoubleOrNull() ?: return 0L
                minutes * 60.0 + secs
            }
            3 -> {
                val hours = parts[0].toDoubleOrNull() ?: return 0L
                val minutes = parts[1].toDoubleOrNull() ?: return 0L
                val secs = parts[2].toDoubleOrNull() ?: return 0L
                hours * 3600.0 + minutes * 60.0 + secs
            }
            else -> return 0L
        }
    return (seconds * 1000.0).roundToLong()
}

private fun attribute(
    parser: XmlPullParser,
    localName: String,
): String? {
    for (index in 0 until parser.attributeCount) {
        if (parser.getAttributeName(index).substringAfter(':') == localName) {
            return parser.getAttributeValue(index)
        }
    }
    return null
}

private fun libriVoxLanguageCodes(raw: String?): List<String> {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return emptyList()
    return value
        .split(',')
        .mapNotNull(::librivoxLanguageCode)
        .filter { it.isNotEmpty() }
}

private fun JsonElement?.intOrNull(): Int? {
    val element = this as? JsonPrimitive ?: return null
    val text = element.content.trim()
    return text.toIntOrNull() ?: text.toDoubleOrNull()?.toInt()
}

private enum class RssField { NONE, TITLE, DURATION }

private const val RSS_ITEM = "item"
private const val RSS_TITLE = "title"
private const val RSS_ENCLOSURE = "enclosure"
private const val RSS_DURATION = "duration"
