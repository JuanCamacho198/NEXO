package com.nexo.data.remote.catalog

import com.nexo.debug.DebugLog
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Contract evidence for [KtorCatalogFileDownloader]: body is streamed to disk,
 * `Content-Length` surfaces as `totalBytes`, and failures are typed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class KtorCatalogFileDownloaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun download_streamsBody_andReportsContentLength() =
        runTest {
            val payload = ByteArray(2048) { 7 }
            val engine =
                MockEngine {
                    respond(
                        content = payload,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentLength, payload.size.toString()),
                    )
                }
            val client = HttpClient(engine)
            val destination = tempFolder.newFile("book.epub")
            var lastBytes = 0L
            var lastTotal: Long? = null

            KtorCatalogFileDownloader(client, UnconfinedTestDispatcher(testScheduler))
                .download("https://example.com/book.epub", destination) { bytes, total ->
                    lastBytes = bytes
                    lastTotal = total
                }

            assertEquals(payload.size.toLong(), destination.length())
            assertEquals(payload.size.toLong(), lastBytes)
            assertEquals(payload.size.toLong(), lastTotal)
        }

    @Test
    fun nonSuccessStatus_mapsToUpstreamError() =
        runTest {
            val engine = MockEngine { respondError(HttpStatusCode.InternalServerError) }
            val client = HttpClient(engine)
            val destination = tempFolder.newFile("book.epub")

            val error =
                runCatching {
                    KtorCatalogFileDownloader(client, UnconfinedTestDispatcher(testScheduler))
                        .download("https://example.com/book.epub", destination) { _, _ -> }
                }.exceptionOrNull()

            assertTrue(error is CatalogException)
            assertEquals(CatalogErrorCode.UPSTREAM_ERROR, (error as CatalogException).code)
        }

    @Test
    fun engineFailure_mapsToNetworkError() =
        runTest {
            val engine = MockEngine { throw java.io.IOException("boom") }
            val client = HttpClient(engine)
            val destination = tempFolder.newFile("book.epub")

            val error =
                runCatching {
                    KtorCatalogFileDownloader(client, UnconfinedTestDispatcher(testScheduler))
                        .download("https://example.com/book.epub", destination) { _, _ -> }
                }.exceptionOrNull()

            assertTrue(error is CatalogException)
            assertEquals(CatalogErrorCode.NETWORK_ERROR, (error as CatalogException).code)
        }

    @Test
    fun transferLongerThanTheClientRequestTimeout_stillCompletes() =
        runBlocking {
            val chunks = 6
            val engine =
                MockEngine {
                    val body =
                        CoroutineScope(Dispatchers.IO).writer {
                            repeat(chunks) {
                                delay(CLIENT_REQUEST_TIMEOUT_MS / 2)
                                channel.writeFully(ByteArray(CHUNK_BYTES))
                                channel.flush()
                            }
                        }
                    respond(content = body.channel, status = HttpStatusCode.OK)
                }
            val client =
                HttpClient(engine) {
                    install(HttpTimeout) { requestTimeoutMillis = CLIENT_REQUEST_TIMEOUT_MS }
                }
            val destination = tempFolder.newFile("book.epub")

            KtorCatalogFileDownloader(client).download("https://example.com/book.epub", destination) { _, _ -> }

            assertEquals(chunks.toLong() * CHUNK_BYTES, destination.length())
        }

    @Test
    fun transportFailure_keepsItsCause_andLogsItWithoutTheBookPath() =
        runTest {
            val engine = MockEngine { throw java.io.IOException("reset at https://example.com/secret-title.epub?q=1") }
            DebugLog.clear()

            val error =
                runCatching {
                    KtorCatalogFileDownloader(HttpClient(engine), UnconfinedTestDispatcher(testScheduler))
                        .download("https://example.com/secret-title.epub", tempFolder.newFile("book.epub")) { _, _ -> }
                }.exceptionOrNull()

            assertTrue(error?.cause is java.io.IOException)
            val logged =
                DebugLog.events.value
                    .first()
                    .message
            assertTrue(logged, logged.contains("java.io.IOException: reset at https://example.com"))
            assertFalse(logged, logged.contains("secret-title"))
        }

    private companion object {
        const val CLIENT_REQUEST_TIMEOUT_MS = 200L
        const val CHUNK_BYTES = 1024
    }
}
