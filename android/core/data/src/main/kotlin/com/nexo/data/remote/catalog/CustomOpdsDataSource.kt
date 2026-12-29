package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.catalogError
import com.nexo.domain.model.mapHttpStatusToCode
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.net.URLEncoder

/** Result of testing connectivity and authentication against a custom OPDS 1.2 server. */
data class OpdsConnectionResult(
    val success: Boolean,
    val feedTitle: String? = null,
    val entryCount: Int = 0,
    val errorMessage: String? = null,
)

/**
 * Client for user-configured OPDS 1.2 servers (Komga, Kavita, Calibre-Web, etc.).
 *
 * - Reuses [OpdsCatalogParser] with `allowHttp = true` so LAN instances work cleanly.
 * - Attaches RFC 7617 Basic Auth when the [CustomOpdsServer] has credentials.
 * - Supports browsing subsections, searching via OpenSearch / OPDS search templates,
 *   and streaming `.cbz` / `.cb7` / `.cbr` / `.epub` / `.pdf` downloads to disk.
 */
class CustomOpdsDataSource(
    private val transport: CatalogHttpTransport,
    private val httpClient: HttpClient? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun testConnection(server: CustomOpdsServer): OpdsConnectionResult =
        try {
            val response = transport.get(server.url, extraHeaders = buildHeaders(server))
            if (!response.status.isHttpSuccess()) {
                OpdsConnectionResult(
                    success = false,
                    errorMessage = "HTTP ${response.status}",
                )
            } else {
                val feed = OpdsCatalogParser.parse(response.body, baseUrl = server.url, allowHttp = true)
                if (feed.title == null && feed.entries.isEmpty()) {
                    OpdsConnectionResult(
                        success = false,
                        errorMessage = "Response is not a valid OPDS Atom feed",
                    )
                } else {
                    OpdsConnectionResult(
                        success = true,
                        feedTitle = feed.title,
                        entryCount = feed.entries.size,
                    )
                }
            }
        } catch (err: Throwable) {
            OpdsConnectionResult(
                success = false,
                errorMessage = err.message ?: "Connection failed",
            )
        }

    suspend fun browse(
        server: CustomOpdsServer,
        feedUrl: String = server.url,
    ): OpdsFeed {
        val response = transport.getWithRetry(feedUrl, extraHeaders = buildHeaders(server))
        return OpdsCatalogParser.parse(response.body, baseUrl = feedUrl, allowHttp = true)
    }

    suspend fun search(
        server: CustomOpdsServer,
        query: String,
        searchUrlHint: String? = null,
    ): OpdsFeed {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return browse(server)

        val headers = buildHeaders(server)
        val effectiveSearchUrl = searchUrlHint ?: browse(server).searchUrl
        val resolvedTemplate = resolveSearchTemplate(server, effectiveSearchUrl, headers)
        val targetUrl =
            if (resolvedTemplate != null) {
                expandSearchTemplate(resolvedTemplate, trimmed)
            } else {
                appendQueryParam(server.url, "query", trimmed)
            }
        val response = transport.getWithRetry(targetUrl, extraHeaders = headers)
        return OpdsCatalogParser.parse(response.body, baseUrl = targetUrl, allowHttp = true)
    }

    suspend fun downloadToFile(
        server: CustomOpdsServer,
        downloadUrl: String,
        destination: File,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): File =
        withContext(ioDispatcher) {
            val client =
                httpClient
                    ?: throw catalogError(CatalogErrorCode.NETWORK_ERROR, "HTTP client unavailable for download")
            destination.parentFile?.mkdirs()
            val partFile = File(destination.parentFile, "${destination.name}.part")
            try {
                val request =
                    client.prepareGet(downloadUrl) {
                        header(HttpHeaders.UserAgent, ANDROID_USER_AGENT)
                        server.basicAuthHeader()?.let { header(HttpHeaders.Authorization, it) }
                        timeout {
                            requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                            socketTimeoutMillis = DOWNLOAD_SOCKET_TIMEOUT_MS
                        }
                    }
                request.execute { response ->
                    if (!response.status.isSuccess()) {
                        throw catalogError(
                            mapHttpStatusToCode(response.status.value),
                            "OPDS download failed with HTTP ${response.status.value}",
                        )
                    }
                    val totalBytes = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    val channel = response.bodyAsChannel()
                    FileOutputStream(partFile, false).use { out ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var written = 0L
                        while (true) {
                            val read = channel.readAvailable(buffer, 0, buffer.size)
                            if (read == -1) break
                            if (read > 0) {
                                out.write(buffer, 0, read)
                                written += read
                                onProgress(written, totalBytes)
                            }
                        }
                        out.flush()
                    }
                }
                if (destination.exists()) destination.delete()
                if (!partFile.renameTo(destination)) {
                    partFile.copyTo(destination, overwrite = true)
                    partFile.delete()
                }
                destination
            } catch (err: Throwable) {
                partFile.delete()
                throw err
            }
        }

    private suspend fun resolveSearchTemplate(
        server: CustomOpdsServer,
        searchLink: String?,
        headers: Map<String, String>,
    ): String? {
        if (searchLink.isNullOrBlank()) return null
        if (SEARCH_TERMS_TOKEN in searchLink) return searchLink

        // OpenSearch description XML (Komga / Calibre-Web / Kavita return a template inside <Url template="..."/>)
        val descResponse = runCatching { transport.get(searchLink, extraHeaders = headers) }.getOrNull()
        if (descResponse != null && descResponse.status.isHttpSuccess()) {
            val extracted = extractOpenSearchTemplate(descResponse.body, baseUrl = searchLink)
            if (extracted != null) return extracted
        }
        return appendQueryParam(searchLink, "query", SEARCH_TERMS_TOKEN)
    }

    companion object {
        private const val OPDS_ACCEPT = "application/atom+xml, application/xml;q=0.9, */*;q=0.8"
        private const val SEARCH_TERMS_TOKEN = "{searchTerms}"
        private const val DOWNLOAD_SOCKET_TIMEOUT_MS = 60_000L

        private val SUPPORTED_DOWNLOAD_MIMES =
            listOf(
                "application/vnd.comicbook+zip",
                "application/x-cbz",
                "application/x-cb7",
                "application/vnd.comicbook+7z",
                "application/epub+zip",
                "application/pdf",
                "application/vnd.comicbook-rar",
                "application/x-cbr",
            )

        fun buildHeaders(server: CustomOpdsServer): Map<String, String> =
            buildMap {
                put("Accept", OPDS_ACCEPT)
                server.basicAuthHeader()?.let { put("Authorization", it) }
            }

        /** Filters and orders acquisition links for formats NEXO can import (`.cbz`, `.cb7`, `.epub`, `.pdf`, `.cbr`). */
        fun extractDownloadableLinks(entry: OpdsEntry): List<OpdsAcquisitionLink> =
            entry.acquisitionLinks
                .filter { link ->
                    val mime =
                        link.type
                            .substringBefore(';')
                            .trim()
                            .lowercase()
                    mime in SUPPORTED_DOWNLOAD_MIMES || inferFileExtension(link) != null
                }.sortedBy { link ->
                    val mime =
                        link.type
                            .substringBefore(';')
                            .trim()
                            .lowercase()
                    val idx = SUPPORTED_DOWNLOAD_MIMES.indexOf(mime)
                    if (idx >= 0) idx else SUPPORTED_DOWNLOAD_MIMES.size
                }

        fun inferFileExtension(link: OpdsAcquisitionLink): String? {
            val mime =
                link.type
                    .substringBefore(';')
                    .trim()
                    .lowercase()
            return when (mime) {
                "application/vnd.comicbook+zip", "application/x-cbz" -> "cbz"
                "application/x-cb7", "application/vnd.comicbook+7z" -> "cb7"
                "application/vnd.comicbook-rar", "application/x-cbr" -> "cbr"
                "application/epub+zip" -> "epub"
                "application/pdf" -> "pdf"
                else -> {
                    val path =
                        link.href
                            .substringBefore('?')
                            .substringBefore('#')
                            .lowercase()
                    when {
                        path.endsWith(".cbz") -> "cbz"
                        path.endsWith(".cb7") -> "cb7"
                        path.endsWith(".cbr") -> "cbr"
                        path.endsWith(".epub") -> "epub"
                        path.endsWith(".pdf") -> "pdf"
                        else -> null
                    }
                }
            }
        }

        internal fun expandSearchTemplate(
            template: String,
            query: String,
        ): String {
            val encoded = URLEncoder.encode(query, Charsets.UTF_8.name()).replace("+", "%20")
            return template.replace(SEARCH_TERMS_TOKEN, encoded)
        }

        internal fun extractOpenSearchTemplate(
            xml: String,
            baseUrl: String,
        ): String? =
            runCatching {
                val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
                parser.setInput(StringReader(xml))
                var fallbackTemplate: String? = null
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG &&
                        parser.name.substringAfter(':').equals("url", ignoreCase = true)
                    ) {
                        var typeAttr: String? = null
                        var templateAttr: String? = null
                        for (i in 0 until parser.attributeCount) {
                            when (parser.getAttributeName(i).substringAfter(':').lowercase()) {
                                "type" -> typeAttr = parser.getAttributeValue(i)
                                "template" -> templateAttr = parser.getAttributeValue(i)
                            }
                        }
                        if (!templateAttr.isNullOrBlank()) {
                            val resolved = resolveTemplateUrl(baseUrl, templateAttr)
                            if (resolved != null) {
                                if (typeAttr?.contains("atom+xml", ignoreCase = true) == true) {
                                    return@runCatching resolved
                                }
                                if (fallbackTemplate == null) fallbackTemplate = resolved
                            }
                        }
                    }
                    event = parser.next()
                }
                fallbackTemplate
            }.getOrNull()

        private fun resolveTemplateUrl(
            baseUrl: String,
            template: String,
        ): String? {
            val placeholder = "__NEXO_SEARCH_TERMS__"
            val safe = template.replace(SEARCH_TERMS_TOKEN, placeholder)
            val resolved = resolveOpdsUrl(baseUrl, safe, allowHttp = true) ?: return null
            return resolved.replace(placeholder, SEARCH_TERMS_TOKEN)
        }

        private fun appendQueryParam(
            url: String,
            key: String,
            value: String,
        ): String {
            val sep = if ('?' in url) '&' else '?'
            val encodedValue =
                if (value == SEARCH_TERMS_TOKEN) {
                    value
                } else {
                    URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
                }
            return "$url$sep$key=$encodedValue"
        }
    }
}
