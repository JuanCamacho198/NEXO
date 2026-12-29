package com.nexo.domain.model

/**
 * A book file format NEXO can open.
 *
 * [id] is the persisted/synced value (Room `format`, Supabase rows, metric tags)
 * and must never change. Parse raw strings with the companion functions at the
 * edges; a `null` result means the format is unsupported.
 *
 * UI that differs by format should read [capabilities] rather than compare
 * against a specific entry, so a new format only has to declare what it can do.
 */
enum class BookFormat(
    val id: String,
    val extension: String,
    val mimeType: String,
    val capabilities: BookFormatCapabilities,
) {
    EPUB(
        id = "epub",
        extension = "epub",
        mimeType = "application/epub+zip",
        capabilities =
            BookFormatCapabilities(
                layout = BookLayout.REFLOWABLE,
                pageCountIsExact = false,
                supportsTextSettings = true,
            ),
    ),
    PDF(
        id = "pdf",
        extension = "pdf",
        mimeType = "application/pdf",
        capabilities =
            BookFormatCapabilities(
                layout = BookLayout.FIXED,
                pageCountIsExact = true,
                supportsTextSettings = false,
            ),
    ),
    CBZ(
        id = "cbz",
        extension = "cbz",
        mimeType = "application/vnd.comicbook+zip",
        capabilities =
            BookFormatCapabilities(
                layout = BookLayout.FIXED,
                pageCountIsExact = true,
                supportsTextSettings = false,
            ),
    ),
    AUDIOBOOK(
        id = "audiobook",
        extension = "m4b",
        mimeType = "audio/mpeg",
        capabilities =
            BookFormatCapabilities(
                layout = BookLayout.AUDIO,
                pageCountIsExact = false,
                supportsTextSettings = false,
            ),
    ),
    ;

    companion object {
        /** How much of a file [fromHeader] needs: a PDF may carry junk before its marker. */
        const val HEADER_BYTES = 1024

        private const val ZIP_MARKER = "PK"
        private const val PDF_MARKER = "%PDF-"

        /** The real format of a file, from its first bytes. */
        fun fromHeader(header: ByteArray): BookFormat? {
            val text = String(header, 0, minOf(header.size, HEADER_BYTES), Charsets.ISO_8859_1)
            return when {
                text.startsWith(ZIP_MARKER) -> EPUB
                PDF_MARKER in text -> PDF
                else -> null
            }
        }

        fun fromId(id: String?): BookFormat? = entries.firstOrNull { it.id.equals(id, ignoreCase = true) }

        fun fromExtension(fileName: String?): BookFormat? {
            val extension = fileName?.substringAfterLast('.', missingDelimiterValue = "") ?: return null
            return entries.firstOrNull { it.extension.equals(extension, ignoreCase = true) }
        }

        fun fromMimeType(mimeType: String?): BookFormat? {
            if (mimeType == null) return null
            val normalized = mimeType.substringBefore(';').trim()
            if (normalized.equals("application/x-cbz", ignoreCase = true)) return CBZ
            return entries.firstOrNull { it.mimeType.equals(normalized, ignoreCase = true) }
        }
    }
}

/** How a format's content is laid out on screen. */
enum class BookLayout {
    /** Pages are fixed by the file (PDF, comics): one page is one search/position unit. */
    FIXED,

    /** Text reflows to the screen (EPUB): pages are a rendering artefact. */
    REFLOWABLE,

    /** Audio tracks (audiobooks): position is a track index and offset, not a page. */
    AUDIO,
}

/**
 * What a [BookFormat] supports, independent of the engine that renders it.
 *
 * @property pageCountIsExact the stored page count is the file's real count; otherwise
 *   it is an estimate and is shown with a `≈` prefix.
 * @property supportsTextSettings the reader can change font, size and spacing; otherwise
 *   it offers page-view settings (zoom, reading mode, brightness) instead.
 */
data class BookFormatCapabilities(
    val layout: BookLayout,
    val pageCountIsExact: Boolean,
    val supportsTextSettings: Boolean,
)
