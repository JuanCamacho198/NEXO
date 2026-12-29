package com.nexo.data.cbz

/**
 * Reading-direction flag declared in `ComicInfo.xml` (`<Manga>` element).
 */
enum class MangaMode {
    UNKNOWN,
    NO,
    YES,
    YES_AND_RIGHT_TO_LEFT,
}

/**
 * Parsed metadata from a ComicRack `ComicInfo.xml` sidecar embedded inside a `.cbz` archive.
 */
data class ComicInfo(
    val title: String? = null,
    val series: String? = null,
    val number: String? = null,
    val writer: String? = null,
    val penciller: String? = null,
    val summary: String? = null,
    val publisher: String? = null,
    val languageIso: String? = null,
    val year: Int? = null,
    val genre: String? = null,
    val pageCount: Int? = null,
    val manga: MangaMode = MangaMode.UNKNOWN,
) {
    /** True when the comic explicitly declares Manga / Right-to-Left reading order. */
    val isManga: Boolean
        get() = manga == MangaMode.YES || manga == MangaMode.YES_AND_RIGHT_TO_LEFT

    /** Best display title derived from `Series`, `Number`, and `Title`. */
    val displayTitle: String?
        get() =
            when {
                !series.isNullOrBlank() && !number.isNullOrBlank() -> {
                    val cleanSeries = series.trim()
                    val cleanNumber = number.trim()
                    val cleanTitle = title?.trim()
                    if (cleanTitle.isNullOrBlank() || cleanTitle.equals(cleanSeries, ignoreCase = true)) {
                        "$cleanSeries #$cleanNumber"
                    } else {
                        "$cleanSeries #$cleanNumber — $cleanTitle"
                    }
                }
                !title.isNullOrBlank() -> title.trim()
                !series.isNullOrBlank() -> series.trim()
                else -> null
            }

    /** Combined author attribution from `Writer` and `Penciller` without duplicates. */
    val displayAuthor: String?
        get() =
            listOfNotNull(
                writer?.trim()?.takeIf { it.isNotEmpty() },
                penciller?.trim()?.takeIf { it.isNotEmpty() },
            ).distinct()
                .joinToString(", ")
                .takeIf { it.isNotEmpty() }
}
