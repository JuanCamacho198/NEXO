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
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Production [CatalogFileSource] over the shared catalog [HttpClient].
 *
 * Reads the response body in fixed-size chunks straight into the destination
 * file so a large EPUB never has to fit in memory, reporting
 * `(bytesSoFar, contentLengthOrNull)` after every chunk. `totalBytes` comes
 * from the GET `Content-Length` header — no extra HEAD request.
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
                // The shared client limits the whole request, body included, which no
                // large book survives. Only silence on the socket ends a download.
                val request =
                    client.prepareGet(url) {
                        timeout {
                            requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                            socketTimeoutMillis = STALLED_MILLIS
                        }
                    }
                request.execute { response ->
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
                    val totalBytes = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                    val channel = response.bodyAsChannel()
                    destination.outputStream().use { out ->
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
            } catch (err: Throwable) {
                if (err is kotlinx.coroutines.CancellationException) throw err
                if (isCatalogError(err)) throw err
                DebugLog.expected(TAG, "download failed: ${describeFailure(err)}")
                throw catalogError(CatalogErrorCode.NETWORK_ERROR, "catalog download failed", err)
            }
        }

    private companion object {
        const val TAG = "CatalogDownload"
        const val STALLED_MILLIS = 30_000L
        const val MAX_LOGGED_CAUSES = 4

        /** Keeps the host, drops path and query: a download URL names the book being read. */
        val URL_PATH = Regex("(https?://[^/\\s,\\]]+)[^\\s,\\]]*")

        fun describeFailure(err: Throwable): String =
            generateSequence(err) { it.cause }
                .take(MAX_LOGGED_CAUSES)
                .joinToString(" <- ") { "${it.javaClass.name}: ${it.message.orEmpty().replace(URL_PATH, "$1")}" }
    }
}
