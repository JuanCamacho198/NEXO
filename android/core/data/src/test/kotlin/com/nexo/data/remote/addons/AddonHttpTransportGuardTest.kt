package com.nexo.data.remote.addons

import com.nexo.data.remote.catalog.ANDROID_USER_AGENT
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress

/** Offline SSRF guard tests for [KtorAddonHttpTransport] using MockEngine + injected resolver. */
class AddonHttpTransportGuardTest {
    private fun ipv4(
        a: Int,
        b: Int,
        c: Int,
        d: Int,
    ): InetAddress = InetAddress.getByAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))

    private fun publicIp(): InetAddress = ipv4(93, 184, 216, 34)

    private fun privateIp(): InetAddress = ipv4(10, 0, 0, 1)

    private fun metadataIpv6(): InetAddress {
        val bytes = ByteArray(16)
        bytes[0] = 0xfd.toByte()
        bytes[2] = 0x0e
        bytes[3] = 0xc2.toByte()
        bytes[14] = 0x02
        bytes[15] = 0x54
        return InetAddress.getByAddress(bytes)
    }

    private fun transport(
        engine: MockEngine,
        allowLocal: Boolean = false,
        resolver: suspend (String) -> List<InetAddress> = { throw AssertionError("unexpected DNS lookup: $it") },
    ): KtorAddonHttpTransport {
        val client = HttpClient(engine) { followRedirects = false }
        return KtorAddonHttpTransport(
            client = client,
            allowLocal = { allowLocal },
            resolveHost = resolver,
        )
    }

    private suspend fun assertFetchError(
        code: AddonFetchErrorCode,
        block: suspend () -> Unit,
    ) {
        try {
            block()
            fail("expected AddonFetchException $code")
        } catch (err: AddonFetchException) {
            assertEquals(code, err.code)
        }
    }

    @Test
    fun fetch_privateLiteralBlockedByDefault_surfacesBlockedAddress() =
        runTest {
            val engine = MockEngine { respond("{}", HttpStatusCode.OK) }
            val subject = transport(engine, allowLocal = false)

            assertFetchError(AddonFetchErrorCode.BLOCKED_ADDRESS) {
                subject.fetch("https://127.0.0.1/manifest.json")
            }
            assertEquals(0, engine.requestHistory.size)
        }

    @Test
    fun fetch_allowLocalTrue_loopbackLiteralReachesEngine() =
        runTest {
            val engine =
                MockEngine { request ->
                    respond(
                        "{}",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val subject = transport(engine, allowLocal = true)

            val resource = subject.fetch("https://127.0.0.1/manifest.json")

            assertEquals(200, resource.status)
            assertEquals("{}", resource.body.toString(Charsets.UTF_8))
            assertEquals(1, engine.requestHistory.size)
            val request = engine.requestHistory.single()
            assertEquals(ANDROID_USER_AGENT, request.headers[HttpHeaders.UserAgent])
            assertEquals("application/json", request.headers[HttpHeaders.Accept])
        }

    @Test
    fun fetch_allowLocalTrue_metadataAddressesRemainBlocked() =
        runTest {
            val engine = MockEngine { respond("{}", HttpStatusCode.OK) }
            val subject = transport(engine, allowLocal = true)

            for (
            url in
            listOf(
                "https://169.254.169.254/latest/meta-data",
                "https://[fd00:ec2::254]/latest/meta-data",
                "https://[::ffff:169.254.169.254]/latest/meta-data",
            )
            ) {
                assertFetchError(AddonFetchErrorCode.BLOCKED_ADDRESS) {
                    subject.fetch(url)
                }
            }
            assertEquals(0, engine.requestHistory.size)
        }

    @Test
    fun fetch_allowLocalTrue_resolvedMetadataAddressRemainsBlocked() =
        runTest {
            val engine = MockEngine { respond("{}", HttpStatusCode.OK) }
            val subject =
                transport(engine, allowLocal = true, resolver = { listOf(metadataIpv6()) })

            assertFetchError(AddonFetchErrorCode.BLOCKED_ADDRESS) {
                subject.fetch("https://metadata.example/latest/meta-data")
            }
            assertEquals(0, engine.requestHistory.size)
        }

    @Test
    fun fetch_hostnameWithMixedResolvedAddresses_blocked() =
        runTest {
            val engine = MockEngine { respond("{}", HttpStatusCode.OK) }
            val lookups = mutableListOf<String>()
            val subject =
                transport(
                    engine,
                    allowLocal = false,
                    resolver = { host ->
                        lookups += host
                        listOf(publicIp(), privateIp())
                    },
                )

            assertFetchError(AddonFetchErrorCode.BLOCKED_ADDRESS) {
                subject.fetch("https://cdn.example/addon.json")
            }
            assertEquals(listOf("cdn.example"), lookups)
            assertEquals(0, engine.requestHistory.size)
        }

    @Test
    fun fetch_hostnameWithOnlyPublicResolves_reachesEngine() =
        runTest {
            val engine =
                MockEngine {
                    respond(
                        "{}",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val subject =
                transport(
                    engine,
                    allowLocal = false,
                    resolver = { listOf(publicIp()) },
                )

            val resource = subject.fetch("https://cdn.example/addon.json")

            assertEquals(200, resource.status)
            assertEquals(1, engine.requestHistory.size)
        }

    @Test
    fun fetch_hostnameResolutionFailure_network() =
        runTest {
            val engine = MockEngine { respond("{}", HttpStatusCode.OK) }
            val subject =
                transport(
                    engine,
                    resolver = { throw IOException("dns failed") },
                )

            assertFetchError(AddonFetchErrorCode.NETWORK) {
                subject.fetch("https://cdn.example/addon.json")
            }
            assertEquals(0, engine.requestHistory.size)
        }

    @Test
    fun fetch_hostnameResolvingToEmptyList_blocked() =
        runTest {
            val engine = MockEngine { respond("{}", HttpStatusCode.OK) }
            val subject = transport(engine, resolver = { emptyList() })

            assertFetchError(AddonFetchErrorCode.BLOCKED_ADDRESS) {
                subject.fetch("https://cdn.example/addon.json")
            }
            assertEquals(0, engine.requestHistory.size)
        }

    @Test
    fun fetch_nonHttpsUrl_httpsRequiredBeforeIo() =
        runTest {
            val engine = MockEngine { respond("{}", HttpStatusCode.OK) }
            val lookups = mutableListOf<String>()
            val subject =
                transport(
                    engine,
                    resolver = { host ->
                        lookups += host
                        listOf(publicIp())
                    },
                )

            assertFetchError(AddonFetchErrorCode.HTTPS_REQUIRED) {
                subject.fetch("http://example.com/manifest.json")
            }
            assertEquals(emptyList<String>(), lookups)
            assertEquals(0, engine.requestHistory.size)
        }

    @Test
    fun fetch_malformedNumericLiteralHost_blockedWithoutDns() =
        runTest {
            val engine = MockEngine { respond("{}", HttpStatusCode.OK) }
            val subject = transport(engine)

            assertFetchError(AddonFetchErrorCode.BLOCKED_ADDRESS) {
                subject.fetch("https://300.1.1.1/manifest.json")
            }
            assertEquals(0, engine.requestHistory.size)
        }

    @Test
    fun fetch_redirectToPrivateLiteral_blocked() =
        runTest {
            val engine =
                MockEngine {
                    respond(
                        "",
                        HttpStatusCode.Found,
                        headersOf(HttpHeaders.Location, "https://127.0.0.1/secret"),
                    )
                }
            val subject = transport(engine, resolver = { listOf(publicIp()) })

            assertFetchError(AddonFetchErrorCode.BLOCKED_ADDRESS) {
                subject.fetch("https://public.example/a")
            }
            assertEquals(1, engine.requestHistory.size)
        }

    @Test
    fun fetch_redirectToHttpDowngrade_httpsRequired() =
        runTest {
            val engine =
                MockEngine {
                    respond(
                        "",
                        HttpStatusCode.Found,
                        headersOf(HttpHeaders.Location, "http://example.com/x"),
                    )
                }
            val lookups = mutableListOf<String>()
            val subject =
                transport(
                    engine,
                    resolver = { host ->
                        lookups += host
                        listOf(publicIp())
                    },
                )

            assertFetchError(AddonFetchErrorCode.HTTPS_REQUIRED) {
                subject.fetch("https://public.example/a")
            }
            assertEquals(1, engine.requestHistory.size)
            assertEquals(listOf("public.example"), lookups)
        }

    @Test
    fun fetch_relativeRedirectToPublicHost_followed() =
        runTest {
            val engine =
                MockEngine { request ->
                    when (request.url.encodedPath) {
                        "/dir/start" ->
                            respond(
                                "",
                                HttpStatusCode.Found,
                                headersOf(HttpHeaders.Location, "next.json"),
                            )
                        "/dir/next.json" ->
                            respond(
                                """{"ok":true}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            val subject = transport(engine, resolver = { listOf(publicIp()) })

            val resource = subject.fetch("https://public.example/dir/start")

            assertEquals(200, resource.status)
            assertEquals("""{"ok":true}""", resource.body.toString(Charsets.UTF_8))
            assertEquals(
                listOf("/dir/start", "/dir/next.json"),
                engine.requestHistory.map { it.url.encodedPath },
            )
        }

    @Test
    fun fetch_fiveRedirects_followedThenFinalResponse() =
        runTest {
            val engine =
                MockEngine { request ->
                    val path = request.url.encodedPath
                    if (path == "/5") {
                        respond("done", HttpStatusCode.OK)
                    } else {
                        val next = path.removePrefix("/").toInt() + 1
                        respond(
                            "",
                            HttpStatusCode.Found,
                            headersOf(HttpHeaders.Location, "/$next"),
                        )
                    }
                }
            val subject = transport(engine, resolver = { listOf(publicIp()) })

            val resource = subject.fetch("https://public.example/0")

            assertEquals(200, resource.status)
            assertEquals("done", resource.body.toString(Charsets.UTF_8))
            assertEquals(6, engine.requestHistory.size)
        }

    @Test
    fun fetch_moreThanFiveRedirects_network() =
        runTest {
            val engine =
                MockEngine {
                    respond(
                        "",
                        HttpStatusCode.Found,
                        headersOf(HttpHeaders.Location, "/next"),
                    )
                }
            val subject = transport(engine, resolver = { listOf(publicIp()) })

            assertFetchError(AddonFetchErrorCode.NETWORK) {
                subject.fetch("https://public.example/0")
            }
            assertEquals(6, engine.requestHistory.size)
        }

    @Test
    fun fetch_redirectWithoutLocation_network() =
        runTest {
            val engine = MockEngine { respond("", HttpStatusCode.Found) }
            val subject = transport(engine, resolver = { listOf(publicIp()) })

            assertFetchError(AddonFetchErrorCode.NETWORK) {
                subject.fetch("https://public.example/a")
            }
            assertEquals(1, engine.requestHistory.size)
        }

    @Test
    fun fetch_notFoundResponse_passesThrough() =
        runTest {
            val engine =
                MockEngine {
                    respond(
                        "missing",
                        HttpStatusCode.NotFound,
                        headersOf(HttpHeaders.ContentType, "text/plain"),
                    )
                }
            val subject = transport(engine, resolver = { listOf(publicIp()) })

            val resource = subject.fetch("https://public.example/missing")

            assertEquals(404, resource.status)
            assertEquals("text/plain", resource.contentType)
            assertEquals("missing", resource.body.toString(Charsets.UTF_8))
        }
}
