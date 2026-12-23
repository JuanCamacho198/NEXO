package com.nexo.domain.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What kind of catalog item a [CatalogBook] describes. Serialized as lowercase. */
@Serializable
enum class CatalogMediaType {
    @SerialName("book")
    BOOK,

    @SerialName("audiobook")
    AUDIOBOOK,
}

/**
 * One audio track published by an audiobook catalog source. [index] is the
 * zero-based position in the book, [remoteUrl] is the upstream enclosure and
 * [byteSize] is its declared length; [durationMs] is parsed from the feed.
 */
@Serializable
data class CatalogAudioTrack(
    val index: Int,
    val title: String,
    val remoteUrl: String,
    val durationMs: Long,
    val byteSize: Long,
)

/**
 * One downloadable format exposed by a catalog source (e.g. Gutendex or
 * Standard Ebooks). [format] is a canonical lowercase key (`"epub"`, `"pdf"`,
 * `"html"`, `"txt"`, `"md"`), [url] is always an `https://` download URL,
 * [label] is the short uppercase display label (`"EPUB"`, `"PDF"`, …), and
 * [isRecommended] marks the preferred default (`"epub"`).
 */
@Serializable
data class CatalogDownloadOption(
    val format: String,
    val url: String,
    val label: String,
    val isRecommended: Boolean = false,
)

/**
 * A book as a catalog source describes it: identity, display fields and the
 * download hints a source published. Pure data — it carries no transport,
 * storage or Android dependency, so both the catalog data layer and the
 * presentation layer can consume it.
 *
 * Lives in `domain` because it crosses the repository boundary: the catalog
 * is queried and its results are handed to the UI, and the domain owns the
 * shape of what crosses that boundary.
 */
@Serializable
data class CatalogBook(
    val id: String,
    val provider: String,
    val title: String,
    val authors: List<String>,
    val coverUrl: String?,
    val languages: List<String>,
    val subjects: List<String>,
    val downloadUrl: String?,
    /**
     * Additive fields (defaulted) so payloads cached before they existed keep
     * decoding with `ignoreUnknownKeys = true` and call sites keep compiling.
     */
    val description: String? = null,
    val isPublicDomain: Boolean? = null,
    val formats: Map<String, String> = emptyMap(),
    val downloadOptions: List<CatalogDownloadOption> = emptyList(),
    /**
     * U3 identity fields (all additive + defaulted): ISBN pair split by length,
     * Open Library work key (`/works/OL…W`), first Internet Archive id, and the
     * Google Books volume id. Unknown stays null; old cached payloads keep
     * decoding via `ignoreUnknownKeys = true`. No Room migration.
     */
    val isbn13: String? = null,
    val isbn10: String? = null,
    val openLibraryWorkId: String? = null,
    val internetArchiveId: String? = null,
    val googleBooksId: String? = null,
    /**
     * Audiobook fields (all additive + defaulted): existing text-book payloads
     * keep decoding as [CatalogMediaType.BOOK] with no tracks.
     */
    val mediaType: CatalogMediaType = CatalogMediaType.BOOK,
    val durationSeconds: Int? = null,
    val narrators: List<String> = emptyList(),
    val chapterCount: Int? = null,
    val tracks: List<CatalogAudioTrack> = emptyList(),
)
