package com.nexo.data.remote.addons

import com.nexo.data.remote.addons.protocol.AddonClient
import com.nexo.data.remote.addons.protocol.AddonDescriptorV3
import com.nexo.data.remote.addons.protocol.AddonFailure
import com.nexo.data.remote.addons.protocol.AddonMetaItem
import com.nexo.data.remote.addons.protocol.AddonProtocolConstants
import com.nexo.data.remote.addons.protocol.AddonResourceRouter
import com.nexo.data.remote.addons.protocol.AddonRouteRequest
import com.nexo.data.remote.addons.protocol.BookStream
import com.nexo.data.remote.addons.protocol.CatalogRequest
import com.nexo.data.remote.addons.protocol.FailureReason
import com.nexo.data.remote.addons.protocol.IdRequest
import com.nexo.data.remote.addons.protocol.MagnetUriBuilder
import com.nexo.data.remote.addons.protocol.StreamAccessType
import com.nexo.data.remote.addons.protocol.StreamDelivery
import com.nexo.data.remote.addons.protocol.StreamFormat
import com.nexo.data.remote.addons.protocol.StreamSource
import com.nexo.data.remote.addons.protocol.TorrentStream
import com.nexo.data.remote.catalog.CatalogProvider
import com.nexo.data.remote.catalog.CatalogSourceInfo
import com.nexo.data.remote.catalog.CatalogSourceKind
import com.nexo.data.remote.catalog.MAX_PAGE_SIZE
import com.nexo.data.remote.catalog.PagedResult
import com.nexo.data.remote.catalog.addonSource
import com.nexo.data.remote.catalog.resolveDownloadUrl
import com.nexo.domain.access.AccessGroup
import com.nexo.domain.access.AccessOption
import com.nexo.domain.access.LegalAccess
import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.discover.matchesLanguage
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.catalogError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * U4 external-open link title (localized copy, if any, belongs to U5).
 */
private const val TITLE_OPEN_EXTERNAL = "Open"

private const val TITLE_FORMAT_EPUB = "EPUB"
private const val TITLE_FORMAT_PDF = "PDF"
private const val TITLE_MAGNET_BADGE = "Magnet"

/**
 * One [CatalogProvider] for every installed addon: the port stays
 * `search` / `getDetails` / `resolveAccess`, and the v3 router decides who
 * answers (`AddonResourceRouter.selectAddons`), so no screen or ViewModel ever
 * learns about `metas`, `streams` or `types`.
 *
 * Sources are `addon:<addonId>`, one per enabled addon in install order, and
 * every page item keeps its protocol id (`gutenberg:1342`, or the addon's own
 * id for a `legacy-v2` row) so `meta` and `stream` can route on it later.
 *
 * Isolation: one addon failing — timeout, non-2xx, malformed payload, an
 * unbuildable request URL — never fails the aggregate, and a disabled or
 * uninstalled addon contributes nothing at all.
 */
