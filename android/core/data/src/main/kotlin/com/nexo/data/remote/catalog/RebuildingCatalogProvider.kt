package com.nexo.data.remote.catalog

import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.model.CatalogBook

/**
 * Live-catalog seam: rebuilds the ordered composite from fresh registry rows
 * whenever it is invalidated (design A1/A4 wiring — install, enable/disable,
 * and uninstall immediately change the active source set). Mirrors desktop
 * `createRebuildingCatalogProvider`.
 */
class RebuildingCatalogProvider(
    private val build: suspend () -> CatalogProvider,
) {
    private var current: CatalogProvider? = null

    /** Current composite, rebuilding from registry rows after invalidate(). */
    suspend fun provider(): CatalogProvider {
        current?.let { return it }
        return build().also { current = it }
    }

    /** Latest built composite, or null before the first build. */
    fun peek(): CatalogProvider? = current

    /** Drop the cached composite; the next provider() rebuilds from fresh rows. */
    fun invalidate() {
        current = null
    }
}

/**
 * CatalogProvider adapter over [RebuildingCatalogProvider]: every call
 * resolves the current composite, so registry mutations are observed
 * immediately without any runBlocking at construction time.
 */
class LiveCatalogProvider(
    private val supplier: RebuildingCatalogProvider,
) : CatalogProvider {
    override suspend fun search(
        query: String,
        page: Int,
    ): PagedResult = supplier.provider().search(query, page)

    override suspend fun search(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult = supplier.provider().search(query, page, language, sort)

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
    ): PagedResult = supplier.provider().featured(sort, page)

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
    ): PagedResult = supplier.provider().featured(sort, page, language)

    /**
     * Reads the already-built composite. Before the first [RebuildingCatalogProvider.provider]
     * call there is nothing to probe, so this reports false; [featured] itself
     * still builds the composite on demand and resolves the real capability.
     */
    override fun supportsFeatured(): Boolean = supplier.peek()?.supportsFeatured() ?: false

    /** Topic rails resolve through the current composite, like every other door. */
    override suspend fun topic(
        term: String,
        page: Int,
    ): PagedResult = supplier.provider().topic(term, page)

    override suspend fun topic(
        term: String,
        page: Int,
        language: String?,
    ): PagedResult = supplier.provider().topic(term, page, language)

    override suspend fun topic(
        term: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult = supplier.provider().topic(term, page, language, sort)

    override fun supportsTopic(): Boolean = supplier.peek()?.supportsTopic() ?: false

    override suspend fun searchSource(
        sourceId: String,
        query: String,
        page: Int,
    ): PagedResult = supplier.provider().searchSource(sourceId, query, page)

    override suspend fun searchSource(
        sourceId: String,
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult = supplier.provider().searchSource(sourceId, query, page, language, sort)

    override suspend fun getDetails(id: String): CatalogBook = supplier.provider().getDetails(id)

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    override fun listSources(): List<CatalogSourceInfo> = supplier.peek()?.listSources() ?: emptyList()
}
