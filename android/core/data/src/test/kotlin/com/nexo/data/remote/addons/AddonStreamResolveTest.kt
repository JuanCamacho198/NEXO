package com.nexo.data.remote.addons

import com.nexo.data.remote.addons.protocol.AddonClient
import com.nexo.data.remote.addons.protocol.CircuitBreaker
import com.nexo.data.remote.catalog.addonSource
import com.nexo.domain.access.AccessGroup
import com.nexo.domain.access.LegalAccess
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val STREAM_ADDON_A = "dddd000000000004"
private const val STREAM_ADDON_B = "eeee000000000005"

private fun streamManifest(id: String) =
    v3Manifest(
        id,
        "Streams $id",
        catalogs = "[]",
        resources = """[{"name":"stream","types":["book"],"idPrefixes":["gutenberg:","openlibrary:"]}]""",
    )

private fun book(
    id: String = "gutenberg:1342",
    provider: String = addonSource(STREAM_ADDON_A),
): CatalogBook =
    CatalogBook(
        id = id,
        provider = provider,
        title = "Pride and Prejudice",
        authors = listOf("Jane Austen"),
        coverUrl = null,
        languages = emptyList(),
        subjects = emptyList(),
        downloadUrl = null,
    )

private fun streamsEnvelope(vararg streams: String): String = """{"streams":[${streams.joinToString(",")}]}"""

class AddonStreamResolveTest {
    @Test
    fun `an unconsented resolve returns an empty LegalAccess and never touches the network`() =
        runTest {
            val transport = FanoutTransport()
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport)

            val access = provider.resolveAccess(book())

