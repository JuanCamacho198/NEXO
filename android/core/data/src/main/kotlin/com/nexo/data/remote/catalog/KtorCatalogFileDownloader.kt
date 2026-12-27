package com.nexo.data.remote.catalog

import com.nexo.debug.DebugLog
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogFileSource
import com.nexo.domain.model.catalogError
import com.nexo.domain.model.isCatalogError
import com.nexo.domain.model.mapHttpStatusToCode
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Production [CatalogFileSource] over the shared catalog [HttpClient].
 *
 * Reads the response body in fixed-size chunks straight into the destination
 * file so a large EPUB or audiobook chapter never has to fit in memory,
 * reporting `(bytesSoFar, contentLengthOrNull)` after every chunk.
 *
 * Supports HTTP Range resume: when [destination] already exists with non-zero
 * bytes (e.g. a `.part` file from an interrupted transfer), sends
 * `Range: bytes=<existingLen>-`:
 * - `206 Partial Content`: appends to [destination] and reports cumulative bytes.
 * - `200 OK`: truncates and overwrites [destination] from byte 0.
 * - `416 Range Not Satisfiable`: deletes the corrupt partial file and retries
 *   once from byte 0.
 *
 * Not part of [CatalogHttpTransport]: catalog JSON GETs stay on that narrow
 * port, binary streaming stays here. Both share the same client identity
 * (identified UA + connect timeout from `NetworkModule.catalogHttpClient`).
 */
class KtorCatalogFileDownloader(
    private val client: HttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : CatalogFileSource {
    override suspend fun download(
        url: String,
        destination: File,
        onProgress: (Long, Long?) -> Unit,
    ): Unit =
        withContext(ioDispatcher) {
            try {
                destination.parentFile?.mkdirs()
                var existingLen = if (destination.exists()) destination.length().coerceAtLeast(0L) else 0L
                var retriedAfter416 = false

                while (true) {
                    var shouldRetryFromZero = false
                    // The shared client limits the whole request, body included, which no
                    // large book survives. Only silence on the socket ends a download.
                    val request =
                        client.prepareGet(url) {
                            if (existingLen > 0L) {
                                header(HttpHeaders.Range, "bytes=$existingLen-")
                            }
                            timeout {
                                requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                                socketTimeoutMillis = STALLED_MILLIS
                            }
                        }
                    request.execute { response ->
                        if (
                            response.status == HttpStatusCode.RequestedRangeNotSatisfiable &&
                            existingLen > 0L &&
                            !retriedAfter416
                        ) {
                            destination.delete()
                            existingLen = 0L
                            retriedAfter416 = true
                            shouldRetryFromZero = true
                            return@execute
                        }
                        if (!response.status.isSuccess()) {
                            DebugLog.expected(
                                TAG,
                                "download rejected: status=${response.status.value} host=${response.request.url.host}",
                            )
                            throw catalogError(
                                mapHttpStatusToCode(response.status.value),
                                "download status ${response.status.value}",
                            )
                        }
                        val isPartial = existingLen > 0L && response.status == HttpStatusCode.PartialContent
                        val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                        val totalBytes =
                            if (isPartial) {
                                parseContentRangeTotal(response.headers[HttpHeaders.ContentRange])
                                    ?: contentLength?.let { existingLen + it }
                            } else {
                                contentLength
                            }
                        val startOffset = if (isPartial) existingLen else 0L
                        val channel = response.bodyAsChannel()
                        FileOutputStream(destination, isPartial).use { out ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var written = startOffset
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
                    if (!shouldRetryFromZero) break
                }
            } catch (err: Throwable) {
                if (err is kotlinx.coroutines.CancellationException) throw err
                if (isCatalogError(err)) throw err
                DebugLog.expected(TAG, "download failed: ${describeFailure(err)}")
                throw catalogError(CatalogErrorCode.NETWORK_ERROR, "catalog download failed", err)
            }
        }

    internal companion object {
        const val TAG = "CatalogDownload"
        const val STALLED_MILLIS = 30_000L
        const val MAX_LOGGED_CAUSES = 4

        /** Keeps the host, drops path and query: a download URL names the book being read. */
        val URL_PATH = Regex("(https?://[^/\\s,\\]]+)[^\\s,\\]]*")

        fun parseContentRangeTotal(headerValue: String?): Long? {
            val totalPart = headerValue?.substringAfterLast('/', missingDelimiterValue = "")?.trim() ?: return null
            return totalPart.toLongOrNull()?.takeIf { it > 0L }
        }

        fun describeFailure(err: Throwable): String =
            generateSequence(err) { it.cause }
                .take(MAX_LOGGED_CAUSES)
                .joinToString(" <- ") { "${it.javaClass.name}: ${it.message.orEmpty().replace(URL_PATH, "$1")}" }
    }
}
