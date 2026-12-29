package com.nexo.data.webarticle

import com.nexo.data.remote.addons.AddonNetworkGuard
import com.nexo.domain.webarticle.WebArticleErrorCode
import com.nexo.domain.webarticle.WebArticleException
import com.nexo.domain.webarticle.WebArticleUrlNormalizer
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

data class FetchedHtmlPage(
    val finalUrl: String,
    val html: String,
    val contentType: String?,
)

sealed interface FetchedWebResource {
    val finalUrl: String
    val contentType: String?

    data class Html(
        override val finalUrl: String,
        val html: String,
        override val contentType: String?,
    ) : FetchedWebResource

    data class Pdf(
        override val finalUrl: String,
        val bytes: ByteArray,
        override val contentType: String?,
        val suggestedFileName: String? = null,
    ) : FetchedWebResource {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Pdf) return false
            return finalUrl == other.finalUrl &&
                contentType == other.contentType &&
                suggestedFileName == other.suggestedFileName &&
                bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int {
            var result = finalUrl.hashCode()
            result = 31 * result + bytes.contentHashCode()
            result = 31 * result + (contentType?.hashCode() ?: 0)
            result = 31 * result + (suggestedFileName?.hashCode() ?: 0)
            return result
        }
    }
}

data class FetchedFeedPage(
    val finalUrl: String,
    val body: String,
    val contentType: String?,
)

data class FetchedImageAsset(
    val url: String,
    val mediaType: String,
    val extension: String,
    val bytes: ByteArray,
)

interface WebArticleFetcher {
    suspend fun fetchHtml(url: String): FetchedHtmlPage

    suspend fun fetchArticleOrPdf(url: String): FetchedWebResource {
        val page = fetchHtml(url)
        return FetchedWebResource.Html(
            finalUrl = page.finalUrl,
            html = page.html,
            contentType = page.contentType,
        )
    }

    suspend fun fetchFeed(url: String): FetchedFeedPage {
        val page = fetchHtml(url)
        return FetchedFeedPage(
            finalUrl = page.finalUrl,
            body = page.html,
            contentType = page.contentType,
        )
    }

    suspend fun fetchImage(
        url: String,
        maxBytes: Int = MAX_IMAGE_BYTES,
    ): FetchedImageAsset?

    companion object {
        const val MAX_HTML_BYTES = 5 * 1024 * 1024
        const val MAX_PDF_BYTES = 50 * 1024 * 1024
        const val MAX_FEED_BYTES = 2 * 1024 * 1024
        const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
        const val MAX_TOTAL_IMAGE_BYTES = 10 * 1024 * 1024
        const val MAX_IMAGES = 25
        const val IMAGE_TIMEOUT_MS = 8_000L
    }
}

/**
 * Strict anti-SSRF HTTP fetcher for web articles, direct PDF links, RSS/Atom
 * feeds, and offline article images.
 *
 * Security invariants:
 * - Always enforces `allowLocal = false` through [AddonNetworkGuard] and the
 *   injected OkHttp client's `AddonGuardedDns(allowLocal = { false })`.
 * - Auto-upgrades initial `http://` URLs to `https://` and refuses non-HTTPS
 *   schemes or downgrade redirects.
 * - Manually follows at most [MAX_REDIRECTS] hops (301/302/303/307/308),
 *   re-running the HTTPS + SSRF guard on every hop.
 * - Streams response bodies with hard byte caps (5 MiB HTML, 50 MiB PDF,
 *   2 MiB RSS/Atom feeds, per-image and total caps for offline images) and
 *   never sends cookies.
 */