class AddonCatalogProvider(
    addons: List<InstalledAddonRow>,
    private val client: AddonClient,
    private val consent: AddonConsentStore = InMemoryAddonConsentStore(),
    /**
     * Local lookup by `books.source_item_id`. Omitted ⇒ nothing is owned, which
     * is the only safe default: an unknown item must never hide a download.
     */
    private val isOwned: suspend (sourceItemId: String) -> Boolean = { false },
    /** Local-only health recorder for actual addon request outcomes. */
    private val health: AddonHealthRecorder? = null,
) : CatalogProvider {
    private val descriptors: List<AddonDescriptorV3> =
        addons
            .filter { it.enabled }
            .map { row -> AddonDescriptorV3(row.id, row.url, row.addedAt, row.enabled, row.manifest, row.position) }

    override fun listSources(): List<CatalogSourceInfo> =
        descriptors.map { addon ->
            CatalogSourceInfo(
                sourceId = addonSource(addon.id),
                name = addon.manifest.name,
                kind = CatalogSourceKind.ADDON,
            )
        }

    /** Namespaced ids are not source-prefixed: the composite delegates here. */
    override fun servesNamespacedIds(): Boolean = true

    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult = search(query, page, language = null, sort = DiscoverSortOrder.RELEVANCE)

    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        if (page < 1) throw catalogError(CatalogErrorCode.INVALID_PAGE, "page must be >= 1, got $page")
        return fanOut(catalogCandidates(), query, page, language)
    }

    /**
     * Per-source search: the source chip filter. An unknown or disabled source
     * fails closed with an empty page and zero I/O.
     */
    override suspend fun searchSource(
        sourceId: String,
        query: String,
        page: Int,
    ): PagedResult = searchSource(sourceId, query, page, language = null, sort = DiscoverSortOrder.RELEVANCE)

    override suspend fun searchSource(
        sourceId: String,
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        if (page < 1) throw catalogError(CatalogErrorCode.INVALID_PAGE, "page must be >= 1, got $page")
        val target = catalogCandidates().filter { addonSource(it.id) == sourceId }
        if (target.isEmpty()) return PagedResult(emptyList(), null, 0)
        return fanOut(target, query, page, language)
    }

    /**
     * Detail for one namespaced id, through the `meta` resource. `meta` carries
     * no consent requirement: it is a read-only description, and the addon
     * already answered `catalog` for it. Only a NON_NULL answer is returned —
     * an addon that cannot describe the id is skipped, never an error.
     */
    override suspend fun getDetails(id: String): CatalogBook {
        val candidates = candidates("meta", id)
        if (candidates.isEmpty()) throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
        for (addon in candidates) {
            val result =
                try {
                    client.getMeta(listOf(addon), IdRequest(id = id))
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    recordOutcome(addon.id, failed = true, code = AddonHealthCodes.REQUEST_ERROR)
                    continue
                }
            recordFanoutOutcome(addon.id, result.failures.firstOrNull { it.addonId == addon.id }?.reason, result.skipped)
            val item = result.items.firstOrNull() ?: continue
            return toCatalogBook(item)
        }
        throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
    }

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String = resolveDownloadUrl(formats, preferEpub)

    /**
     * Reading access through the `stream` resource.
     *
     * - No addon declares `stream` for this id ⇒ empty resolution, zero I/O.
     * - Consent is checked BEFORE any transport call and only here: `stream` is
     *   the one resource that can point at an arbitrary third-party file. When
     *   no candidate holds a grant the resolve returns an empty [LegalAccess]
     *   with zero I/O (the same outcome the v2 adapter produced); an unconsented
     *   addon is skipped while a consented one still answers.
     * - Every answering addon contributes, in the product order the client
     *   already applied (access type, format, install time, id). One addon
     *   failing is a dropped contribution while another one still answers.
     * - Opening the options is an explicit user action, so the request is forced
     *   through an open circuit. With nothing to offer and an addon that failed
     *   or was not asked, the resolve throws: an empty access means that every
     *   consented addon answered and had nothing.
     * - `AddonDeliveryGuard.assertDeliverableStream` classifies both direct and
     *   torrent streams; accepted [TorrentStream] deliveries are surfaced as
     *   external magnet options (`isTorrent = true`) rebuilt via
     *   [MagnetUriBuilder] so users can hand them off to a torrent app or copy
     *   the magnet link.
     * - Every direct `url` stream from a consented addon is downloadable in-app
     *   regardless of its declared `accessType`; `externalUrl` and torrent
     *   streams stay external. The first downloadable stream becomes
     *   [LegalAccess.downloadUrl].
     * - An owned book keeps its options but is never downloaded again.
     */
    suspend fun resolveAccess(book: CatalogBook): LegalAccess {
        val candidates = candidates("stream", book.id)
        if (candidates.isEmpty()) return emptyAccess(book.id)
        val consented = candidates.filter { consent.hasConsent(it.id) }
        if (consented.isEmpty()) return emptyAccess(book.id)

        val result =
            try {
                client.getStreams(consented, IdRequest(id = book.id, force = true))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (err: Exception) {
                for (addon in consented) recordOutcome(addon.id, failed = true, code = AddonHealthCodes.REQUEST_ERROR)
                throw catalogError(CatalogErrorCode.UPSTREAM_ERROR, "stream request failed", err)
            }
        for (addon in consented) {
            recordFanoutOutcome(addon.id, result.failures.firstOrNull { it.addonId == addon.id }?.reason, result.skipped)
        }

        val deliveries = uniqueDeliveries(result.items)
        val owned = ownedByLocalCatalog(book.id)
        val options = mutableListOf<AccessOption>()
        var hasUnavailableTorrents = false
        for (delivery in deliveries) {
            when (delivery) {
                is BookStream -> options += toAccessOption(delivery, owned)
                is TorrentStream -> {
                    val option = toTorrentAccessOption(delivery, book.title, owned)
                    if (option != null) {
                        options += option
                    } else {
                        hasUnavailableTorrents = true
                    }
                }
            }
        }
        if (options.isEmpty()) {
            if (!hasUnavailableTorrents && (result.failures.isNotEmpty() || result.skipped > 0)) {
                throw streamsUnavailable(result.failures, result.skipped)
            }
            return LegalAccess(
                bookId = book.id,
                canDownloadInApp = false,
                downloadUrl = null,
                options = emptyList(),
                hasUnavailableTorrentOptions = hasUnavailableTorrents,
            )
        }

        val downloadable =
            deliveries
                .filterIsInstance<BookStream>()
                .firstOrNull { it.source == StreamSource.DOWNLOAD }
        val canDownloadInApp = downloadable != null && !owned
        return LegalAccess(
            bookId = book.id,
            canDownloadInApp = canDownloadInApp,
            downloadUrl = if (canDownloadInApp) downloadable?.url else null,
            options = options,
            hasUnavailableTorrentOptions = hasUnavailableTorrents,
        )
    }

    private fun candidates(
        resource: String,
        id: String,
    ): List<AddonDescriptorV3> =
        AddonResourceRouter.selectAddons(
            descriptors,
            AddonRouteRequest(resource = resource, type = AddonProtocolConstants.TYPE_BOOK, id = id),
        )

    /** Enabled addons that declare `catalog` for books. */
    private fun catalogCandidates(): List<AddonDescriptorV3> =
        AddonResourceRouter
            .selectAddons(
                descriptors,
                AddonRouteRequest(resource = "catalog", type = AddonProtocolConstants.TYPE_BOOK),
            ).filter { addon -> addon.manifest.catalogs.isNotEmpty() }

    /**
     * One addon's every declared catalog, unioned in install order. `search` is
     * always sent; `skip` only past the first page, and the package drops any
     * argument the catalog did not declare.
     */
    private suspend fun fanOut(
        candidates: List<AddonDescriptorV3>,
        query: String,
        page: Int,
        language: String? = null,
    ): PagedResult {
        if (candidates.isEmpty()) return PagedResult(emptyList(), null, 0)
        val extra: Map<String, Any?> =
            if (page > 1) {
                mapOf("search" to query, "skip" to (page - 1) * MAX_PAGE_SIZE)
            } else {
                mapOf("search" to query)
            }

        val answers =
            coroutineScope {
                candidates
                    .flatMap { addon ->
                        addon.manifest.catalogs.map { catalog ->
                            async { searchOne(addon, catalog.id, extra) }
                        }
                    }.awaitAll()
            }

        val results = mutableListOf<CatalogBook>()
        val seenIds = HashSet<String>()
        var truncated = false
        for (answer in answers) {
            for (item in answer) {
                if (!seenIds.add(item.meta.id)) continue
                val book = toCatalogBook(item)
                if (!book.matchesLanguage(language)) continue
                if (results.size >= MAX_PAGE_SIZE) {
                    truncated = true
                    continue
                }
                results += book
            }
        }
        return PagedResult(
            results = results,
            nexoPage = if (truncated) page + 1 else null,
            totalCount = results.size,
        )
    }

    private suspend fun searchOne(
        addon: AddonDescriptorV3,
        catalogId: String,
        extra: Map<String, Any?>,
    ): List<AddonMetaItem> =
        try {
            val result = client.searchCatalog(listOf(addon), CatalogRequest(catalogId = catalogId, extra = extra))
            recordFanoutOutcome(addon.id, result.failures.firstOrNull { it.addonId == addon.id }?.reason, result.skipped)
            result.items
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // The fan-out's isolation guarantee has to survive an adapter throwing.
            recordOutcome(addon.id, failed = true, code = AddonHealthCodes.REQUEST_ERROR)
            emptyList()
        }

    private suspend fun recordFanoutOutcome(
        addonId: String,
        failure: FailureReason?,
        skipped: Int,
    ) {
        if (failure != null) {
            recordOutcome(addonId, failed = true, code = AddonHealthCodes.requestFailure(failure.name))
        } else if (skipped == 0) {
            recordOutcome(addonId, failed = false, code = "")
        }
    }

    private suspend fun recordOutcome(
        addonId: String,
        failed: Boolean,
        code: String,
    ) {
        val recorder = health ?: return
        try {
            if (failed) recorder.recordFailure(addonId, code) else recorder.recordSuccess(addonId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            // Health is observability; a write failure must never fail the search.
        }
    }

    /** First occurrence wins, so a duplicate link or infoHash keeps its better-ranked option. */
    private fun uniqueDeliveries(streams: List<StreamDelivery>): List<StreamDelivery> {
        val seenUrls = HashSet<String>()
        val seenInfoHashes = HashSet<String>()
        return streams.filter { stream ->
            when (stream) {
                is BookStream -> seenUrls.add(stream.url)
                is TorrentStream -> seenInfoHashes.add(stream.infoHash.lowercase())
            }
        }
    }

    /** `gutenberg:1342` stays intact: `meta` and `stream` route on this id. */
    private fun toCatalogBook(item: AddonMetaItem): CatalogBook =
        CatalogBook(
            id = item.meta.id,
            provider = addonSource(item.addonId),
            title = item.meta.name,
            authors = item.meta.authors,
            coverUrl = item.meta.poster?.takeIf { it.startsWith("https://") },
            languages = item.meta.languages,
            subjects = item.meta.subjects,
            downloadUrl = null,
            description = item.meta.description,
            isbn13 = item.meta.isbn13,
        )

    /**
     * One stream → one option. A loan behaves like a lending subscription:
     * there is deliberately no separate LEND group.
     *
     * The visible label is the stream's own `title` when present; otherwise a
     * direct download falls back to its format (`EPUB` / `PDF`) and an external
     * link to the generic open label. `downloadable` marks every direct `url`
     * stream (owned flags are applied separately so the row stays visible).
     */
    private fun toAccessOption(
        stream: BookStream,
        owned: Boolean,
    ): AccessOption =
        AccessOption(
            group = accessGroupFor(stream.accessType),
            title = streamTitle(stream),
            url = stream.url,
            opensInApp = false,
            owned = owned,
            downloadable = stream.source == StreamSource.DOWNLOAD,
        )

    private fun toTorrentAccessOption(
        stream: TorrentStream,
        fallbackTitle: String,
        owned: Boolean,
    ): AccessOption? {
        val magnetUri = MagnetUriBuilder.buildMagnetUri(stream, fallbackTitle = fallbackTitle) ?: return null
        val title = torrentTitle(stream)
        return AccessOption(
            group = accessGroupFor(stream.accessType),
            title = title,
            url = magnetUri,
            opensInApp = false,
            owned = owned,
            downloadable = false,
            isTorrent = true,
            subtitle = torrentSubtitle(stream, title),
        )
    }

    private fun accessGroupFor(accessType: StreamAccessType): AccessGroup =
        when (accessType) {
            StreamAccessType.PURCHASE -> AccessGroup.BUY
            StreamAccessType.BORROW -> AccessGroup.SUBSCRIBE
            else -> AccessGroup.FREE
        }

    private fun formatLabel(format: StreamFormat): String =
        when (format) {
            StreamFormat.EPUB -> TITLE_FORMAT_EPUB
            StreamFormat.PDF -> TITLE_FORMAT_PDF
        }

    /** Own title → direct-download format label → generic external label. */
    private fun streamTitle(stream: BookStream): String {
        val ownTitle = stream.title?.trim()?.takeIf { it.isNotEmpty() }
        if (ownTitle != null) return ownTitle
        if (stream.source != StreamSource.DOWNLOAD) return TITLE_OPEN_EXTERNAL
        return formatLabel(stream.format)
    }

    /** Torrent title → provider name → format label. */
    private fun torrentTitle(stream: TorrentStream): String =
        stream.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: stream.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: formatLabel(stream.format)

    /** Concise format + source metadata line for torrent options, avoiding duplicates with [title]. */
    private fun torrentSubtitle(
        stream: TorrentStream,
        title: String,
    ): String {
        val parts = mutableListOf<String>()
        val format = formatLabel(stream.format)
        if (!title.equals(format, ignoreCase = true)) {
            parts += format
        }
        val providerName = stream.name?.trim()?.takeIf { it.isNotEmpty() }
        if (providerName != null && !providerName.equals(title, ignoreCase = true)) {
            parts += providerName
        }
        parts += TITLE_MAGNET_BADGE
        return parts.joinToString(" · ")
    }

    /** Local catalog match on the provenance item id; a failed lookup owns nothing. */
    private suspend fun ownedByLocalCatalog(sourceItemId: String): Boolean =
        try {
            isOwned(sourceItemId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            false
        }

    private companion object {
        fun streamsUnavailable(
            failures: List<AddonFailure>,
            skipped: Int,
        ): CatalogException {
            val unreachable = failures.any { it.reason == FailureReason.NETWORK || it.reason == FailureReason.TIMEOUT }
            return catalogError(
                if (unreachable) CatalogErrorCode.NETWORK_ERROR else CatalogErrorCode.UPSTREAM_ERROR,
                "streams unavailable: ${failures.size} failed, $skipped skipped",
            )
        }

        fun emptyAccess(bookId: String): LegalAccess = LegalAccess(bookId, false, null, emptyList())
    }
}
