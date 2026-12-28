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

    @Test
    fun resume_206PartialContent_appendsToExistingPartAndReportsTotalFromContentRange() =
        runTest {
            val part1 = byteArrayOf(1, 2, 3, 4)
            val part2 = byteArrayOf(5, 6, 7, 8, 9, 10)
            val destination = tempFolder.newFile("001.mp3.part")
            destination.writeBytes(part1)

            var receivedRange: String? = null
            val engine =
                MockEngine { request ->
                    receivedRange = request.headers[HttpHeaders.Range]
                    respond(
                        content = part2,
                        status = HttpStatusCode.PartialContent,
                        headers =
                            headersOf(
                                HttpHeaders.ContentLength to listOf(part2.size.toString()),
                                HttpHeaders.ContentRange to listOf("bytes 4-9/10"),
                            ),
                    )
                }
            var lastBytes = 0L
            var lastTotal: Long? = null

            KtorCatalogFileDownloader(HttpClient(engine), UnconfinedTestDispatcher(testScheduler))
                .download("https://example.com/001.mp3", destination) { bytes, total ->
                    lastBytes = bytes
                    lastTotal = total
                }

            assertEquals("bytes=4-", receivedRange)
            assertTrue(destination.readBytes().contentEquals(part1 + part2))
            assertEquals(10L, lastBytes)
            assertEquals(10L, lastTotal)
        }

    @Test
    fun resume_206PartialContent_withoutContentRange_usesExistingPlusContentLength() =
        runTest {
            val part1 = byteArrayOf(10, 20, 30)
            val part2 = byteArrayOf(40, 50)
            val destination = tempFolder.newFile("002.mp3.part")
            destination.writeBytes(part1)

            val engine =
                MockEngine {
                    respond(
                        content = part2,
                        status = HttpStatusCode.PartialContent,
                        headers = headersOf(HttpHeaders.ContentLength, part2.size.toString()),
                    )
                }
            var lastBytes = 0L
            var lastTotal: Long? = null

            KtorCatalogFileDownloader(HttpClient(engine), UnconfinedTestDispatcher(testScheduler))
                .download("https://example.com/002.mp3", destination) { bytes, total ->
                    lastBytes = bytes
                    lastTotal = total
                }

            assertTrue(destination.readBytes().contentEquals(part1 + part2))
            assertEquals(5L, lastBytes)
            assertEquals(5L, lastTotal)
        }

    @Test
    fun resume_200OkFallback_overwritesFromZero() =
        runTest {
            val stalePart = byteArrayOf(99, 98, 97, 96)
            val fullPayload = byteArrayOf(1, 2, 3, 4, 5, 6)
            val destination = tempFolder.newFile("003.mp3.part")
            destination.writeBytes(stalePart)

            var receivedRange: String? = null
            val engine =
                MockEngine { request ->
                    receivedRange = request.headers[HttpHeaders.Range]
                    respond(
                        content = fullPayload,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentLength, fullPayload.size.toString()),
                    )
                }
            var lastBytes = 0L
            var lastTotal: Long? = null

            KtorCatalogFileDownloader(HttpClient(engine), UnconfinedTestDispatcher(testScheduler))
                .download("https://example.com/003.mp3", destination) { bytes, total ->
                    lastBytes = bytes
                    lastTotal = total
                }

            assertEquals("bytes=4-", receivedRange)
            assertTrue(destination.readBytes().contentEquals(fullPayload))
            assertEquals(fullPayload.size.toLong(), lastBytes)
            assertEquals(fullPayload.size.toLong(), lastTotal)
        }

    @Test
    fun resume_416RangeNotSatisfiable_deletesPartAndRetriesFromZeroOnce() =
        runTest {
            val corruptPart = ByteArray(20) { 9 }
            val fullPayload = byteArrayOf(11, 22, 33, 44, 55)
            val destination = tempFolder.newFile("004.mp3.part")
            destination.writeBytes(corruptPart)

            val seenRanges = mutableListOf<String?>()
            val engine =
                MockEngine { request ->
                    val range = request.headers[HttpHeaders.Range]
                    seenRanges += range
                    if (seenRanges.size == 1) {
                        respondError(HttpStatusCode.RequestedRangeNotSatisfiable)
                    } else {
                        respond(
                            content = fullPayload,
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentLength, fullPayload.size.toString()),
                        )
                    }
                }
            var lastBytes = 0L
            var lastTotal: Long? = null

            KtorCatalogFileDownloader(HttpClient(engine), UnconfinedTestDispatcher(testScheduler))
                .download("https://example.com/004.mp3", destination) { bytes, total ->
                    lastBytes = bytes
                    lastTotal = total
                }

            assertEquals(listOf("bytes=20-", null), seenRanges)
            assertTrue(destination.readBytes().contentEquals(fullPayload))
            assertEquals(fullPayload.size.toLong(), lastBytes)
            assertEquals(fullPayload.size.toLong(), lastTotal)
        }

    private companion object {
        const val CLIENT_REQUEST_TIMEOUT_MS = 200L
        const val CHUNK_BYTES = 1024
    }
}
