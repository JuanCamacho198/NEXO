package com.nexo.data.update

import com.nexo.domain.update.UpdateDownloadError
import com.nexo.domain.update.UpdateDownloadState
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class ApkDownloadEngineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val payload = ByteArray(300_000) { (it % 251).toByte() }

    private fun engine(
        stallMillis: Long = 5_000L,
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) = ApkDownloadEngine(HttpClient(MockEngine(handler)), stallMillis)

    private fun request(
        expectedSize: Long = payload.size.toLong(),
        sha256: String = "",
    ) = ApkDownloadRequest("https://example.com/nexo.apk", File(tmp.root, "nexo.apk"), expectedSize, sha256)

    private fun MockRequestHandleScope.full(body: ByteArray = payload): HttpResponseData = respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, body.size.toString()))

    @Test
    fun streamsToDiskReportingProgressThenReady() =
        runBlocking {
            val states = engine { full() }.download(request()).toList()

            assertTrue(states.first() is UpdateDownloadState.Downloading)
            assertEquals(payload.size.toLong(), (states.first() as UpdateDownloadState.Downloading).totalBytes)
            assertEquals(UpdateDownloadState.Ready("nexo.apk"), states.last())
            assertTrue(payload.contentEquals(File(tmp.root, "nexo.apk").readBytes()))
            assertFalse(File(tmp.root, "nexo.apk.part").exists())
        }

    @Test
    fun followsRedirectToTheAssetHost() =
        runBlocking {
            val hosts = mutableListOf<String>()
            val states =
                engine { req ->
                    hosts += req.url.host
                    if (req.url.host == "example.com") {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://release-assets.example.net/a.apk"))
                    } else {
                        full()
                    }
                }.download(request()).toList()

            assertEquals(listOf("example.com", "release-assets.example.net"), hosts)
            assertEquals(UpdateDownloadState.Ready("nexo.apk"), states.last())
        }

    @Test
    fun resumesFromThePartialFileWithRange() =
        runBlocking {
            File(tmp.root, "nexo.apk.part").writeBytes(payload.copyOfRange(0, 1_000))
            var range: String? = null
            val states =
                engine { req ->
                    range = req.headers[HttpHeaders.Range]
                    val rest = payload.copyOfRange(1_000, payload.size)
                    respond(
                        rest,
                        HttpStatusCode.PartialContent,
                        headersOf(
                            HttpHeaders.ContentLength to listOf(rest.size.toString()),
                            HttpHeaders.ContentRange to listOf("bytes 1000-${payload.size - 1}/${payload.size}"),
                        ),
                    )
                }.download(request()).toList()

            assertEquals("bytes=1000-", range)
            assertEquals(UpdateDownloadState.Ready("nexo.apk"), states.last())
            assertTrue(payload.contentEquals(File(tmp.root, "nexo.apk").readBytes()))
        }

    @Test
    fun restartsWhenTheServerIgnoresRange() =
        runBlocking {
            File(tmp.root, "nexo.apk.part").writeBytes(ByteArray(1_000) { 9 })
            val states = engine { full() }.download(request()).toList()

            assertEquals(UpdateDownloadState.Ready("nexo.apk"), states.last())
            assertTrue(payload.contentEquals(File(tmp.root, "nexo.apk").readBytes()))
        }

    @Test
    fun stallThenRetryResumesWhereItStopped() =
        runBlocking {
            val hanging =
                engine(stallMillis = 100) {
                    val channel = ByteChannel()
                    channel.writeFully(payload, 0, 500)
                    channel.flush()
                    respond(channel, HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, payload.size.toString()))
                }
            val first = hanging.download(request()).toList()

            assertEquals(UpdateDownloadState.Stalled(500, payload.size.toLong()), first.last())
            assertEquals(500L, File(tmp.root, "nexo.apk.part").length())

            var range: String? = null
            val second =
                engine { req ->
                    range = req.headers[HttpHeaders.Range]
                    val rest = payload.copyOfRange(500, payload.size)
                    respond(
                        rest,
                        HttpStatusCode.PartialContent,
                        headersOf(
                            HttpHeaders.ContentLength to listOf(rest.size.toString()),
                            HttpHeaders.ContentRange to listOf("bytes 500-${payload.size - 1}/${payload.size}"),
                        ),
                    )
                }.download(request()).toList()

            assertEquals("bytes=500-", range)
            assertEquals(UpdateDownloadState.Ready("nexo.apk"), second.last())
            assertTrue(payload.contentEquals(File(tmp.root, "nexo.apk").readBytes()))
        }

    @Test
    fun sizeMismatchAgainstTheFeedIsCorrupt() =
        runBlocking {
            val states = engine { full(payload.copyOf(100)) }.download(request(expectedSize = payload.size.toLong())).toList()

            assertEquals(UpdateDownloadError.CORRUPT, (states.last() as UpdateDownloadState.Failed).error)
            assertFalse(File(tmp.root, "nexo.apk").exists())
            assertFalse(File(tmp.root, "nexo.apk.part").exists())
        }

    @Test
    fun shortBodyAgainstContentLengthIsNeverReady() =
        runBlocking {
            val states =
                engine {
                    respond(payload.copyOf(100), HttpStatusCode.OK, headersOf(HttpHeaders.ContentLength, payload.size.toString()))
                }.download(request(expectedSize = 0)).toList()

            assertTrue(states.last() is UpdateDownloadState.Failed)
            assertFalse(File(tmp.root, "nexo.apk").exists())
        }

    @Test
    fun checksumMismatchIsCorruptAndMatchIsReady() =
        runBlocking {
            val bad = engine { full() }.download(request(sha256 = "00".repeat(32))).toList()
            assertEquals(UpdateDownloadError.CORRUPT, (bad.last() as UpdateDownloadState.Failed).error)

            val sha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
            val good = engine { full() }.download(request(sha256 = sha)).toList()
            assertEquals(UpdateDownloadState.Ready("nexo.apk"), good.last())
        }

    @Test
    fun serverErrorIsReported() =
        runBlocking {
            val states = engine { respond("", HttpStatusCode.InternalServerError) }.download(request()).toList()

            assertEquals(UpdateDownloadError.SERVER, (states.last() as UpdateDownloadState.Failed).error)
        }

    @Test
    fun networkFailureIsOffline() =
        runBlocking {
            val states = engine { throw java.net.UnknownHostException("no network") }.download(request()).toList()

            assertEquals(UpdateDownloadError.OFFLINE, (states.last() as UpdateDownloadState.Failed).error)
        }
}
