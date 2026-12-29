package com.nexo.domain.model

/**
 * Where a bookmark, highlight or note sits in a book, typed per position kind.
 *
 * [encode] produces the exact string stored in `cfiLocation` / `cfiRange` (Room, Supabase,
 * Drive backups) and [decode] reads one back; both are byte-stable, so the stored values
 * never change. A new position kind is one subclass here, and the compiler then demands it
 * in [encode] and in every exhaustive `when` over this type.
 */
sealed interface ReadingPosition {
    /** A fixed page, stored as `pdfpage:N` with a **0-based** [pageIndex]. */
    data class PdfPage(
        val pageIndex: Int,
    ) : ReadingPosition

    /** A fixed comic page, stored as `cbzpage:N` with a **0-based** [pageIndex]. */
    data class CbzPage(
        val pageIndex: Int,
    ) : ReadingPosition

    /** An EPUB CFI, stored verbatim (`epubcfi(...)`). */
    data class EpubCfi(
        val cfi: String,
    ) : ReadingPosition {
        companion object {
            /** The chapter-level CFI `epubcfi(/6/N)` for a **0-based** chapter index (N is 1-based). */
            fun ofChapter(chapterIndex: Int): EpubCfi = EpubCfi("$EPUB_CFI_PREFIX/6/${chapterIndex + 1})")
        }
    }

    /** A Readium resource, stored as `readium:<href>`; the precise spot lives in `locatorJson`. */
    data class ReadiumHref(
        val href: String,
    ) : ReadingPosition

    /** An audiobook spot, stored as `audio:<trackIndex>:<positionMs>` with both values non-negative. */
    data class AudioPosition(
        val trackIndex: Int,
        val positionMs: Long,
    ) : ReadingPosition

    fun encode(): String =
        when (this) {
            is PdfPage -> "$PDF_PAGE_PREFIX$pageIndex"
            is CbzPage -> "$CBZ_PAGE_PREFIX$pageIndex"
            is EpubCfi -> cfi
            is ReadiumHref -> "$READIUM_PREFIX$href"
            is AudioPosition -> "$AUDIO_PREFIX$trackIndex:$positionMs"
        }

    companion object {
        private const val PDF_PAGE_PREFIX = "pdfpage:"
        private const val CBZ_PAGE_PREFIX = "cbzpage:"
        private const val EPUB_CFI_PREFIX = "epubcfi("
        private const val READIUM_PREFIX = "readium:"
        private const val AUDIO_PREFIX = "audio:"
        private val AUDIO_POSITION_RE = Regex("^audio:([0-9]+):([0-9]+)$")

        /** `null` for an unknown prefix, malformed audio, or a page marker whose page is not a valid integer. */
        fun decode(stored: String): ReadingPosition? =
            when {
                stored.startsWith(PDF_PAGE_PREFIX) -> stored.removePrefix(PDF_PAGE_PREFIX).toIntOrNull()?.let(::PdfPage)
                stored.startsWith(CBZ_PAGE_PREFIX) ->
                    stored
                        .removePrefix(CBZ_PAGE_PREFIX)
                        .toIntOrNull()
                        ?.takeIf { it >= 0 }
                        ?.let(::CbzPage)
                stored.startsWith(EPUB_CFI_PREFIX) -> EpubCfi(stored)
                stored.startsWith(READIUM_PREFIX) -> ReadiumHref(stored.removePrefix(READIUM_PREFIX))
                stored.startsWith(AUDIO_PREFIX) -> decodeAudioPosition(stored)
                else -> null
            }

        private fun decodeAudioPosition(stored: String): AudioPosition? {
            val match = AUDIO_POSITION_RE.matchEntire(stored) ?: return null
            val trackIndex = match.groupValues[1].toIntOrNull() ?: return null
            val positionMs = match.groupValues[2].toLongOrNull() ?: return null
            return AudioPosition(trackIndex, positionMs)
        }
    }
}
