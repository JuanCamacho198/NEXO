package com.nexo.data.epub

data class EpubMetadata(
    val title: String,
    val author: String?,
    val description: String? = null,
    val chapterCount: Int = 0,
    val estimatedPageCount: Int? = null,
    val coverImageBytes: ByteArray?,
    /** Language code (e.g. ISO 639-1) from `dc:language`; null when absent. */
    val language: String? = null,
    /** Publisher name from `dc:publisher`; null when absent. */
    val publisher: String? = null,
    /** Subject values from `dc:subject` (sanitized: commas stripped, trimmed, deduped). */
    val tags: List<String> = emptyList(),
    /** Publication date (ISO) from `dc:date`; null when absent. */
    val publishedDate: String? = null,
    /** Canonical 13-digit ISBN extracted from OPF identifiers or first-pages text scan. */
    val isbn13: String? = null,
    /** Series / collection name from EPUB 3 `belongs-to-collection` or Calibre `calibre:series`. */
    val series: String? = null,
    /** Series index / group-position (e.g. `"1"`, `"2.5"`), when declared. */
    val seriesIndex: String? = null,
    /**
     * True when the EPUB declares `<meta name="nexo:generated-cover" content="true"/>`,
     * meaning [coverImageBytes] is an auto-generated placeholder rather than an embedded cover.
     */
    val isGeneratedCover: Boolean = false,
)
