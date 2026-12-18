package com.nexo.domain.access

/**
 * U3 legal-access model: grouped access options for a catalog book.
 *
 * Only three groups exist by decision — there is intentionally no lending
 * branch. Built-in [AccessOption.url] values are `https` web links; the only
 * built-in in-app path is a public-domain download gated by
 * [LegalAccess.canDownloadInApp]. Addon stream options may carry the stream's
 * own display [AccessOption.title] and mark direct file streams through
 * [AccessOption.downloadable].
 */
enum class AccessGroup {
    FREE,
    BUY,
    SUBSCRIBE,
}

/**
 * One access option. [opensInApp] is true only for the gated public-domain
 * download from the built-in resolver; every other option opens externally
 * (addon stream options keep it false and use [downloadable] instead).
 *
 * [downloadable] is true when the option points at a direct in-app
 * downloadable file (an addon `url` stream); the built-in resolver leaves it
 * false and keeps its [LegalAccess.canDownloadInApp] contract.
 *
 * [isTorrent] is true when the option represents a validated BitTorrent stream
 * whose [url] is a reconstructed `magnet:` URI intended for external torrent
 * app handoff or clipboard copy.
 *
 * [subtitle] carries optional secondary metadata (such as format and source
 * name) displayed beneath [title].
 *
 * [owned] is true when the shelf already holds this item (a
 * `books.source_item_id` match): flagged, never hidden — the link stays, the
 * re-download does not.
 */
data class AccessOption(
    val group: AccessGroup,
    val title: String,
    val url: String,
    val opensInApp: Boolean = false,
    val owned: Boolean = false,
    val downloadable: Boolean = false,
    val isTorrent: Boolean = false,
    val subtitle: String? = null,
)

/**
 * Resolved access for [bookId]. [downloadUrl] is non-null only when
 * [canDownloadInApp] is true (public-domain `https` download).
 * [hasUnavailableTorrentOptions] flags accepted torrent deliveries that could
 * not be surfaced as actionable options on this device.
 */
data class LegalAccess(
    val bookId: String,
    val canDownloadInApp: Boolean,
    val downloadUrl: String?,
    val options: List<AccessOption>,
    val hasUnavailableTorrentOptions: Boolean = false,
)
