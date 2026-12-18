package com.nexo.data.remote.addons.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MagnetUriBuilderTest {
    private val validHexHash = "8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70"
    private val validHexHashUpper = "8F2A1C4B6D9E0F3A5C7B1D2E4F6A8C0B1D3E5F70"
    private val validBase32Hash = "AERUKZ4JVPG66AJDIVTYTK6N54ASGRLH"
    private val decodedBase32Hex = "0123456789abcdef0123456789abcdef01234567"

    @Test
    fun `builds magnet URI from valid 40-char hex infoHash with normalized lowercase`() {
        val uri = MagnetUriBuilder.buildMagnetUri(validHexHashUpper)

        assertEquals("magnet:?xt=urn:btih:$validHexHash", uri)
        assertTrue(MagnetUriBuilder.isValidMagnetUri(uri))
    }

    @Test
    fun `builds magnet URI from valid 32-char base32 infoHash in upper or lower case`() {
        assertEquals(
            "magnet:?xt=urn:btih:$decodedBase32Hex",
            MagnetUriBuilder.buildMagnetUri(validBase32Hash),
        )
        assertEquals(
            "magnet:?xt=urn:btih:$decodedBase32Hex",
            MagnetUriBuilder.buildMagnetUri(validBase32Hash.lowercase()),
        )
    }

    @Test
    fun `rejects invalid infoHashes`() {
        val invalid =
            listOf(
                "",
                "   ",
                "8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f7", // 39 chars
                "zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz", // non-hex
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", // v2 64-char
                "AERUKZ4JVPG66AJDIVTYTK6N54ASGRL=", // base32 padding
            )

        for (hash in invalid) {
            assertNull("expected rejection for '$hash'", MagnetUriBuilder.buildMagnetUri(hash))
        }
    }

    @Test
    fun `url-encodes display name and supports unicode and special characters`() {
        val uri =
            MagnetUriBuilder.buildMagnetUri(
                infoHash = validHexHash,
                displayName = "  Pride & Prejudice: Edicion Española (EPUB)  ",
            )

        assertEquals(
            "magnet:?xt=urn:btih:$validHexHash&dn=Pride%20%26%20Prejudice%3A%20Edicion%20Espa%C3%B1ola%20%28EPUB%29",
            uri,
        )
        assertTrue(MagnetUriBuilder.isValidMagnetUri(uri))
    }

    @Test
    fun `omits dn parameter when display name is null or blank`() {
        assertEquals("magnet:?xt=urn:btih:$validHexHash", MagnetUriBuilder.buildMagnetUri(validHexHash, displayName = null))
        assertEquals("magnet:?xt=urn:btih:$validHexHash", MagnetUriBuilder.buildMagnetUri(validHexHash, displayName = "   \n\t "))
    }

    @Test
    fun `accepts udp, http, and https trackers, encodes them, and deduplicates`() {
        val trackers =
            listOf(
                "udp://tracker.opentrackr.org:1337/announce",
                "https://tracker.example.org/announce?pass=1&key=2",
                "http://mirror.example.org:8080/announce",
                "udp://tracker.opentrackr.org:1337/announce",
            )

        val uri =
            MagnetUriBuilder.buildMagnetUri(
                infoHash = validHexHash,
                displayName = "Dune",
                trackers = trackers,
            )

        assertEquals(
            "magnet:?xt=urn:btih:$validHexHash" +
                "&dn=Dune" +
                "&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce" +
                "&tr=https%3A%2F%2Ftracker.example.org%2Fannounce%3Fpass%3D1%26key%3D2" +
                "&tr=http%3A%2F%2Fmirror.example.org%3A8080%2Fannounce",
            uri,
        )
        assertTrue(MagnetUriBuilder.isValidMagnetUri(uri))
    }

    @Test
    fun `rejects unsafe tracker schemes and malformed tracker URLs`() {
        val unsafeTrackers =
            listOf(
                "magnet:?xt=urn:btih:$validHexHash",
                "javascript:alert(1)",
                "file:///etc/passwd",
                "ftp://mirror.example.org/announce",
                "data:text/plain,hello",
                "ws://tracker.example.org/announce",
                "udp://",
                "https:///announce",
                "udp://tracker.example.org:1337/announce\nX-Injected: 1",
                "https://tracker.example.org/bad path",
                "",
            )

        for (tracker in unsafeTrackers) {
            assertFalse("expected disallowed tracker '$tracker'", MagnetUriBuilder.isAllowedTrackerUrl(tracker))
            assertNull(
                "expected null magnet URI for unsafe tracker '$tracker'",
                MagnetUriBuilder.buildMagnetUri(validHexHash, trackers = listOf(tracker)),
            )
        }
    }

    @Test
    fun `rejects more than 32 trackers`() {
        val tooMany = (0..32).map { "https://tracker$it.example.org/announce" }
        assertNull(MagnetUriBuilder.buildMagnetUri(validHexHash, trackers = tooMany))
    }

    @Test
    fun `builds magnet URI from TorrentStream preferring title then name then fallback`() {
        val withTitle =
            TorrentStream(
                infoHash = validHexHashUpper,
                accessType = StreamAccessType.PUBLIC_DOMAIN,
                format = StreamFormat.EPUB,
                sources = listOf("udp://tracker.opentrackr.org:1337/announce"),
                name = "Torrent Books",
                title = "Pride and Prejudice",
            )
        assertEquals(
            "magnet:?xt=urn:btih:$validHexHash&dn=Pride%20and%20Prejudice&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce",
            MagnetUriBuilder.buildMagnetUri(withTitle, fallbackTitle = "Fallback"),
        )

        val nameOnly = withTitle.copy(title = null, sources = emptyList())
        assertEquals(
            "magnet:?xt=urn:btih:$validHexHash&dn=Torrent%20Books",
            MagnetUriBuilder.buildMagnetUri(nameOnly, fallbackTitle = "Fallback"),
        )

        val fallbackOnly = nameOnly.copy(name = null)
        assertEquals(
            "magnet:?xt=urn:btih:$validHexHash&dn=Fallback",
            MagnetUriBuilder.buildMagnetUri(fallbackOnly, fallbackTitle = "Fallback"),
        )
    }

    @Test
    fun `isValidMagnetUri rejects raw or malformed strings`() {
        assertFalse(MagnetUriBuilder.isValidMagnetUri(null))
        assertFalse(MagnetUriBuilder.isValidMagnetUri(""))
        assertFalse(MagnetUriBuilder.isValidMagnetUri("https://example.org/book.epub"))
        assertFalse(MagnetUriBuilder.isValidMagnetUri("magnet:?xt=urn:btih:short"))
        assertFalse(MagnetUriBuilder.isValidMagnetUri("magnet:?xt=urn:btih:$validHexHash with space"))
    }
}
