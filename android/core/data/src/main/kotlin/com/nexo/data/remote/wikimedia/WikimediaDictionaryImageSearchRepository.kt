package com.nexo.data.remote.wikimedia

import com.nexo.data.remote.wiktionary.encodeQueryValue
import com.nexo.domain.definition.NEXO_WIKTIONARY_USER_AGENT
import com.nexo.domain.dictionary.DictionaryImageCandidate
import com.nexo.domain.dictionary.DictionaryImageSearchRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Raw HTTP boundary for Wikimedia image search, keeping the repository
 * unit-testable offline with fakes (mirrors `WiktionaryHttpTransport`).
 */
interface WikimediaHttpTransport {
    suspend fun get(url: String): WikimediaHttpResponse
}

data class WikimediaHttpResponse(
    val status: Int,
    val body: String,
)

/**
 * Production transport backed by the shared Ktor OkHttp client with NEXO's
 * identified Wikimedia User-Agent (generic agents are rejected with 403).
 */
class KtorWikimediaHttpTransport(
    private val client: HttpClient,
    private val userAgent: String = NEXO_WIKTIONARY_USER_AGENT,
) : WikimediaHttpTransport {
    override suspend fun get(url: String): WikimediaHttpResponse {
        val response =
            client.get(url) {
                header(HttpHeaders.UserAgent, userAgent)
                header(HttpHeaders.Accept, "application/json")
            }
        return WikimediaHttpResponse(response.status.value, response.bodyAsText())
    }
}

@Serializable
internal data class WikipediaSummaryResponse(
    val title: String? = null,
    val thumbnail: WikipediaImageAsset? = null,
    @SerialName("originalimage")
    val originalImage: WikipediaImageAsset? = null,
)

@Serializable
internal data class WikipediaImageAsset(
    val source: String? = null,
)

@Serializable
internal data class CommonsQueryResponse(
    val query: CommonsQuery? = null,
)

@Serializable
internal data class CommonsQuery(
    val pages: Map<String, CommonsPage> = emptyMap(),
)

@Serializable
internal data class CommonsPage(
    val title: String? = null,
    val index: Int = Int.MAX_VALUE,
    @SerialName("imageinfo")
    val imageInfo: List<CommonsImageInfo> = emptyList(),
)

@Serializable
internal data class CommonsImageInfo(
    val url: String? = null,
    @SerialName("thumburl")
    val thumbUrl: String? = null,
    val mime: String? = null,
    @SerialName("extmetadata")
    val extMetadata: CommonsExtMetadata? = null,
)

@Serializable
internal data class CommonsExtMetadata(
    @SerialName("Artist")
    val artist: CommonsMetadataField? = null,
    @SerialName("LicenseShortName")
    val licenseShortName: CommonsMetadataField? = null,
)

@Serializable
internal data class CommonsMetadataField(
    val value: String? = null,
)

/**
 * Queries Wikipedia REST page summary (`/api/rest_v1/page/summary/{word}`) and
 * Wikimedia Commons (`action=query&generator=search&gsrnamespace=6`) for visual
 * mnemonic candidates, filtering to raster images (`image/jpeg`, `image/png`,
 * `image/webp`), deduplicating across sources, and returning up to 6 results.
 */
