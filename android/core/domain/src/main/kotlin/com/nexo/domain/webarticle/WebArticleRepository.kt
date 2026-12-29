package com.nexo.domain.webarticle

import com.nexo.domain.model.Book
import java.net.URI
import java.util.Locale

/**
 * Typed failure codes for the "Save web article" pipeline so the UI can map
 * every failure mode to a localized, user-facing string without relying on
 * raw exception text.
 */
enum class WebArticleErrorCode {
    INVALID_URL,
    BLOCKED_ADDRESS,
    NETWORK,
    NOT_HTML,
    TOO_LARGE,
    NO_READABLE_CONTENT,
    ALREADY_SAVED,
    IMPORT_FAILED,
    ANONYMOUS_USER,
}

/**
 * Domain exception carrying a [WebArticleErrorCode] and an optional
 * [existingBookId] when the article is already present in the library.
 */
class WebArticleException(
    val code: WebArticleErrorCode,
    override val message: String,
    val existingBookId: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Input parameters for fetching, extracting, packaging, and importing a web
 * article as a canonical EPUB 3 book.
 */
data class SaveWebArticleRequest(
    val url: String,
    val includeImages: Boolean = true,
)

/**
 * Pure URL validator and normalizer shared by the domain use case, the fetcher,
 * and UI validation.
 *
 * Rules:
 * - Accepts `https://` URLs verbatim.
 * - Auto-upgrades `http://` to `https://`.
 * - Prepends `https://` for bare domain-like inputs (e.g. `example.com/post`).
 * - Rejects every other explicit scheme (`ftp:`, `file:`, `javascript:`, `data:`,
 *   `mailto:`, `content:`, etc.), whitespace inside the URL, or missing host.
 */
object WebArticleUrlNormalizer {
    private val SCHEME_PREFIX_REGEX = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*):(.*)$""")
    private val WHITESPACE_REGEX = Regex("""\s""")

    /**
     * Returns the normalized `https://` URL string, or throws
     * [WebArticleException] with [WebArticleErrorCode.INVALID_URL].
     */
    fun normalize(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || WHITESPACE_REGEX.containsMatchIn(trimmed)) {
            throw WebArticleException(WebArticleErrorCode.INVALID_URL, "Invalid web article URL")
        }

        val schemeMatch = SCHEME_PREFIX_REGEX.matchEntire(trimmed)
        val candidate =
            if (schemeMatch != null) {
                val scheme = schemeMatch.groupValues[1].lowercase(Locale.US)
                val rest = schemeMatch.groupValues[2]
                when (scheme) {
                    "https" -> {
                        if (!rest.startsWith("//")) {
                            throw WebArticleException(WebArticleErrorCode.INVALID_URL, "Missing authority in URL")
                        }
                        "https:$rest"
                    }
                    "http" -> {
                        if (!rest.startsWith("//")) {
                            throw WebArticleException(WebArticleErrorCode.INVALID_URL, "Missing authority in URL")
                        }
                        "https:$rest"
                    }
                    else ->
                        throw WebArticleException(
                            WebArticleErrorCode.INVALID_URL,
                            "Unsupported URL scheme: $scheme",
                        )
                }
            } else {
                val hostPart = trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
                if (!hostPart.contains('.') || hostPart.startsWith('.') || hostPart.endsWith('.')) {
                    throw WebArticleException(WebArticleErrorCode.INVALID_URL, "Invalid web article URL")
                }
                "https://$trimmed"
            }

        val uri =
            try {
                URI(candidate)
            } catch (err: Exception) {
                throw WebArticleException(WebArticleErrorCode.INVALID_URL, "Malformed web article URL", cause = err)
            }

        if (!uri.scheme.equals("https", ignoreCase = true)) {
            throw WebArticleException(WebArticleErrorCode.INVALID_URL, "HTTPS URL required")
        }
        val host = extractHost(uri)
        if (host.isNullOrBlank()) {
            throw WebArticleException(WebArticleErrorCode.INVALID_URL, "URL has no host")
        }
        return candidate
    }

    /** Returns `true` when [rawUrl] passes [normalize] without throwing. */
    fun isValidInput(rawUrl: String): Boolean = runCatching { normalize(rawUrl) }.isSuccess

    /**
     * Extracts the host even when [URI.getHost] returns `null` for authorities
     * Java refuses to parse as standard DNS names (such as malformed numeric
     * literals like `300.1.1.1`), so downstream SSRF classification still runs.
     */
    fun extractHost(uri: URI): String? {
        uri.host?.takeIf { it.isNotEmpty() }?.let { return it }
        val authority = uri.rawAuthority?.takeIf { it.isNotEmpty() } ?: return null
        val afterUserInfo = authority.substringAfterLast('@')
        if (afterUserInfo.isEmpty()) return null
        val host =
            if (afterUserInfo.startsWith("[")) {
                val end = afterUserInfo.indexOf(']')
                if (end == -1) afterUserInfo else afterUserInfo.substring(0, end + 1)
            } else {
                afterUserInfo.substringBefore(':')
            }
        return host.takeIf { it.isNotEmpty() }
    }
}

/**
 * Fetches a web article over HTTPS, extracts its readable content, packages it
 * into a canonical EPUB 3 file, and imports it into the user's library.
 */
interface WebArticleRepository {
    suspend fun saveArticle(
        userId: String,
        request: SaveWebArticleRequest,
    ): Result<Book>
}

/**
 * Fallback repository for legacy constructors and tests that do not exercise
 * web-article saving.
 */
object NoOpWebArticleRepository : WebArticleRepository {
    override suspend fun saveArticle(
        userId: String,
        request: SaveWebArticleRequest,
    ): Result<Book> =
        Result.failure(
            WebArticleException(
                WebArticleErrorCode.IMPORT_FAILED,
                "Web article saving is not configured",
            ),
        )
}
