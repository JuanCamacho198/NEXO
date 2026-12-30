package com.nexo.domain.text

private const val DEFAULT_CLOUD_BOOK_FORMAT = "EPUB"

private const val FNV_OFFSET_BASIS = 0x811c9dc5u
private const val FNV_PRIME = 0x01000193u

private val TRAILING_UUID_SUFFIX =
    Regex(
        """\s*[-–—_]\s*[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$""",
        RegexOption.IGNORE_CASE,
    )

private val TRAILING_TORRENT_HASH_SUFFIX =
    Regex(
        """\s*[-–—_]\s*torrent[0-9a-f]{12,}$""",
        RegexOption.IGNORE_CASE,
    )

private val PREFERRED_FORMAT_ORDER =
    listOf(
        "EPUB",
        "PDF",
        "CBZ",
        "CBR",
        "MOBI",
        "AZW3",
        "FB2",
        "TXT",
        "HTML",
        "MD",
        "MP3",
        "M4B",
        "AUDIOBOOK",
    )

/**
 * Strips technical Drive/torrent suffixes (trailing UUIDs and torrent hashes)
 * from a cloud book title while leaving normal titles intact.
 */
fun sanitizeCloudBookTitle(rawTitle: String): String {
    val trimmed = rawTitle.trim()
    if (trimmed.isEmpty()) return trimmed
    var current = trimmed
    while (true) {
        val next =
            current
                .replace(TRAILING_UUID_SUFFIX, "")
                .replace(TRAILING_TORRENT_HASH_SUFFIX, "")
                .trim()
        if (next == current) break
        if (next.isEmpty()) return trimmed
        current = next
    }
    return current
}

/** Normalizes a cloud book format string to uppercase, defaulting blank values to `EPUB`. */
fun normalizeCloudBookFormat(rawFormat: String): String = rawFormat.trim().uppercase().ifEmpty { DEFAULT_CLOUD_BOOK_FORMAT }

/**
 * Returns the distinct normalized formats present in [rawFormats], ordered with
 * common reading formats first (`EPUB`, `PDF`, `CBZ`, …) followed alphabetically
 * by any additional formats.
 */
fun extractCloudBookFormats(rawFormats: Iterable<String>): List<String> =
    rawFormats
        .asSequence()
        .map(::normalizeCloudBookFormat)
        .distinct()
        .sortedWith(
            compareBy<String>(
                { format ->
                    val idx = PREFERRED_FORMAT_ORDER.indexOf(format)
                    if (idx >= 0) idx else PREFERRED_FORMAT_ORDER.size
                },
                { it },
            ),
        ).toList()

/**
 * Deterministically maps a book title to a warm cover palette index in
 * `0 until paletteCount` using 32-bit FNV-1a hashing.
 */
fun warmCoverPaletteIndex(
    title: String,
    paletteCount: Int,
): Int {
    require(paletteCount > 0) { "paletteCount must be positive" }
    val normalized = title.trim().lowercase()
    var hash = FNV_OFFSET_BASIS
    for (ch in normalized) {
        hash = hash xor ch.code.toUInt()
        hash *= FNV_PRIME
    }
    return (hash % paletteCount.toUInt()).toInt()
}
