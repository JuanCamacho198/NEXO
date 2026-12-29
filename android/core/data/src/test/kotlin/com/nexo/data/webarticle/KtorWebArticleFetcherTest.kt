package com.nexo.data.webarticle

import com.nexo.domain.webarticle.WebArticleErrorCode
import com.nexo.domain.webarticle.WebArticleException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class KtorWebArticleFetcherTest {
    private val publicIp: InetAddress = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
    private val privateIp: InetAddress = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))

    private fun buildClient(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): HttpClient =
        HttpClient(MockEngine { request -> handler(request) }) {
            followRedirects = false
        }

    @Test
    fun `upgrades http to https and fetches valid html page`() =
        runTest {
            var requestedUrl: String? = null
            val client =
                buildClient { request ->
                    requestedUrl = request.url.toString()
                    respond(
                        content = "<html><body><article><p>Hello offline reader</p></article></body></html>",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/html; charset=utf-8"),
                    )
                }
            val fetcher = KtorWebArticleFetcher(client = client, resolveHost = { listOf(publicIp) })

            val page = fetcher.fetchHtml("http://example.com/article")

            assertEquals("https://example.com/article", requestedUrl)
            assertEquals("https://example.com/article", page.finalUrl)
            assertTrue(page.html.contains("Hello offline reader"))
        }

    @Test
    fun `blocks loopback, private, metadata, and ipv6 local addresses before any io`() =
        runTest {
            var networkCalls = 0
            val client =
                buildClient {
                    networkCalls++
                    respond("should not reach", HttpStatusCode.OK)
                }
            val fetcher = KtorWebArticleFetcher(client = client, resolveHost = { listOf(publicIp) })

            val blockedUrls =
                listOf(
                    "https://127.0.0.1/secret",
                    "http://localhost/admin",
                    "https://169.254.169.254/latest/meta-data/",
                    "https://192.168.1.10/router",
                    "https://10.0.0.5/internal",
                    "https://[::1]/loopback",
                )

            for (url in blockedUrls) {
                try {
                    fetcher.fetchHtml(url)
                    throw AssertionError("Expected BLOCKED_ADDRESS for $url")
                } catch (err: WebArticleException) {
                    assertEquals("Wrong error code for $url", WebArticleErrorCode.BLOCKED_ADDRESS, err.code)
                }
            }
            assertEquals(0, networkCalls)
        }

    @Test
    fun `blocks dns rebinding when hostname resolves to private ip`() =
        runTest {
            var networkCalls = 0
            val client =
                buildClient {
                    networkCalls++
                    respond("nope", HttpStatusCode.OK)
                }
            val fetcher = KtorWebArticleFetcher(client = client, resolveHost = { listOf(publicIp, privateIp) })

            try {
                fetcher.fetchHtml("https://rebind.example.com/post")
                throw AssertionError("Expected BLOCKED_ADDRESS")
            } catch (err: WebArticleException) {
                assertEquals(WebArticleErrorCode.BLOCKED_ADDRESS, err.code)
            }
            assertEquals(0, networkCalls)
        }

    @Test
    fun `follows manual https redirects up to 5 hops and rejects 6th redirect`() =
        runTest {
            val client =
                buildClient { request ->
                    val hop =
                        request.url.encodedPath
                            .removePrefix("/hop/")
                            .toIntOrNull() ?: 0
                    if (hop < 5) {
                        respond(
                            content = "",
                            status = HttpStatusCode.Found,
                            headers = headersOf(HttpHeaders.Location, "/hop/${hop + 1}"),
                        )
                    } else {
                        respond(
                            content = "<html><body><p>Arrived after 5 redirects</p></body></html>",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "text/html"),
                        )
                    }
                }
            val fetcher = KtorWebArticleFetcher(client = client, resolveHost = { listOf(publicIp) })

            val okPage = fetcher.fetchHtml("https://example.com/hop/0")
            assertEquals("https://example.com/hop/5", okPage.finalUrl)

            val infiniteClient =
                buildClient { request ->
                    val hop =
                        request.url.encodedPath
                            .removePrefix("/loop/")
                            .toIntOrNull() ?: 0
                    respond(
                        content = "",
                        status = HttpStatusCode.MovedPermanently,
                        headers = headersOf(HttpHeaders.Location, "/loop/${hop + 1}"),
                    )
                }
            val loopFetcher = KtorWebArticleFetcher(client = infiniteClient, resolveHost = { listOf(publicIp) })
            try {
                loopFetcher.fetchHtml("https://example.com/loop/0")
                throw AssertionError("Expected too many redirects error")
            } catch (err: WebArticleException) {
                assertEquals(WebArticleErrorCode.NETWORK, err.code)
            }
        }

    @Test
    fun `blocks redirect to private ip or http downgrade`() =
        runTest {
            val ssrfRedirectClient =
                buildClient {
                    respond(
                        content = "",
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, "https://169.254.169.254/latest/meta-data"),
                    )
                }
            val ssrfFetcher = KtorWebArticleFetcher(client = ssrfRedirectClient, resolveHost = { listOf(publicIp) })
            try {
                ssrfFetcher.fetchHtml("https://example.com/go")
                throw AssertionError("Expected BLOCKED_ADDRESS")
            } catch (err: WebArticleException) {
                assertEquals(WebArticleErrorCode.BLOCKED_ADDRESS, err.code)
            }

            val downgradeClient =
                buildClient {
                    respond(
                        content = "",
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, "http://insecure.example.com/page"),
                    )
                }
            val downgradeFetcher = KtorWebArticleFetcher(client = downgradeClient, resolveHost = { listOf(publicIp) })
            try {
                downgradeFetcher.fetchHtml("https://example.com/go")
                throw AssertionError("Expected INVALID_URL on downgrade redirect")
            } catch (err: WebArticleException) {
                assertEquals(WebArticleErrorCode.INVALID_URL, err.code)
            }
        }

    @Test
    fun `rejects non-html content type and oversized html body`() =
        runTest {
            val pdfClient =
                buildClient {
                    respond(
                        content = "%PDF-1.7",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/pdf"),
                    )
                }
            val pdfFetcher = KtorWebArticleFetcher(client = pdfClient, resolveHost = { listOf(publicIp) })
            try {
                pdfFetcher.fetchHtml("https://example.com/file.pdf")
                throw AssertionError("Expected NOT_HTML")
            } catch (err: WebArticleException) {
                assertEquals(WebArticleErrorCode.NOT_HTML, err.code)
            }

            val hugeClient =
                buildClient {
                    respond(
                        content = "a".repeat(2048),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/html"),
                    )
                }
            val cappedFetcher =
                KtorWebArticleFetcher(
                    client = hugeClient,
                    resolveHost = { listOf(publicIp) },
                    maxHtmlBytes = 1024,
                )
            try {
                cappedFetcher.fetchHtml("https://example.com/huge")
                throw AssertionError("Expected TOO_LARGE")
            } catch (err: WebArticleException) {
                assertEquals(WebArticleErrorCode.TOO_LARGE, err.code)
            }
        }

    @Test
    fun `fetches valid png image and returns null on ssrf or oversize image failure`() =
        runTest {
            val pngBytes =
                byteArrayOf(
                    0x89.toByte(),
                    0x50,
                    0x4E,
                    0x47,
                    0x0D,
                    0x0A,
                    0x1A,
                    0x0A,
                    0x00,
                    0x00,
                    0x00,
                    0x0D,
                )
            val client =
                buildClient { request ->
                    when (request.url.encodedPath) {
                        "/ok.png" ->
                            respond(
                                content = pngBytes,
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "image/png"),
                            )
                        "/huge.png" ->
                            respond(
                                content = ByteArray(4096) { 1 },
                                status = HttpStatusCode.OK,
                                headers = Headers.build { append(HttpHeaders.ContentType, "image/png") },
                            )
                        else -> respond("not found", HttpStatusCode.NotFound)
                    }
                }
            val fetcher = KtorWebArticleFetcher(client = client, resolveHost = { listOf(publicIp) })

            val ok = fetcher.fetchImage("https://cdn.example.com/ok.png", maxBytes = 1024)
            assertNotNull(ok)
            assertEquals("png", ok?.extension)
            assertEquals("image/png", ok?.mediaType)

            // Non-fatal null on oversize, 404, or SSRF blocked host.
            assertNull(fetcher.fetchImage("https://cdn.example.com/huge.png", maxBytes = 1024))
            assertNull(fetcher.fetchImage("https://cdn.example.com/missing.png", maxBytes = 1024))
            assertNull(fetcher.fetchImage("https://127.0.0.1/secret.png", maxBytes = 1024))
        }

    @Test
    fun `fetchArticleOrPdf accepts direct application pdf and octet-stream with PDF magic bytes`() =
        runTest {
            val pdfPayload = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n%%EOF".toByteArray(Charsets.US_ASCII)
            val client =
                buildClient { request ->
                    when (request.url.encodedPath) {
                        "/paper.pdf" ->
                            respond(
                                content = pdfPayload,
                                status = HttpStatusCode.OK,
                                headers =
                                    Headers.build {
                                        append(HttpHeaders.ContentType, "application/pdf")
                                        append(HttpHeaders.ContentDisposition, """inline; filename="research-paper.pdf"""")
                                    },
                            )
                        "/magic" ->
                            respond(
                                content = pdfPayload,
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "application/octet-stream"),
                            )
                        "/binary" ->
                            respond(
                                content = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "application/octet-stream"),
                            )
                        else ->
                            respond(
                                content = pdfPayload + ByteArray(2048) { 0x41 },
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "application/pdf"),
                            )
                    }
                }
            val fetcher =
                KtorWebArticleFetcher(
                    client = client,
                    resolveHost = { listOf(publicIp) },
                    maxPdfBytes = 1024,
                )

            val directPdf = fetcher.fetchArticleOrPdf("https://papers.example.com/paper.pdf")
            assertTrue(directPdf is FetchedWebResource.Pdf)
            val pdfRes = directPdf as FetchedWebResource.Pdf
            assertEquals("research-paper.pdf", pdfRes.suggestedFileName)
            assertTrue(pdfRes.bytes.contentEquals(pdfPayload))

            val magicPdf = fetcher.fetchArticleOrPdf("https://papers.example.com/magic")
            assertTrue(magicPdf is FetchedWebResource.Pdf)

            try {
                fetcher.fetchArticleOrPdf("https://papers.example.com/binary")
                throw AssertionError("Expected NOT_HTML for non-PDF octet-stream")
            } catch (err: WebArticleException) {
                assertEquals(WebArticleErrorCode.NOT_HTML, err.code)
            }

            try {
                fetcher.fetchArticleOrPdf("https://papers.example.com/oversized.pdf")
                throw AssertionError("Expected TOO_LARGE for oversized PDF")
            } catch (err: WebArticleException) {
                assertEquals(WebArticleErrorCode.TOO_LARGE, err.code)
            }
        }

    @Test
    fun `fetchFeed enforces 2 MiB cap and blocks private addresses`() =
        runTest {
            val client =
                buildClient { request ->
                    if (request.url.encodedPath == "/huge.xml") {
                        respond(
                            content = "<rss>" + "x".repeat(2048) + "</rss>",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/rss+xml"),
                        )
                    } else {
                        respond(
                            content = "<rss version=\"2.0\"><channel><title>Blog</title></channel></rss>",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/rss+xml"),
                        )
                    }
                }
            val fetcher =
                KtorWebArticleFetcher(
                    client = client,
                    resolveHost = { listOf(publicIp) },
                    maxFeedBytes = 512,
                )

            val ok = fetcher.fetchFeed("https://blog.example.com/feed.xml")
            assertTrue(ok.body.contains("<title>Blog</title>"))

            try {
                fetcher.fetchFeed("https://blog.example.com/huge.xml")
                throw AssertionError("Expected TOO_LARGE for oversized RSS feed")
            } catch (err: WebArticleException) {
                assertEquals(WebArticleErrorCode.TOO_LARGE, err.code)
            }

            try {
                fetcher.fetchFeed("https://127.0.0.1/feed.xml")
                throw AssertionError("Expected BLOCKED_ADDRESS for loopback RSS feed")
            } catch (err: WebArticleException) {
                assertEquals(WebArticleErrorCode.BLOCKED_ADDRESS, err.code)
            }
        }
}