class KtorWebArticleFetcher(
    private val client: HttpClient,
    private val userAgent: String = WEB_ARTICLE_USER_AGENT,
    private val resolveHost: suspend (host: String) -> List<InetAddress> = { host ->
        withContext(Dispatchers.IO) { InetAddress.getAllByName(host).toList() }
    },
    private val maxHtmlBytes: Int = WebArticleFetcher.MAX_HTML_BYTES,
    private val maxPdfBytes: Int = WebArticleFetcher.MAX_PDF_BYTES,
    private val maxFeedBytes: Int = WebArticleFetcher.MAX_FEED_BYTES,
    private val imageTimeoutMs: Long = WebArticleFetcher.IMAGE_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : WebArticleFetcher {
    override suspend fun fetchHtml(url: String): FetchedHtmlPage {
        val initialUrl = WebArticleUrlNormalizer.normalize(url)
        return runGuardedFetch("Failed to fetch web article") {
            val response =
                executeGuardedRequest(
                    initialUrl = initialUrl,
                    acceptHeader = HTML_ACCEPT_HEADER,
                    resolveLimit = { contentType ->
                        validateHtmlContentType(contentType)
                        maxHtmlBytes
                    },
                )
            FetchedHtmlPage(
                finalUrl = response.finalUrl,
                html = decodeHtmlBytes(response.bytes, response.contentType),
                contentType = response.contentType,
            )
        }
    }

    override suspend fun fetchArticleOrPdf(url: String): FetchedWebResource {
        val initialUrl = WebArticleUrlNormalizer.normalize(url)
        return runGuardedFetch("Failed to fetch web article") {
            var detectedKind = ResourceKind.HTML
            val response =
                executeGuardedRequest(
                    initialUrl = initialUrl,
                    acceptHeader = ARTICLE_OR_PDF_ACCEPT_HEADER,
                    perHopTimeoutMs = PDF_REQUEST_TIMEOUT_MS,
                    resolveLimit = { contentType ->
                        detectedKind = classifyArticleOrPdfContentType(contentType)
                        when (detectedKind) {
                            ResourceKind.PDF, ResourceKind.OCTET_STREAM -> maxPdfBytes
                            ResourceKind.HTML -> maxHtmlBytes
                        }
                    },
                    validatePrefix = { prefix ->
                        if (detectedKind == ResourceKind.OCTET_STREAM && !hasPdfMagic(prefix)) {
                            throw WebArticleException(
                                WebArticleErrorCode.NOT_HTML,
                                "Unsupported binary content type",
                            )
                        }
                    },
                )
            val isPdf =
                when (detectedKind) {
                    ResourceKind.PDF -> hasPdfMagic(response.bytes)
                    ResourceKind.OCTET_STREAM -> hasPdfMagic(response.bytes)
                    ResourceKind.HTML -> false
                }
            if (detectedKind == ResourceKind.PDF && !isPdf) {
                throw WebArticleException(
                    WebArticleErrorCode.NOT_HTML,
                    "Response declared application/pdf without valid PDF header",
                )
            }
            if (isPdf) {
                FetchedWebResource.Pdf(
                    finalUrl = response.finalUrl,
                    bytes = response.bytes,
                    contentType = response.contentType,
                    suggestedFileName = extractFilenameFromContentDisposition(response.contentDisposition),
                )
            } else {
                FetchedWebResource.Html(
                    finalUrl = response.finalUrl,
                    html = decodeHtmlBytes(response.bytes, response.contentType),
                    contentType = response.contentType,
                )
            }
        }
    }

    override suspend fun fetchFeed(url: String): FetchedFeedPage {
        val initialUrl = WebArticleUrlNormalizer.normalize(url)
        return runGuardedFetch("Failed to fetch RSS feed") {
            val response =
                executeGuardedRequest(
                    initialUrl = initialUrl,
                    acceptHeader = FEED_ACCEPT_HEADER,
                    resolveLimit = { maxFeedBytes },
                )
            FetchedFeedPage(
                finalUrl = response.finalUrl,
                body = decodeHtmlBytes(response.bytes, response.contentType),
                contentType = response.contentType,
            )
        }
    }

    override suspend fun fetchImage(
        url: String,
        maxBytes: Int,
    ): FetchedImageAsset? {
        val boundedMax = maxBytes.coerceAtMost(WebArticleFetcher.MAX_IMAGE_BYTES)
        if (boundedMax <= 0) return null
        val normalizedUrl = runCatching { WebArticleUrlNormalizer.normalize(url) }.getOrNull() ?: return null

        return try {
            withContext(ioDispatcher) {
                withTimeoutOrNull(imageTimeoutMs) {
                    val response =
                        executeGuardedRequest(
                            initialUrl = normalizedUrl,
                            acceptHeader = IMAGE_ACCEPT_HEADER,
                            perHopTimeoutMs = imageTimeoutMs,
                            resolveLimit = { boundedMax },
                        )
                    val (extension, mediaType) = detectImageType(response.contentType, response.bytes) ?: return@withTimeoutOrNull null
                    FetchedImageAsset(
                        url = url,
                        mediaType = mediaType,
                        extension = extension,
                        bytes = response.bytes,
                    )
                }
            }
        } catch (err: CancellationException) {
            throw err
        } catch (_: Throwable) {
            // Image download failures are non-fatal for article saving.
            null
        }
    }

    private suspend inline fun <T> runGuardedFetch(
        fallbackMessage: String,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (err: CancellationException) {
            throw err
        } catch (err: WebArticleException) {
            throw err
        } catch (err: Throwable) {
            throw WebArticleException(
                code = WebArticleErrorCode.NETWORK,
                message = err.message ?: fallbackMessage,
                cause = err,
            )
        }

    private enum class ResourceKind {
        HTML,
        PDF,
        OCTET_STREAM,
    }

    private data class GuardedResponse(
        val finalUrl: String,
        val contentType: String?,
        val contentDisposition: String?,
        val bytes: ByteArray,
    )

    private sealed interface HopOutcome {
        data class Redirect(
            val nextUrl: String,
        ) : HopOutcome

        data class Body(
            val response: GuardedResponse,
        ) : HopOutcome
    }

    private suspend fun executeGuardedRequest(
        initialUrl: String,
        acceptHeader: String,
        perHopTimeoutMs: Long? = null,
        resolveLimit: (String?) -> Int,
        validatePrefix: ((ByteArray) -> Unit)? = null,
    ): GuardedResponse {
        var currentUrl = initialUrl
        var redirectsFollowed = 0

        while (true) {
            guardHop(currentUrl)
            val outcome =
                client
                    .prepareGet(currentUrl) {
                        header(HttpHeaders.UserAgent, userAgent)
                        header(HttpHeaders.Accept, acceptHeader)
                        if (perHopTimeoutMs != null && client.pluginOrNull(HttpTimeout) != null) {
                            timeout {
                                requestTimeoutMillis = perHopTimeoutMs
                                socketTimeoutMillis = perHopTimeoutMs.coerceAtMost(PDF_SOCKET_TIMEOUT_MS)
                            }
                        }
                    }.execute { response ->
                        val status = response.status.value
                        if (status in REDIRECT_STATUSES) {
                            if (redirectsFollowed >= MAX_REDIRECTS) {
                                throw WebArticleException(WebArticleErrorCode.NETWORK, "Too many redirects")
                            }
                            val location =
                                response.headers[HttpHeaders.Location]
                                    ?: throw WebArticleException(WebArticleErrorCode.NETWORK, "Redirect missing Location header")
                            val nextUrl = resolveRedirectHop(currentUrl, location)
                            return@execute HopOutcome.Redirect(nextUrl)
                        }
                        if (status !in HTTP_OK_START..HTTP_OK_END) {
                            throw WebArticleException(
                                WebArticleErrorCode.NETWORK,
                                "Server responded with HTTP $status",
                            )
                        }
                        val contentType = response.headers[HttpHeaders.ContentType]
                        val maxBytes = resolveLimit(contentType)

                        val declaredLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                        if (declaredLength != null && declaredLength > maxBytes.toLong()) {
                            throw WebArticleException(
                                WebArticleErrorCode.TOO_LARGE,
                                "Response exceeds maximum allowed size",
                            )
                        }
                        val bytes = readBoundedBytes(response.bodyAsChannel(), maxBytes, validatePrefix)
                        HopOutcome.Body(
                            GuardedResponse(
                                finalUrl = currentUrl,
                                contentType = contentType,
                                contentDisposition = response.headers[HttpHeaders.ContentDisposition],
                                bytes = bytes,
                            ),
                        )
                    }

            when (outcome) {
                is HopOutcome.Redirect -> {
                    currentUrl = outcome.nextUrl
                    redirectsFollowed++
                }
                is HopOutcome.Body -> return outcome.response
            }
        }
    }

    private suspend fun guardHop(url: String) {
        val uri =
            try {
                URI(url)
            } catch (err: Exception) {
                throw WebArticleException(WebArticleErrorCode.INVALID_URL, "Malformed URL: $url", cause = err)
            }
        if (!uri.scheme.equals("https", ignoreCase = true)) {
            throw WebArticleException(WebArticleErrorCode.INVALID_URL, "HTTPS is required")
        }
        val host =
            WebArticleUrlNormalizer.extractHost(uri)
                ?: throw WebArticleException(WebArticleErrorCode.INVALID_URL, "URL has no host")

        val literalClass = AddonNetworkGuard.classifyHostLiteral(host)
        if (literalClass != null) {
            if (!AddonNetworkGuard.isAllowedClass(literalClass, allowLocal = false)) {
                throw WebArticleException(WebArticleErrorCode.BLOCKED_ADDRESS, "Blocked address: $host")
            }
            return
        }

        val addresses =
            try {
                resolveHost(host)
            } catch (err: CancellationException) {
                throw err
            } catch (err: Throwable) {
                throw WebArticleException(WebArticleErrorCode.NETWORK, "Failed to resolve host: $host", cause = err)
            }
        if (addresses.isEmpty()) {
            throw WebArticleException(WebArticleErrorCode.BLOCKED_ADDRESS, "No addresses resolved for $host")
        }
        for (address in addresses) {
            val addressClass = AddonNetworkGuard.classifyIp(address)
            if (!AddonNetworkGuard.isAllowedClass(addressClass, allowLocal = false)) {
                throw WebArticleException(WebArticleErrorCode.BLOCKED_ADDRESS, "Blocked address: $host")
            }
        }
    }

    private fun resolveRedirectHop(
        currentUrl: String,
        location: String,
    ): String {
        val base =
            try {
                URI(currentUrl)
            } catch (err: Exception) {
                throw WebArticleException(WebArticleErrorCode.INVALID_URL, "Invalid base URL", cause = err)
            }
        val resolved =
            try {
                base.resolve(location.trim())
            } catch (err: Exception) {
                throw WebArticleException(WebArticleErrorCode.NETWORK, "Invalid redirect location", cause = err)
            }
        if (!resolved.scheme.equals("https", ignoreCase = true)) {
            throw WebArticleException(
                WebArticleErrorCode.INVALID_URL,
                "Redirect to non-HTTPS URL is not allowed",
            )
        }
        return resolved.toString()
    }

    private fun validateHtmlContentType(contentType: String?) {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        if (mime != null && mime !in ALLOWED_HTML_MIME_TYPES) {
            throw WebArticleException(
                WebArticleErrorCode.NOT_HTML,
                "Unsupported content type: $mime",
            )
        }
        if (mime.isNullOrEmpty()) {
            throw WebArticleException(
                WebArticleErrorCode.NOT_HTML,
                "Missing HTML content type",
            )
        }
    }

    private fun classifyArticleOrPdfContentType(contentType: String?): ResourceKind {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        return when {
            mime in ALLOWED_HTML_MIME_TYPES -> ResourceKind.HTML
            mime in ALLOWED_PDF_MIME_TYPES -> ResourceKind.PDF
            mime.isNullOrEmpty() || mime == OCTET_STREAM_MIME -> ResourceKind.OCTET_STREAM
            else ->
                throw WebArticleException(
                    WebArticleErrorCode.NOT_HTML,
                    "Unsupported content type: $mime",
                )
        }
    }

    private fun hasPdfMagic(bytes: ByteArray): Boolean {
        if (bytes.size < PDF_MAGIC_BYTES.size) return false
        for (i in PDF_MAGIC_BYTES.indices) {
            if (bytes[i] != PDF_MAGIC_BYTES[i]) return false
        }
        return true
    }

    private fun extractFilenameFromContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val match = CONTENT_DISPOSITION_FILENAME_REGEX.find(header) ?: return null
        return match.groupValues[1]
            .trim()
            .trim('"', '\'')
            .takeIf { it.isNotEmpty() }
    }

    private suspend fun readBoundedBytes(
        channel: ByteReadChannel,
        maxBytes: Int,
        validatePrefix: ((ByteArray) -> Unit)? = null,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        var total = 0
        var prefixChecked = false
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read == -1) break
            if (read > 0) {
                total += read
                if (total > maxBytes) {
                    throw WebArticleException(
                        WebArticleErrorCode.TOO_LARGE,
                        "Response exceeds maximum allowed size of $maxBytes bytes",
                    )
                }
                output.write(buffer, 0, read)
                if (!prefixChecked && validatePrefix != null && total >= PDF_MAGIC_BYTES.size) {
                    validatePrefix(output.toByteArray())
                    prefixChecked = true
                }
            }
        }
        val result = output.toByteArray()
        if (!prefixChecked && validatePrefix != null) {
            validatePrefix(result)
        }
        return result
    }

    internal fun decodeHtmlBytes(
        bytes: ByteArray,
        contentType: String?,
    ): String {
        val declaredCharset = extractCharset(contentType)
        if (declaredCharset != null) {
            return String(bytes, declaredCharset).removePrefix("\uFEFF")
        }
        val strictUtf8 =
            runCatching {
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            }.getOrNull()
        if (strictUtf8 != null) {
            return strictUtf8.removePrefix("\uFEFF")
        }
        val fallback = runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)
        return String(bytes, fallback).removePrefix("\uFEFF")
    }

    private fun extractCharset(contentType: String?): Charset? {
        if (contentType.isNullOrBlank()) return null
        val match = CHARSET_REGEX.find(contentType) ?: return null
        val name = match.groupValues[1].trim().trim('"', '\'')
        return runCatching { Charset.forName(name) }.getOrNull()
    }

    private fun detectImageType(
        contentType: String?,
        bytes: ByteArray,
    ): Pair<String, String>? {
        if (bytes.isEmpty()) return null
        magicImageType(bytes)?.let { return it }
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US) ?: return null
        return when (mime) {
            "image/png" -> "png" to "image/png"
            "image/jpeg", "image/jpg" -> "jpg" to "image/jpeg"
            "image/gif" -> "gif" to "image/gif"
            "image/webp" -> "webp" to "image/webp"
            else -> null
        }
    }

    private fun magicImageType(bytes: ByteArray): Pair<String, String>? {
        if (bytes.size >= PNG_MAGIC_LEN &&
            bytes[0] == PNG_BYTE_0 &&
            bytes[1] == PNG_BYTE_1 &&
            bytes[2] == PNG_BYTE_2 &&
            bytes[3] == PNG_BYTE_3
        ) {
            return "png" to "image/png"
        }
        if (bytes.size >= JPEG_MAGIC_LEN &&
            bytes[0] == JPEG_BYTE_0 &&
            bytes[1] == JPEG_BYTE_1 &&
            bytes[2] == JPEG_BYTE_2
        ) {
            return "jpg" to "image/jpeg"
        }
        if (bytes.size >= GIF_MAGIC_LEN &&
            bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte()
        ) {
            return "gif" to "image/gif"
        }
        if (bytes.size >= WEBP_MAGIC_LEN &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[WEBP_TAG_OFFSET] == 'W'.code.toByte() &&
            bytes[WEBP_TAG_OFFSET + 1] == 'E'.code.toByte() &&
            bytes[WEBP_TAG_OFFSET + 2] == 'B'.code.toByte() &&
            bytes[WEBP_TAG_OFFSET + 3] == 'P'.code.toByte()
        ) {
            return "webp" to "image/webp"
        }
        return null
    }

    companion object {
        const val WEB_ARTICLE_USER_AGENT = "Mozilla/5.0 (compatible; NEXO/1.0; +https://nexo.app)"
        private const val HTML_ACCEPT_HEADER = "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8"
        private const val ARTICLE_OR_PDF_ACCEPT_HEADER =
            "text/html,application/xhtml+xml,application/pdf;q=0.9,*/*;q=0.8"
        private const val FEED_ACCEPT_HEADER =
            "application/rss+xml,application/atom+xml,application/xml,text/xml;q=0.9,text/html;q=0.5,*/*;q=0.2"
        private const val IMAGE_ACCEPT_HEADER = "image/webp,image/png,image/jpeg,image/gif;q=0.9,*/*;q=0.5"
        private const val OCTET_STREAM_MIME = "application/octet-stream"
        private const val MAX_REDIRECTS = 5
        private const val HTTP_OK_START = 200
        private const val HTTP_OK_END = 299
        private const val STREAM_BUFFER_SIZE = 8192
        private const val PDF_REQUEST_TIMEOUT_MS = 60_000L
        private const val PDF_SOCKET_TIMEOUT_MS = 30_000L
        private const val PNG_MAGIC_LEN = 4
        private const val PNG_BYTE_0 = 0x89.toByte()
        private const val PNG_BYTE_1 = 0x50.toByte()
        private const val PNG_BYTE_2 = 0x4E.toByte()
        private const val PNG_BYTE_3 = 0x47.toByte()
        private const val JPEG_MAGIC_LEN = 3
        private const val JPEG_BYTE_0 = 0xFF.toByte()
        private const val JPEG_BYTE_1 = 0xD8.toByte()
        private const val JPEG_BYTE_2 = 0xFF.toByte()
        private const val GIF_MAGIC_LEN = 3
        private const val WEBP_MAGIC_LEN = 12
        private const val WEBP_TAG_OFFSET = 8

        private val PDF_MAGIC_BYTES = "%PDF-".toByteArray(Charsets.US_ASCII)
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private val ALLOWED_HTML_MIME_TYPES = setOf("text/html", "application/xhtml+xml")
        private val ALLOWED_PDF_MIME_TYPES = setOf("application/pdf", "application/x-pdf")
        private val CHARSET_REGEX = Regex("""charset\s*=\s*([^\s;]+)""", RegexOption.IGNORE_CASE)
        private val CONTENT_DISPOSITION_FILENAME_REGEX =
            Regex("""filename\*?=(?:UTF-8''|utf-8'')?("[^"]+"|[^;\s]+)""", RegexOption.IGNORE_CASE)
    }
}