class WikimediaDictionaryImageSearchRepository(
    private val transport: WikimediaHttpTransport,
    private val json: Json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        },
) : DictionaryImageSearchRepository {
    override suspend fun search(
        query: String,
        language: String,
    ): Result<List<DictionaryImageCandidate>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return Result.success(emptyList())
        }
        val safeLang = sanitizeLanguage(language)

        var wikiFailure: Throwable? = null
        val wikiCandidate =
            try {
                fetchWikipediaSummary(trimmed, safeLang)
            } catch (t: Throwable) {
                wikiFailure = t
                null
            }

        var commonsFailure: Throwable? = null
        val commonsCandidates =
            try {
                fetchCommonsCandidates(trimmed)
            } catch (t: Throwable) {
                commonsFailure = t
                emptyList()
            }

        if (wikiFailure != null && commonsFailure != null) {
            return Result.failure(commonsFailure)
        }

        val combined =
            buildList {
                if (wikiCandidate != null) add(wikiCandidate)
                addAll(commonsCandidates)
            }
        return Result.success(deduplicateAndCap(combined))
    }

    private suspend fun fetchWikipediaSummary(
        query: String,
        language: String,
    ): DictionaryImageCandidate? {
        val encodedWord = encodeQueryValue(query.replace(' ', '_'))
        val url = "https://$language.wikipedia.org/api/rest_v1/page/summary/$encodedWord"
        val response = transport.get(url)
        if (response.status !in HTTP_SUCCESS_RANGE || response.body.isBlank()) {
            return null
        }
        return parseWikipediaSummary(response.body, language, json)
    }

    private suspend fun fetchCommonsCandidates(query: String): List<DictionaryImageCandidate> {
        val encodedQuery = encodeQueryValue(query)
        val url =
            "https://commons.wikimedia.org/w/api.php" +
                "?action=query&generator=search&gsrsearch=$encodedQuery&gsrnamespace=6" +
                "&prop=imageinfo&iiprop=url|extmetadata|mime&iiurlwidth=$THUMB_WIDTH&format=json&gsrlimit=$COMMONS_LIMIT"
        val response = transport.get(url)
        if (response.status !in HTTP_SUCCESS_RANGE || response.body.isBlank()) {
            return emptyList()
        }
        return parseCommonsResponse(response.body, json)
    }

    companion object {
        private const val MAX_CANDIDATES = 6
        private const val COMMONS_LIMIT = 8
        private const val THUMB_WIDTH = 480
        private val HTTP_SUCCESS_RANGE = 200..299
        private val LANGUAGE_REGEX = Regex("^[a-z]{2,3}$")
        private val ALLOWED_MIMES = setOf("image/jpeg", "image/png", "image/webp")
        private val ALLOWED_EXTENSIONS = setOf(".jpg", ".jpeg", ".png", ".webp")
        private val HTML_TAG_REGEX = Regex("<[^>]*>")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val THUMB_PREFIX_REGEX = Regex("^\\d+px-", RegexOption.IGNORE_CASE)

        internal fun sanitizeLanguage(language: String): String {
            val normalized = language.trim().lowercase()
            return if (LANGUAGE_REGEX.matches(normalized)) normalized else "es"
        }

        internal fun parseWikipediaSummary(
            body: String,
            language: String,
            json: Json,
        ): DictionaryImageCandidate? {
            val parsed =
                try {
                    json.decodeFromString(WikipediaSummaryResponse.serializer(), body)
                } catch (_: Exception) {
                    return null
                }
            val originalUrl =
                parsed.originalImage
                    ?.source
                    ?.trim()
                    ?.takeIf { isAllowedRasterUrl(it) }
            val thumbUrl =
                parsed.thumbnail
                    ?.source
                    ?.trim()
                    ?.takeIf { isAllowedRasterUrl(it) }
            val url = originalUrl ?: thumbUrl ?: return null
            val thumbnailUrl = thumbUrl ?: url
            val title = parsed.title?.trim().orEmpty()
            return DictionaryImageCandidate(
                url = url,
                thumbnailUrl = thumbnailUrl,
                title = title,
                attribution = "Wikipedia (${language.uppercase()})",
            )
        }

        internal fun parseCommonsResponse(
            body: String,
            json: Json,
        ): List<DictionaryImageCandidate> {
            val parsed =
                try {
                    json.decodeFromString(CommonsQueryResponse.serializer(), body)
                } catch (_: Exception) {
                    return emptyList()
                }
            val pages = parsed.query?.pages?.values ?: return emptyList()
            return pages
                .sortedBy { it.index }
                .mapNotNull { page ->
                    val info = page.imageInfo.firstOrNull() ?: return@mapNotNull null
                    val mime = info.mime?.trim()?.lowercase() ?: return@mapNotNull null
                    if (mime !in ALLOWED_MIMES) return@mapNotNull null
                    val url = info.url?.trim()?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
                    val thumbUrl =
                        info.thumbUrl
                            ?.trim()
                            ?.takeIf { it.startsWith("https://") }
                            ?: url
                    val title = cleanCommonsTitle(page.title)
                    val attribution = buildCommonsAttribution(info.extMetadata)
                    DictionaryImageCandidate(
                        url = url,
                        thumbnailUrl = thumbUrl,
                        title = title,
                        attribution = attribution,
                    )
                }
        }

        internal fun deduplicateAndCap(candidates: List<DictionaryImageCandidate>): List<DictionaryImageCandidate> {
            val seenKeys = LinkedHashSet<String>()
            val result = ArrayList<DictionaryImageCandidate>(MAX_CANDIDATES)
            for (candidate in candidates) {
                val urlKey = candidate.url.lowercase()
                val fileKey = canonicalFileKey(candidate.url)
                if (urlKey in seenKeys || (fileKey != null && fileKey in seenKeys)) {
                    continue
                }
                seenKeys.add(urlKey)
                if (fileKey != null) seenKeys.add(fileKey)
                result.add(candidate)
                if (result.size >= MAX_CANDIDATES) break
            }
            return result
        }

        internal fun isAllowedRasterUrl(url: String): Boolean {
            if (!url.startsWith("https://")) return false
            val path = url.substringBefore('?').substringBefore('#').lowercase()
            if (path.contains(".svg/") || path.endsWith(".svg") || path.endsWith(".svg.png")) {
                return false
            }
            return ALLOWED_EXTENSIONS.any { path.endsWith(it) }
        }

        internal fun cleanCommonsTitle(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            val withoutPrefix =
                if (raw.startsWith("File:", ignoreCase = true)) {
                    raw.substring(5)
                } else {
                    raw
                }
            val withoutExt = withoutPrefix.substringBeforeLast('.')
            return withoutExt.replace('_', ' ').trim()
        }

        internal fun buildCommonsAttribution(meta: CommonsExtMetadata?): String {
            val artist = stripHtml(meta?.artist?.value)
            val license = stripHtml(meta?.licenseShortName?.value)
            return when {
                artist.isNotEmpty() && license.isNotEmpty() -> "$artist · $license"
                artist.isNotEmpty() -> artist
                license.isNotEmpty() -> license
                else -> "Wikimedia Commons"
            }
        }

        internal fun stripHtml(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            return raw
                .replace(HTML_TAG_REGEX, " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
        }

        private fun canonicalFileKey(url: String): String? {
            val path = url.substringBefore('?').substringBefore('#')
            val lastSegment = path.substringAfterLast('/', "").trim()
            if (lastSegment.isEmpty()) return null
            val strippedThumb = lastSegment.replace(THUMB_PREFIX_REGEX, "")
            return "file:${strippedThumb.lowercase()}"
        }
    }
}
