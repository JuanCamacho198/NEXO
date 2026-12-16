package com.nexo.data.remote.addons.protocol

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * The only decision point for a stream. Returns `null` — never throws — for:
 * an invalid torrent shape, `behaviorHints.bittorrent` on a direct stream, a
 * direct stream `sources` entry of type `torrent`, neither `url` nor
 * `externalUrl`, or a link that is not HTTP(S).
 *
 * A top-level `infoHash` or `magnet` routes to the strict torrent classifier
 * (never a fallback to `url`); `magnet` itself is rejected so raw magnet text
 * never reaches callers. Direct-file and external handling is unchanged.
 * Mirrors `assertDeliverableStream` in `packages/addon-protocol/src/payload.ts`.
 */
object AddonDeliveryGuard {
    private val HTTP_PROTOCOLS = setOf("http", "https")

    private val MAX_STRING_CHARS = AddonPayloadJson.MAX_STRING_CHARS
    private const val MAX_TORRENT_SOURCES = 32
    private const val MAX_FORMAT_HINT_CHARS = 64
    private const val MAX_FILE_MUST_INCLUDE_CHARS = 256
    private const val MAX_TORRENT_FILE_IDX = 10_000

    private val INFO_HASH_HEX = Regex("^[0-9a-fA-F]{40}$")
    private val INFO_HASH_BASE32 = Regex("^[A-Za-z2-7]{32}$")
    private val FORMAT_HINT = Regex("^[a-z0-9._|+-]+$")
    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    private val TORRENT_KEYS =
        setOf(
            "infoHash",
            "name",
            "title",
            "behaviorHints",
            "fileIdx",
            "fileMustInclude",
            "sources",
        )
    private val TORRENT_HINT_KEYS = setOf("format", "bingeGroup", "accessType")

    fun assertDeliverableStream(raw: Any?): StreamDelivery? {
        if (raw !is JSONObject) return null

        // A top-level infoHash/magnet routes to the strict torrent classifier, never a url fallback.
        if (raw.has("infoHash") || raw.has("magnet")) return classifyTorrentStream(raw)

        val rawHints = raw.opt("behaviorHints")
        val hints = if (rawHints is JSONObject) rawHints else null
        if (hints != null && hints.has("bittorrent")) return null

        // A source set can point at a magnet link without an `infoHash` field.
        val sources = raw.opt("sources")
        if (sources is JSONArray && hasTorrentSource(sources)) return null

        val url = AddonPayloadJson.readString(raw.opt("url"))
        val externalUrl = AddonPayloadJson.readString(raw.opt("externalUrl"))
        val source = if (url != null) StreamSource.DOWNLOAD else StreamSource.EXTERNAL
        val target = url ?: externalUrl ?: return null
        if (!isHttpUrl(target)) return null

        return BookStream(
            source = source,
            url = target,
            accessType = readAccessType(hints),
            format = readFormat(hints, target),
            name = AddonPayloadJson.readString(raw.opt("name")),
            title = AddonPayloadJson.readString(raw.opt("title")),
        )
    }

    /**
     * Strict TorrentStream classifier. Validates the full accepted shape and
     * rejects unknown keys, invalid `infoHash`, non-http(s) `sources[].url`, and
     * raw `magnet` strings (callers rebuild a magnet from the normalized
     * `infoHash`, never from addon-provided magnet text).
     */
    private fun classifyTorrentStream(raw: JSONObject): TorrentStream? {
        for (key in raw.keys()) {
            if (key !in TORRENT_KEYS) return null
        }
        if (!raw.has("infoHash")) return null

        val infoHash = normalizeInfoHash(raw.opt("infoHash")) ?: return null

        var hints: JSONObject? = null
        if (raw.has("behaviorHints")) {
            val value = raw.opt("behaviorHints")
            if (value !is JSONObject) return null
            hints = value
            for (key in value.keys()) {
                if (key !in TORRENT_HINT_KEYS) return null
            }
        }

        val name = readOptionalBoundedString(raw, "name", MAX_STRING_CHARS)
        if (!name.ok) return null
        val title = readOptionalBoundedString(raw, "title", MAX_STRING_CHARS)
        if (!title.ok) return null

        var formatHint: String? = null
        if (hints != null && hints.has("format")) {
            val rawHint = hints.opt("format")
            if (rawHint !is String) return null
            val normalized = rawHint.trim().lowercase()
            if (normalized.isEmpty() ||
                normalized.length > MAX_FORMAT_HINT_CHARS ||
                !FORMAT_HINT.matches(normalized)
            ) {
                return null
            }
            formatHint = normalized
        }

        var fileIdx: Int? = null
        if (raw.has("fileIdx")) {
            val value = raw.opt("fileIdx")
            if (!AddonPayloadJson.isInteger(value)) return null
            val number = (value as Number).toLong()
            if (number < 0L || number > MAX_TORRENT_FILE_IDX) return null
            fileIdx = number.toInt()
        }

        val fileMustInclude = readOptionalBoundedString(raw, "fileMustInclude", MAX_FILE_MUST_INCLUDE_CHARS)
        if (!fileMustInclude.ok) return null

        val sources = mutableListOf<String>()
        if (raw.has("sources")) {
            val value = raw.opt("sources")
            if (value !is JSONArray || value.length() > MAX_TORRENT_SOURCES) return null
            for (index in 0 until value.length()) {
                val entry = value.opt(index)
                if (entry !is JSONObject) return null
                if (entry.length() != 1 || !entry.has("url")) return null
                val url = entry.opt("url")
                if (url !is String ||
                    url.isEmpty() ||
                    url.length > MAX_STRING_CHARS ||
                    !isHttpUrl(url)
                ) {
                    return null
                }
                sources += url
            }
        }

        return TorrentStream(
            infoHash = infoHash,
            accessType = readAccessType(hints),
            format = readTorrentFormat(formatHint, fileMustInclude.value),
            sources = sources,
            formatHint = formatHint,
            fileIdx = fileIdx,
            fileMustInclude = fileMustInclude.value,
            name = name.value,
            title = title.value,
        )
    }