            assertEquals(LegalAccess("gutenberg:1342", false, null, emptyList()), access)
            assertTrue(transport.calls.isEmpty())
        }

    @Test
    fun `consent gates the stream resource only - catalog and meta answer without it`() =
        runTest {
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/catalog/book/main/search=dune.json" to
                            catalogEnvelope("gutenberg:1342" to "Pride and Prejudice"),
                        "https://$STREAM_ADDON_A.example/meta/book/gutenberg:1342.json" to
                            metaEnvelope("gutenberg:1342", "Pride and Prejudice"),
                    ),
                )
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A")), transport)

            assertEquals(1, provider.search("dune", 1).results.size)
            assertEquals("Pride and Prejudice", provider.getDetails("gutenberg:1342").title)
            assertEquals(2, transport.calls.size)
            assertEquals(LegalAccess("gutenberg:1342", false, null, emptyList()), provider.resolveAccess(book()))
            assertEquals(2, transport.calls.size)
        }

    @Test
    fun `only the consented addon is queried for streams`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_B) }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_B.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"name":"B","url":"https://cdn.example/b.epub","behaviorHints":{"accessType":"public-domain","format":"epub"}}""",
                            ),
                    ),
                )
            val provider =
                providerFor(
                    listOf(
                        addonRow(STREAM_ADDON_A, "A", addedAt = 1, manifest = streamManifest(STREAM_ADDON_A)),
                        addonRow(STREAM_ADDON_B, "B", addedAt = 2, manifest = streamManifest(STREAM_ADDON_B)),
                    ),
                    transport,
                    consent = consent,
                )

            val access = provider.resolveAccess(book())

            assertEquals(listOf("https://$STREAM_ADDON_B.example/stream/book/gutenberg:1342.json"), transport.calls)
            assertEquals(listOf("https://cdn.example/b.epub"), access.options.map { it.url })
            assertTrue(access.canDownloadInApp)
        }

    @Test
    fun `torrents are dropped and the deliverable stream is offered`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"name":"Torrent","infoHash":"abcdef","url":"https://cdn.example/a.epub"}""",
                                """{"name":"Magnet","sources":[{"type":"torrent","url":"magnet:?xt=urn:btih:abc"}]}""",
                                """{"name":"Needs consent to open","url":"https://cdn.example/book.epub","behaviorHints":{"accessType":"public-domain","format":"epub"}}""",
                            ),
                    ),
                )
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            val access = provider.resolveAccess(book())

            assertEquals(listOf("https://cdn.example/book.epub"), access.options.map { it.url })
            assertTrue(access.canDownloadInApp)
            assertEquals("https://cdn.example/book.epub", access.downloadUrl)
        }

    @Test
    fun `valid torrent options are surfaced as magnet links with metadata`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"name":"Torrent Books","title":"Pride and Prejudice EPUB","infoHash":"8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70","behaviorHints":{"format":"epub"},"sources":[{"url":"https://tracker.example.org/announce"}]}""",
                            ),
                    ),
                )
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            val access = provider.resolveAccess(book())

            val option = access.options.single()
            assertTrue(option.isTorrent)
            assertFalse(option.downloadable)
            assertFalse(option.opensInApp)
            assertEquals("Pride and Prejudice EPUB", option.title)
            assertEquals("EPUB · Torrent Books · Magnet", option.subtitle)
            assertEquals(
                "magnet:?xt=urn:btih:8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70&dn=Pride%20and%20Prejudice%20EPUB&tr=https%3A%2F%2Ftracker.example.org%2Fannounce",
                option.url,
            )
            assertFalse(access.canDownloadInApp)
            assertNull(access.downloadUrl)
            assertFalse(access.hasUnavailableTorrentOptions)
        }

    @Test
    fun `a valid torrent and a direct url option are both surfaced with direct download preserved`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"name":"Torrent","infoHash":"8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70","behaviorHints":{"format":"epub"}}""",
                                """{"name":"Web","url":"https://cdn.example/b.epub","behaviorHints":{"accessType":"public-domain","format":"epub"}}""",
                            ),
                    ),
                )
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            val access = provider.resolveAccess(book())

            assertEquals(2, access.options.size)
            assertEquals("https://cdn.example/b.epub", access.options[0].url)
            assertFalse(access.options[0].isTorrent)
            assertTrue(access.options[1].isTorrent)
            assertEquals(
                "magnet:?xt=urn:btih:8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70&dn=Torrent",
                access.options[1].url,
            )
            assertTrue(access.canDownloadInApp)
            assertEquals("https://cdn.example/b.epub", access.downloadUrl)
            assertFalse(access.hasUnavailableTorrentOptions)
        }

    @Test
    fun `duplicate torrent infoHashes are deduplicated keeping the first ranked entry`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"name":"First","title":"EPUB Edition","infoHash":"8F2A1C4B6D9E0F3A5C7B1D2E4F6A8C0B1D3E5F70","behaviorHints":{"accessType":"public-domain","format":"epub"}}""",
                                """{"name":"Duplicate","title":"Duplicate Edition","infoHash":"8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70","behaviorHints":{"accessType":"unknown","format":"epub"}}""",
                            ),
                    ),
                )
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            val access = provider.resolveAccess(book())

            assertEquals(1, access.options.size)
            assertEquals("EPUB Edition", access.options.single().title)
            assertTrue(access.options.single().isTorrent)
        }

    @Test
    fun `options follow the product order and a duplicate link is offered once`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"name":"Buy","externalUrl":"https://store.example/x","behaviorHints":{"accessType":"purchase"}}""",
                                """{"name":"Borrow","externalUrl":"https://lend.example/y","behaviorHints":{"accessType":"borrow","format":"pdf"}}""",
                                """{"name":"PD","url":"https://cdn.example/z.epub","behaviorHints":{"accessType":"public-domain","format":"epub"}}""",
                                """{"name":"PD again","url":"https://cdn.example/z.epub","behaviorHints":{"accessType":"public-domain","format":"epub"}}""",
                            ),
                    ),
                )
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            val access = provider.resolveAccess(book())

            assertEquals(
                listOf("https://cdn.example/z.epub", "https://lend.example/y", "https://store.example/x"),
                access.options.map { it.url },
            )
            assertEquals(listOf(AccessGroup.FREE, AccessGroup.SUBSCRIBE, AccessGroup.BUY), access.options.map { it.group })
            assertEquals(listOf("EPUB", "Open", "Open"), access.options.map { it.title })
            assertEquals(listOf(true, false, false), access.options.map { it.downloadable })
            assertFalse(access.options.any { it.opensInApp })
        }

    @Test
    fun `an item already on the shelf keeps its options and is never offered for download`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"name":"PD","url":"https://cdn.example/z.epub","behaviorHints":{"accessType":"public-domain","format":"epub"}}""",
                            ),
                    ),
                )
            val looked = mutableListOf<String>()
            val provider =
                providerFor(
                    listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))),
                    transport,
                    consent = consent,
                    isOwned = { id ->
                        looked += id
                        true
                    },
                )

            val access = provider.resolveAccess(book())

            assertEquals(listOf("gutenberg:1342"), looked)
            assertTrue(access.options.single().owned)
            assertTrue(access.options.single().downloadable)
            assertFalse(access.canDownloadInApp)
            assertNull(access.downloadUrl)
        }

    @Test
    fun `a direct url stream is downloadable regardless of its declared access type`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"title":"EPUB · 2.1 MB","url":"https://archive.org/download/x/x.epub","behaviorHints":{"accessType":"rented","format":"epub"}}""",
                            ),
                    ),
                )
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            val access = provider.resolveAccess(book())

            val option = access.options.single()
            assertTrue(option.downloadable)
            assertFalse(option.opensInApp)
            assertEquals("EPUB · 2.1 MB", option.title)
            assertTrue(access.canDownloadInApp)
            assertEquals("https://archive.org/download/x/x.epub", access.downloadUrl)
        }

    @Test
    fun `an external stream is not downloadable and falls back to the open label without a title`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"name":"Lender","externalUrl":"https://lend.example/y","behaviorHints":{"accessType":"borrow","format":"pdf"}}""",
                            ),
                    ),
                )
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            val access = provider.resolveAccess(book())

            val option = access.options.single()
            assertFalse(option.downloadable)
            assertEquals("Open", option.title)
            assertFalse(access.canDownloadInApp)
            assertNull(access.downloadUrl)
        }

    @Test
    fun `titleless download streams fall back to their format label in product order`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"url":"https://archive.org/download/x/y.pdf","behaviorHints":{"accessType":"unknown","format":"pdf"}}""",
                                """{"url":"https://archive.org/download/x/y.epub","behaviorHints":{"accessType":"unknown","format":"epub"}}""",
                            ),
                    ),
                )
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            val access = provider.resolveAccess(book())

            assertEquals(listOf("EPUB", "PDF"), access.options.map { it.title })
            assertEquals(
                listOf("https://archive.org/download/x/y.epub", "https://archive.org/download/x/y.pdf"),
                access.options.map { it.url },
            )
            assertEquals("https://archive.org/download/x/y.epub", access.downloadUrl)
            assertTrue(access.options.all { it.downloadable })
        }

    @Test
    fun `an id the addon does not prefix-match resolves to nothing with zero IO`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport = FanoutTransport()
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            val access = provider.resolveAccess(book(id = "isbn:9780141439518"))

            assertEquals(LegalAccess("isbn:9780141439518", false, null, emptyList()), access)
            assertTrue(transport.calls.isEmpty())
        }

    @Test
    fun `a failed stream fetch with nothing else to offer is an error, never an empty resolution`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val url = "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json"
            val transport = FanoutTransport(statuses = mapOf(url to 500))
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            val failure = runCatching { provider.resolveAccess(book()) }.exceptionOrNull()

            assertEquals(CatalogErrorCode.UPSTREAM_ERROR, (failure as CatalogException).code)
            assertEquals(listOf(url), transport.calls)
        }

    @Test
    fun `an addon that answers with no streams is still an empty resolution`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val transport =
                FanoutTransport(mapOf("https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to streamsEnvelope()))
            val provider = providerFor(listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))), transport, consent = consent)

            assertEquals(LegalAccess("gutenberg:1342", false, null, emptyList()), provider.resolveAccess(book()))
        }

    @Test
    fun `one failed addon does not hide the options of another`() =
        runTest {
            val consent =
                InMemoryAddonConsentStore().apply {
                    recordConsent(STREAM_ADDON_A)
                    recordConsent(STREAM_ADDON_B)
                }
            val transport =
                FanoutTransport(
                    answers =
                        mapOf(
                            "https://$STREAM_ADDON_B.example/stream/book/gutenberg:1342.json" to
                                streamsEnvelope("""{"name":"B","url":"https://cdn.example/b.epub","behaviorHints":{"format":"epub"}}"""),
                        ),
                    statuses = mapOf("https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to 500),
                )
            val provider =
                providerFor(
                    listOf(
                        addonRow(STREAM_ADDON_A, "A", addedAt = 1, manifest = streamManifest(STREAM_ADDON_A)),
                        addonRow(STREAM_ADDON_B, "B", addedAt = 2, manifest = streamManifest(STREAM_ADDON_B)),
                    ),
                    transport,
                    consent = consent,
                )

            assertEquals(listOf("https://cdn.example/b.epub"), provider.resolveAccess(book()).options.map { it.url })
        }

    @Test
    fun `opening the options asks the addon even while its circuit is open`() =
        runTest {
            val consent = InMemoryAddonConsentStore().apply { recordConsent(STREAM_ADDON_A) }
            val url = "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json"
            val transport =
                FanoutTransport(
                    mapOf(url to streamsEnvelope("""{"name":"A","url":"https://cdn.example/a.epub","behaviorHints":{"format":"epub"}}""")),
                )
            val breaker = CircuitBreaker()
            repeat(3) { breaker.recordFailure(STREAM_ADDON_A) }
            val provider =
                AddonCatalogProvider(
                    listOf(addonRow(STREAM_ADDON_A, "A", manifest = streamManifest(STREAM_ADDON_A))),
                    AddonClient(AddonProtocolTransport(transport), breaker = breaker),
                    consent,
                )

            // A search is not an explicit request to this addon: it stays skipped.
            provider.search("dune", 1)
            assertTrue(transport.calls.isEmpty())

            assertEquals(listOf("https://cdn.example/a.epub"), provider.resolveAccess(book()).options.map { it.url })
            assertEquals(listOf(url), transport.calls)
        }

    @Test
    fun `stream options follow addon priority position before install time`() =
        runTest {
            val consent =
                InMemoryAddonConsentStore().apply {
                    recordConsent(STREAM_ADDON_A)
                    recordConsent(STREAM_ADDON_B)
                }
            val transport =
                FanoutTransport(
                    mapOf(
                        "https://$STREAM_ADDON_A.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"name":"A","url":"https://cdn.example/a.epub","behaviorHints":{"accessType":"public-domain","format":"epub"}}""",
                            ),
                        "https://$STREAM_ADDON_B.example/stream/book/gutenberg:1342.json" to
                            streamsEnvelope(
                                """{"name":"B","url":"https://cdn.example/b.epub","behaviorHints":{"accessType":"public-domain","format":"epub"}}""",
                            ),
                    ),
                )
            val provider =
                providerFor(
                    listOf(
                        addonRow(STREAM_ADDON_A, "A", addedAt = 1, manifest = streamManifest(STREAM_ADDON_A)).copy(position = 1),
                        addonRow(STREAM_ADDON_B, "B", addedAt = 2, manifest = streamManifest(STREAM_ADDON_B)).copy(position = 0),
                    ),
                    transport,
                    consent = consent,
                )

            val access = provider.resolveAccess(book())

            assertEquals(
                listOf("https://cdn.example/b.epub", "https://cdn.example/a.epub"),
                access.options.map { it.url },
            )
        }
}
