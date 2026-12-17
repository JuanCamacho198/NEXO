package com.nexo.data.remote.addons

import com.nexo.data.remote.addons.protocol.AddonClient
import com.nexo.data.remote.addons.protocol.AddonDescriptorV3
import com.nexo.data.remote.addons.protocol.CatalogRequest
import com.nexo.data.remote.addons.protocol.FailureReason
import com.nexo.data.remote.addons.protocol.TtlCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class HintTransport(
    var body: String,
    var status: Int = 200,
) : AddonHttpTransport {
    var calls = 0
        private set
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun fetch(
        url: String,
        ifNoneMatch: String?,
    ): AddonResource {
        calls += 1
        gate?.await()
        return AddonResource(status, "application/json", body.toByteArray(Charsets.UTF_8))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class AddonClientCacheHintsTest {
    private val addonId = "aaa0000000000001"

    private fun descriptor(): AddonDescriptorV3 =
        AddonDescriptorV3(
            id = addonId,
            installUrl = "https://a.example/manifest.json",
            addedAt = 1L,
            enabled = true,
            manifest = v3Manifest(addonId, "A"),
            position = 0,
        )

    private fun catalogBody(
        name: String = "One",
        hints: String = "",
    ): String = """{"metas":[{"id":"gutenberg:1","type":"book","name":"$name"}]$hints}"""

    private suspend fun search(client: AddonClient) = client.searchCatalog(listOf(descriptor()), CatalogRequest(catalogId = "main", extra = mapOf("search" to "q")))

    @Test
    fun `cacheMaxAge overrides the default ttl and clamping applies`() =
        runTest {
            var now = 0L
            val transport = HintTransport(catalogBody(hints = ""","cacheMaxAge":30"""))
            val client =
                AddonClient(
                    AddonProtocolTransport(transport),
                    cache = TtlCache(now = { now }),
                    now = { now },
                    refreshScope = backgroundScope,
                )

            assertEquals(listOf("One"), search(client).items.map { it.meta.name })
            now = 20_000
            assertEquals(listOf("One"), search(client).items.map { it.meta.name })
            assertEquals(1, transport.calls)

            now = 31_000
            assertEquals(listOf("One"), search(client).items.map { it.meta.name })
            assertEquals(2, transport.calls)
        }

    @Test
    fun `cacheMaxAge zero bypasses the cache and stores nothing`() =
        runTest {
            var now = 0L
            val transport = HintTransport(catalogBody(hints = ""","cacheMaxAge":0"""))
            val client =
                AddonClient(
                    AddonProtocolTransport(transport),
                    cache = TtlCache(now = { now }),
                    now = { now },
                    refreshScope = backgroundScope,
                )

            search(client)
            search(client)

            assertEquals(2, transport.calls)
        }

    @Test
    fun `absent hints keep the default catalog ttl`() =
        runTest {
            var now = 0L
            val transport = HintTransport(catalogBody())
            val client =
                AddonClient(
                    AddonProtocolTransport(transport),
                    cache = TtlCache(now = { now }),
                    now = { now },
                    refreshScope = backgroundScope,
                )

            search(client)
            now = 299_000
            search(client)
            assertEquals(1, transport.calls)

            now = 300_001
            search(client)
            assertEquals(2, transport.calls)
        }

    @Test
    fun `staleRevalidate serves stale immediately and triggers one background refresh per key`() =
        runTest {
            var now = 0L
            val transport = HintTransport(catalogBody(hints = ""","cacheMaxAge":1,"staleRevalidate":10"""))
            val client =
                AddonClient(
                    AddonProtocolTransport(transport),
                    cache = TtlCache(now = { now }),
                    now = { now },
                    refreshScope = backgroundScope,
                )

            assertEquals(listOf("One"), search(client).items.map { it.meta.name })
            assertEquals(1, transport.calls)

            val gate = CompletableDeferred<Unit>()
            transport.body = catalogBody("Two", ""","cacheMaxAge":1,"staleRevalidate":10""")
            transport.gate = gate
            now = 2_000

            assertEquals(listOf("One"), search(client).items.map { it.meta.name })
            advanceUntilIdle()
            assertEquals(2, transport.calls)

            assertEquals(listOf("One"), search(client).items.map { it.meta.name })
            advanceUntilIdle()
            assertEquals(2, transport.calls)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("Two"), search(client).items.map { it.meta.name })
            assertEquals(2, transport.calls)
        }

    @Test
    fun `a failed background refresh keeps stale within the revalidate window and expires beyond it`() =
        runTest {
            var now = 0L
            val transport = HintTransport(catalogBody(hints = ""","cacheMaxAge":1,"staleRevalidate":10"""))
            val client =
                AddonClient(
                    AddonProtocolTransport(transport),
                    cache = TtlCache(now = { now }),
                    now = { now },
                    refreshScope = backgroundScope,
                )

            search(client)
            assertEquals(1, transport.calls)

            transport.status = 500
            now = 2_000
            assertEquals(listOf("One"), search(client).items.map { it.meta.name })
            advanceUntilIdle()
            assertEquals(2, transport.calls)

            now = 3_000
            assertEquals(listOf("One"), search(client).items.map { it.meta.name })
            advanceUntilIdle()
            assertEquals(3, transport.calls)

            now = 12_000
            val expired = search(client)
            assertTrue(expired.items.isEmpty())
            assertEquals(addonId, expired.failures.single().addonId)
            assertEquals(FailureReason.STATUS, expired.failures.single().reason)
            assertEquals(4, transport.calls)
        }
}
