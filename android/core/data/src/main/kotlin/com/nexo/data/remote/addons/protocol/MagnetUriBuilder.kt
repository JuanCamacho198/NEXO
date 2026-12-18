package com.nexo.data.remote.addons.protocol

import java.net.URI
import java.net.URLEncoder

/**
 * Pure-Kotlin builder and validator for safe BitTorrent magnet URIs.
 *
 * Magnet links are always reconstructed from validated components (`infoHash`,
 * optional display name, and validated tracker URLs) — raw addon-supplied
 * magnet strings are never trusted or passed through.
 */
object MagnetUriBuilder {
    private const val MAGNET_PREFIX = "magnet:?xt=urn:btih:"
    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private const val MAX_TRACKERS = 32
    private const val MAX_TRACKER_URL_CHARS = 2048
    private const val MAX_DISPLAY_NAME_CHARS = 256

    private val INFO_HASH_HEX = Regex("^[0-9a-fA-F]{40}$")
    private val INFO_HASH_BASE32 = Regex("^[A-Za-z2-7]{32}$")
    private val ALLOWED_TRACKER_SCHEMES = setOf("udp", "http", "https")
    private val VALID_MAGNET_URI = Regex("^magnet:\\?xt=urn:btih:[0-9a-f]{40}(?:&[^\\s\\u0000-\\u001F\\u007F]*)?$")

    /**
     * Normalizes a BitTorrent v1 infoHash (40-char hex or 32-char unpadded
     * base32) to its canonical 40-char lowercase hex form, or returns `null`
     * when invalid.
     */
    fun normalizeInfoHash(raw: String?): String? {
        if (raw == null) return null
        if (INFO_HASH_HEX.matches(raw)) return raw.lowercase()
        if (!INFO_HASH_BASE32.matches(raw)) return null

        val upper = raw.uppercase()
        var buffer = 0
        var bitCount = 0
        val hex = StringBuilder(40)
        for (char in upper) {
            val index = BASE32_ALPHABET.indexOf(char)
            if (index < 0) return null
            buffer = (buffer shl 5) or index
            bitCount += 5
            while (bitCount >= 8) {
                bitCount -= 8
                val byte = (buffer ushr bitCount) and 0xff
                hex.append(byte.toString(16).padStart(2, '0'))
            }
            buffer = buffer and ((1 shl bitCount) - 1)
        }
        return if (bitCount == 0 && hex.length == 40) hex.toString() else null
    }

    /**
     * Returns `true` when [raw] is a syntactically valid tracker URL using an
     * allowed scheme (`udp`, `http`, or `https`) with a non-blank host and no
     * whitespace or control characters.
     */
    fun isAllowedTrackerUrl(raw: String?): Boolean {
        if (raw.isNullOrEmpty() || raw.length > MAX_TRACKER_URL_CHARS) return false
        if (raw.any { it <= ' ' || it == '\u007F' }) return false
        val uri =
            try {
                URI(raw)
            } catch (_: Exception) {
                return false
            }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme !in ALLOWED_TRACKER_SCHEMES) return false
        if (uri.host.isNullOrBlank()) return false
        if (uri.port != -1 && uri.port !in 1..65535) return false
        return true
    }

    /**
     * Builds a URL-encoded `magnet:?xt=urn:btih:<hash>[&dn=<name>][&tr=<tracker>...]`
     * URI from raw components. Fails closed (`null`) if [infoHash] is invalid,
     * [trackers] exceeds [MAX_TRACKERS], or any tracker uses an unsafe scheme
     * or malformed URL.
     */
    fun buildMagnetUri(
        infoHash: String,
        displayName: String? = null,
        trackers: List<String> = emptyList(),
    ): String? {
        val normalizedHash = normalizeInfoHash(infoHash) ?: return null
        if (trackers.size > MAX_TRACKERS) return null

        val uniqueTrackers = LinkedHashSet<String>(trackers.size)
        for (tracker in trackers) {
            if (!isAllowedTrackerUrl(tracker)) return null
            uniqueTrackers.add(tracker)
        }

        val builder = StringBuilder(MAGNET_PREFIX).append(normalizedHash)
        val cleanName = sanitizeDisplayName(displayName)
        if (cleanName != null) {
            builder.append("&dn=").append(percentEncode(cleanName))
        }
        for (tracker in uniqueTrackers) {
            builder.append("&tr=").append(percentEncode(tracker))
        }
        return builder.toString()
    }

    /**
     * Builds a validated magnet URI from an accepted [TorrentStream], falling
     * back to [fallbackTitle] when the stream carries neither `title` nor `name`.
     */
    fun buildMagnetUri(
        stream: TorrentStream,
        fallbackTitle: String? = null,
    ): String? {
        val displayName =
            stream.title?.trim()?.takeIf { it.isNotEmpty() }
                ?: stream.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: fallbackTitle
        return buildMagnetUri(
            infoHash = stream.infoHash,
            displayName = displayName,
            trackers = stream.sources,
        )
    }

    /** Returns `true` if [uri] matches a canonical magnet URI built by this class. */
    fun isValidMagnetUri(uri: String?): Boolean = uri != null && VALID_MAGNET_URI.matches(uri)

    private fun sanitizeDisplayName(raw: String?): String? {
        if (raw == null) return null
        val cleaned =
            raw
                .filter { it >= ' ' && it != '\u007F' }
                .trim()
        if (cleaned.isEmpty()) return null
        return if (cleaned.length > MAX_DISPLAY_NAME_CHARS) {
            cleaned.substring(0, MAX_DISPLAY_NAME_CHARS)
        } else {
            cleaned
        }
    }

    private fun percentEncode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
