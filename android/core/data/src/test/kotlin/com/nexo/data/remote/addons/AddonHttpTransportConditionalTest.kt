package com.nexo.data.remote.addons

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Offline conditional-request tests for [KtorAddonHttpTransport] using MockEngine. */
class AddonHttpTransportConditionalTest {
    private fun transport(engine: MockEngine): KtorAddonHttpTransport =
        KtorAddonHttpTransport(
            client = HttpClient(engine) { followRedirects = false },
            allowLocal = { true },
        )

    @Test
    fun `fetch with ifNoneMatch sends If-None-Match and exposes response etag`() =
        runTest {
            val engine =
                MockEngine { request ->
                    assertEquals("\"etag-1\"", request.headers[HttpHeaders.IfNoneMatch])
                    respond(
                        "{}",
                        HttpStatusCode.OK,
                        headersOf(
                            HttpHeaders.ContentType to listOf("application/json"),
                            HttpHeaders.ETag to listOf("\"etag-1\""),
                        ),
                    )
                }
            val resource = transport(engine).fetch("https://127.0.0.1/manifest.json", ifNoneMatch = "\"etag-1\"")

            assertEquals(200, resource.status)
            assertEquals("\"etag-1\"", resource.etag)
        }

    @Test
    fun `fetch without ifNoneMatch omits the header and expires absent etag as null`() =
        runTest {
            val engine =
                MockEngine { request ->
                    assertNull(request.headers[HttpHeaders.IfNoneMatch])
                    respond(
                        "{}",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val resource = transport(engine).fetch("https://127.0.0.1/manifest.json")

            assertEquals(200, resource.status)
            assertNull(resource.etag)
        }

    @Test
    fun `304 passes through as status 304 without error and exposes etag`() =
        runTest {
            val engine =
                MockEngine { request ->
                    assertEquals("\"etag-1\"", request.headers[HttpHeaders.IfNoneMatch])
                    respond(
                        "",
                        HttpStatusCode.NotModified,
                        headersOf(HttpHeaders.ETag, "\"etag-1\""),
                    )
                }
            val resource = transport(engine).fetch("https://127.0.0.1/manifest.json", ifNoneMatch = "\"etag-1\"")

            assertEquals(304, resource.status)
            assertEquals("\"etag-1\"", resource.etag)
            assertEquals(0, resource.body.size)
        }
}