    private class OptionalString(
        val ok: Boolean,
        val value: String?,
    )

    private fun readOptionalBoundedString(
        raw: JSONObject,
        key: String,
        maxChars: Int,
    ): OptionalString {
        if (!raw.has(key)) return OptionalString(true, null)
        val value = raw.opt(key)
        if (value !is String || value.isEmpty() || value.length > maxChars) {
            return OptionalString(false, null)
        }
        return OptionalString(true, value)
    }

    /** Normalizes a v1 infoHash to 40-char lowercase hex; base32 becomes hex. */
    private fun normalizeInfoHash(value: Any?): String? {
        if (value !is String) return null
        if (INFO_HASH_HEX.matches(value)) return value.lowercase()
        if (!INFO_HASH_BASE32.matches(value)) return null

        val upper = value.uppercase()
        var buffer = 0
        var bitCount = 0
        val hex = StringBuilder()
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

    private fun formatFromHint(value: String?): StreamFormat? {
        if (value == null) return null
        val normalized = value.trim().lowercase()
        if (normalized == "pdf" || normalized.endsWith(".pdf")) return StreamFormat.PDF
        if (normalized == "epub" || normalized.endsWith(".epub")) return StreamFormat.EPUB
        return null
    }

    private fun readTorrentFormat(
        formatHint: String?,
        fileMustInclude: String?,
    ): StreamFormat = formatFromHint(formatHint) ?: formatFromHint(fileMustInclude) ?: StreamFormat.EPUB

    /** Torrent identity under a non-`infoHash` name. */
    private fun hasTorrentSource(sources: JSONArray): Boolean =
        (0 until sources.length()).any { index ->
            val entry = sources.opt(index)
            entry is JSONObject && (entry.opt("type") as? String)?.trim()?.lowercase() == "torrent"
        }

    /**
     * A payload may only be a link a browser can open. `magnet:` and `data:` are
     * torrent and script vectors, not books, so they never reach the option list.
     */
    private fun isHttpUrl(value: String): Boolean {
        val uri =
            try {
                URI(value)
            } catch (_: Exception) {
                return false
            }
        val scheme = uri.scheme ?: return false
        return HTTP_PROTOCOLS.contains(scheme.lowercase())
    }

    private fun readAccessType(hints: JSONObject?): StreamAccessType {
        val declared = hints?.opt("accessType")
        if (declared !is String) return StreamAccessType.UNKNOWN
        return StreamAccessType.entries.firstOrNull { it.wire == declared } ?: StreamAccessType.UNKNOWN
    }

    private fun readFormat(
        hints: JSONObject?,
        url: String,
    ): StreamFormat {
        val declared = hints?.opt("format")
        if (declared is String) {
            StreamFormat.entries.firstOrNull { it.wire == declared }?.let { return it }
        }
        return inferFormat(url)
    }

    /** Path extension, ignoring query and fragment. Any other extension is `epub`. */
    private fun inferFormat(url: String): StreamFormat {
        val path = url.substringBefore('?').substringBefore('#')
        return if (path.lowercase().endsWith(".pdf")) StreamFormat.PDF else StreamFormat.EPUB
    }
}
