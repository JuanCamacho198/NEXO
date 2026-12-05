package com.nexo.domain.model

/**
 * A book file format NEXO can open.
 *
 * [id] is the persisted/synced value (Room `format`, Supabase rows, metric tags)
 * and must never change. Parse raw strings with the companion functions at the
 * edges; a `null` result means the format is unsupported.
 */
enum class BookFormat(
    val id: String,
    val extension: String,
    val mimeType: String,
) {
    EPUB(id = "epub", extension = "epub", mimeType = "application/epub+zip"),
    PDF(id = "pdf", extension = "pdf", mimeType = "application/pdf"),
    ;

    companion object {
        fun fromId(id: String?): BookFormat? = entries.firstOrNull { it.id.equals(id, ignoreCase = true) }

        fun fromExtension(fileName: String?): BookFormat? {
            val extension = fileName?.substringAfterLast('.', missingDelimiterValue = "") ?: return null
            return entries.firstOrNull { it.extension.equals(extension, ignoreCase = true) }
        }

        fun fromMimeType(mimeType: String?): BookFormat? = entries.firstOrNull { it.mimeType.equals(mimeType, ignoreCase = true) }
    }
}
