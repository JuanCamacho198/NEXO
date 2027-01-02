package com.nexo.data.remote.catalog

import com.nexo.debug.SentryMetrics
import com.nexo.domain.discover.DiscoverSortOrder
import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogErrorCode
import com.nexo.domain.model.CatalogException
import com.nexo.domain.model.catalogError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

/**
 * Ordered dynamic composite behind the port.
 * Providers are searched in construction order (built-ins first, curated,
 * then enabled addons in install order); results concat-merge in that order.
 * Built-in providers include [BUILTIN_INTERNET_ARCHIVE], wired by NetworkModule.
 * Page/details caching is per-source with v2 keys carrying the full source
 * string, and reads enforce the existence check (design A1): entries whose
 * source id is not in the active source set at read time are never served.
 * Search entry is direct (cache pre-read then executeSearch); the single
 * 250ms trailing debounce is owned by DiscoverViewModel (U2).
 * Mirrors desktop `CompositeCatalogProvider.ts`.
 */
class CompositeCatalogProvider(
    private val providers: List<CatalogProvider>,
    private val cache: DiscoverCacheStore? = null,
    private val nowEpochSecs: () -> Long = { System.currentTimeMillis() / 1000 },
    /**
     * Scope for stale-while-revalidate background refreshes. Tests pass the
     * `runTest` scope so the refresh is deterministic; production defaults to an
     * app-lifetime IO scope whose launches never block the caller's read.
     */
    private val refreshScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : CatalogProvider {
    private val cacheJson = Json { ignoreUnknownKeys = true }

    /** Cache keys (page, featured, or topic) with a background SWR refresh currently in flight. */
    private val backgroundRefreshes = ConcurrentHashMap.newKeySet<String>()

    /** Sources in provider order, deduped by sourceId (first occurrence wins). */
    override fun listSources(): List<CatalogSourceInfo> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<CatalogSourceInfo>()
        for (provider in searchableProviders()) {
            for (source in provider.listSources()) {
                if (seen.add(source.sourceId)) out.add(source)
            }
        }
        return out
    }

    /**
     * Direct entry point (U2): cache pre-read, then straight to executeSearch.
     * Fresh cache entries return immediately; page < 1 rejects before I/O.
     */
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
        readAllProviderPages(query, page, language, sort)?.let { return it }
        return executeSearch(query, page, language, sort)
    }

    private suspend fun executeSearch(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult =
        coroutineScope {
            // Re-check before fan-out: a concurrent caller may have filled the cache.
            readAllProviderPages(query, page, language, sort)?.let { return@coroutineScope it }
            val active = activeSourceIds()
            val searches =
                searchableProviders()
                    .filter { it.supportsSearch() }
                    .map { provider ->
                        async {
                            val startedMs = System.currentTimeMillis()
                            try {
                                val cached = readProviderPage(provider, query, page, language, sort, active)
                                val sourceId = singleSource(provider)?.sourceId ?: "unknown"
                                if (cached != null) {
                                    emitDiscoverSearch(cached, sourceId, startedMs, true)
                                    cached
                                } else {
                                    val result = provider.search(query, page, language, sort)
                                    cacheProviderPage(provider, query, page, language, sort, result, active)
                                    emitDiscoverSearch(result, sourceId, startedMs, false)
                                    result
                                }
                            } catch (err: Throwable) {
                                // Failure isolation (U1): one failing source fails closed to
                                // an empty page so it can never fail the whole fan-out.
                                // Cancellation still propagates to respect coroutine scope.
                                if (err is CancellationException) throw err
                                val code =
                                    (err as? CatalogException)?.code?.name
                                        ?: CatalogErrorCode.UPSTREAM_ERROR.name
                                val sourceId = singleSource(provider)?.sourceId ?: "unknown"
                                SentryMetrics.count(
                                    "discover_search_error",
                                    mapOf("provider" to sourceId, "code" to code),
                                )
                                PagedResult(emptyList(), null, 0)
                            }
                        }
                    }
            mergePaged(searches.map { it.await() }, page)
        }

    /**
     * Whole-composite cache pre-read: when every searchable provider has a
     * fresh page entry, the merged page returns without debounce or I/O.
     */
    private suspend fun readAllProviderPages(
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult? {
        val cache = cache ?: return null
        val active = activeSourceIds()
        val providers =
            searchableProviders()
                .filter { it.supportsSearch() }
                .filter { it.listSources().size == 1 }
        if (providers.isEmpty()) return null
        val pages = mutableListOf<PagedResult>()
        for (provider in providers) {
            val cached = readProviderPage(provider, query, page, language, sort, active) ?: return null
            pages.add(cached)
        }
        return mergePaged(pages, page)
    }

    /** Providers without sources (disabled) contribute nothing and are never called. */
    private fun searchableProviders(): List<CatalogProvider> = providers.filter { it.listSources().isNotEmpty() }

    private fun activeSourceIds(): Set<String> = searchableProviders().flatMap { it.listSources() }.map { it.sourceId }.toSet()

    /** Existence check (design A1): only sources active at read time may hit. */
    private suspend fun readProviderPage(
        provider: CatalogProvider,
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
        active: Set<String>,
    ): PagedResult? {
        val store = cache ?: return null
        val source = singleSource(provider) ?: return null
        if (source.sourceId !in active) return null
        val key = pageCacheKey(source.sourceId, query, page, language, sort)
        val hit = store.read(key, nowEpochSecs()) ?: return null
        val decoded = runCatching { cacheJson.decodeFromString(PagedResult.serializer(), hit.payload) }.getOrNull() ?: return null
        if (!hit.fresh && backgroundRefreshes.add(key)) {
            // Stale-while-revalidate: serve the resident page immediately and
            // refresh it behind the caller. The refresh is best-effort — a
            // failure (or empty page) leaves the served stale page untouched.
            refreshScope.launch {
                try {
                    val result = provider.search(query, page, language, sort)
                    cacheProviderPage(provider, query, page, language, sort, result, active)
                } catch (err: Throwable) {
                    if (err is CancellationException) throw err
                } finally {
                    backgroundRefreshes.remove(key)
                }
            }
        }
        return decoded
    }

    private suspend fun cacheProviderPage(
        provider: CatalogProvider,
        query: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
        result: PagedResult,
        active: Set<String>,
    ) {
        // Never-cache-empty: empty search results persist nothing and extend
        // no TTL, so a prior valid cached page keeps its existing TTL.
        if (result.results.isEmpty()) return
        val store = cache ?: return
        val source = singleSource(provider) ?: return
        if (source.sourceId !in active) return
        store.put(
            pageCacheKey(source.sourceId, query, page, language, sort),
            cacheJson.encodeToString(PagedResult.serializer(), result),
            nowEpochSecs(),
            PAGE_TTL_S,
        )
    }

    /**
     * Featured page cache read for a single-source provider under the `f:v3:`
     * namespace with stale-while-revalidate. Same existence check as
     * [readProviderPage]: sources that are not active at read time are never
     * served.
     */
    private suspend fun readProviderFeaturedPage(
        provider: CatalogProvider,
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
        active: Set<String>,
    ): PagedResult? {
        val store = cache ?: return null
        val source = singleSource(provider) ?: return null
        if (source.sourceId !in active) return null
        val key = featuredCacheKey(source.sourceId, sort, page, language)
        val hit = store.read(key, nowEpochSecs()) ?: return null
        val decoded = runCatching { cacheJson.decodeFromString(PagedResult.serializer(), hit.payload) }.getOrNull() ?: return null
        if (!hit.fresh && backgroundRefreshes.add(key)) {
            refreshScope.launch {
                try {
                    val result = provider.featured(sort, page, language)
                    cacheProviderFeaturedPage(provider, sort, page, language, result, active)
                } catch (err: Throwable) {
                    if (err is CancellationException) throw err
                } finally {
                    backgroundRefreshes.remove(key)
                }
            }
        }
        return decoded
    }

    private suspend fun cacheProviderFeaturedPage(
        provider: CatalogProvider,
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
        result: PagedResult,
        active: Set<String>,
    ) {
        // Never-cache-empty: empty rails persist nothing and extend no TTL,
        // so a prior valid cached page keeps its existing TTL.
        if (result.results.isEmpty()) return
        val store = cache ?: return
        val source = singleSource(provider) ?: return
        if (source.sourceId !in active) return
        store.put(
            featuredCacheKey(source.sourceId, sort, page, language),
            cacheJson.encodeToString(PagedResult.serializer(), result),
            nowEpochSecs(),
            FEATURED_TTL_S,
        )
    }

    /**
     * Ordered merge: left-fold the provider pages — earlier providers win fields,
     * later ones fill cover gaps and append unmatched books (the [Gutendex,
     * OpenLibrary] fold reproduces the legacy hardcoded-pair merge exactly).
     */

    /**
     * U3-2 search emission: latency distributionRaw + request/empty
     * counters per provider completion. NEVER emits user IDs, query
     * text, or book IDs; attribute set stays {provider, cached} /
     * {surface, provider}.
     */
    private fun emitDiscoverSearch(
        page: PagedResult,
        sourceId: String,
        startedMs: Long,
        cached: Boolean,
    ) {
        val elapsedMs = System.currentTimeMillis() - startedMs
        SentryMetrics.distributionRaw(
            "discover_search_latency",
            elapsedMs,
            mapOf("provider" to sourceId, "cached" to cached.toString()),
        )
        SentryMetrics.count(
            "discover_request_total",
            mapOf("surface" to "search", "provider" to sourceId),
        )
        if (page.results.isEmpty()) {
            SentryMetrics.count(
                "discover_empty_total",
                mapOf("surface" to "search", "provider" to sourceId),
            )
        }
    }

    /**
     * U3-2 rail emission: latency distributionRaw + request/empty
     * counters per provider completion. NEVER emits user IDs, query
     * text, or book IDs; attribute set stays {provider, cached} /
     * {surface, provider}.
     */
    private fun emitDiscoverRail(
        page: PagedResult,
        sourceId: String,
        startedMs: Long,
        cached: Boolean,
    ) {
        val elapsedMs = System.currentTimeMillis() - startedMs
        SentryMetrics.distributionRaw(
            "discover_search_latency",
            elapsedMs,
            mapOf("provider" to sourceId, "cached" to cached.toString()),
        )
        SentryMetrics.count(
            "discover_request_total",
            mapOf("surface" to "rail", "provider" to sourceId),
        )
        if (page.results.isEmpty()) {
            SentryMetrics.count(
                "discover_empty_total",
                mapOf("surface" to "rail", "provider" to sourceId),
            )
        }
    }

    private fun mergePaged(
        pages: List<PagedResult>,
        page: Int,
    ): PagedResult {
        if (pages.isEmpty()) return toPagedResult(emptyList(), page, 0)
        var results = pages.first().results
        var totalCount = pages.first().totalCount
        for (i in 1 until pages.size) {
            results = mergeResults(results, pages[i].results)
            totalCount = resolveTotalCount(totalCount, pages[i].totalCount)
        }
        return toPagedResult(results, page, totalCount)
    }

    /**
     * True when at least one active provider opts in, so the shell can decide
     * whether any featured work is possible at all.
     */
    override fun supportsFeatured(): Boolean = searchableProviders().any { it.supportsFeatured() }

    /**
     * Featured rails fan out with `async` over the providers that opt in via
     * [CatalogProvider.supportsFeatured], then merge with the same [mergePaged]
     * left-fold used by search. A provider that does not opt in is never called,
     * so its rail can only ever come back empty (fail-closed) and be hidden.
     */
    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
    ): PagedResult = featured(sort, page, language = null)

    override suspend fun featured(
        sort: CatalogFeaturedSort,
        page: Int,
        language: String?,
    ): PagedResult {
        if (page < 1) throw catalogError(CatalogErrorCode.INVALID_PAGE, "page must be >= 1, got $page")
        return coroutineScope {
            val active = activeSourceIds()
            val pages =
                searchableProviders()
                    .filter { it.supportsFeatured() }
                    .map { provider ->
                        async {
                            val startedMs = System.currentTimeMillis()
                            try {
                                val cached = readProviderFeaturedPage(provider, sort, page, language, active)
                                val sourceId = singleSource(provider)?.sourceId ?: "unknown"
                                if (cached != null) {
                                    emitDiscoverRail(cached, sourceId, startedMs, true)
                                    cached
                                } else {
                                    val result = provider.featured(sort, page, language)
                                    cacheProviderFeaturedPage(provider, sort, page, language, result, active)
                                    emitDiscoverRail(result, sourceId, startedMs, false)
                                    result
                                }
                            } catch (err: Throwable) {
                                if (err is CancellationException) throw err
                                currentCoroutineContext().ensureActive()
                                // U3-2 (U1-3 catch path): error counter is the ONLY
                                // addition authorized here; isolation stays untouched.
                                val code =
                                    (err as? CatalogException)?.code?.name
                                        ?: CatalogErrorCode.UPSTREAM_ERROR.name
                                val sourceId = singleSource(provider)?.sourceId ?: "unknown"
                                SentryMetrics.count(
                                    "discover_search_error",
                                    mapOf("provider" to sourceId, "code" to code),
                                )
                                PagedResult(emptyList(), null, 0)
                            }
                        }
                    }
            mergePaged(pages.map { it.await() }, page)
        }
    }

    /**
     * Per-source search: exact match over the active source set, routed to the
     * single provider that owns [sourceId]. An unknown or inactive source fails
     * closed with an empty page — never a crash, never a silent composite search.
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
        val owner =
            searchableProviders().firstOrNull { provider ->
                provider.listSources().any { it.sourceId == sourceId }
            } ?: return PagedResult(emptyList(), null, 0)
        val active = activeSourceIds()
        val cached = readProviderPage(owner, query, page, language, sort, active)
        if (cached != null) return cached
        val result = owner.search(query, page, language, sort)
        cacheProviderPage(owner, query, page, language, sort, result, active)
        return result
    }

    /**
     * Topic rails fan out over the providers that opt in via
     * [CatalogProvider.supportsTopic], exactly like [featured]. The pages are
     * cached under their own `t:` namespace: a topic page carries a different
     * upstream total than the same words passed to `search`, so the two must
     * never share a key.
     */
    override suspend fun topic(
        term: String,
        page: Int,
    ): PagedResult = topic(term, page, language = null, sort = DiscoverSortOrder.RELEVANCE)

    override suspend fun topic(
        term: String,
        page: Int,
        language: String?,
    ): PagedResult = topic(term, page, language = language, sort = DiscoverSortOrder.RELEVANCE)

    override suspend fun topic(
        term: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
    ): PagedResult {
        if (page < 1) throw catalogError(CatalogErrorCode.INVALID_PAGE, "page must be >= 1, got $page")
        return coroutineScope {
            val active = activeSourceIds()
            val pages =
                searchableProviders()
                    .filter { it.supportsTopic() }
                    .map { provider ->
                        async {
                            val startedMs = System.currentTimeMillis()
                            try {
                                val cached = readProviderTopicPage(provider, term, page, language, sort, active)
                                val sourceId = singleSource(provider)?.sourceId ?: "unknown"
                                if (cached != null) {
                                    emitDiscoverRail(cached, sourceId, startedMs, true)
                                    cached
                                } else {
                                    val result = provider.topic(term, page, language, sort)
                                    cacheProviderTopicPage(provider, term, page, language, sort, result, active)
                                    emitDiscoverRail(result, sourceId, startedMs, false)
                                    result
                                }
                            } catch (err: Throwable) {
                                if (err is CancellationException) throw err
                                currentCoroutineContext().ensureActive()
                                val code =
                                    (err as? CatalogException)?.code?.name
                                        ?: CatalogErrorCode.UPSTREAM_ERROR.name
                                val sourceId = singleSource(provider)?.sourceId ?: "unknown"
                                SentryMetrics.count(
                                    "discover_search_error",
                                    mapOf("provider" to sourceId, "code" to code),
                                )
                                PagedResult(emptyList(), null, 0)
                            }
                        }
                    }
            val merged = mergePaged(pages.map { it.await() }, page)
            if (merged.results.isNotEmpty()) return@coroutineScope merged
            fallbackTopicToInternetArchiveEbooks(term, page, language, sort, active) ?: merged
        }
    }

    /**
     * Fallback for genre (`topic`) rails when primary topic providers (Gutendex)
     * fail or return an empty page: delegates to [BUILTIN_INTERNET_ARCHIVE_EBOOKS]
     * via [searchSource] when that provider is registered in the active set.
     * Fails closed to `null` on error so U1 failure isolation stays intact.
     */
    private suspend fun fallbackTopicToInternetArchiveEbooks(
        term: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
        active: Set<String>,
    ): PagedResult? {
        if (BUILTIN_INTERNET_ARCHIVE_EBOOKS !in active) return null
        val startedMs = System.currentTimeMillis()
        return try {
            val fallback =
                searchSource(
                    sourceId = BUILTIN_INTERNET_ARCHIVE_EBOOKS,
                    query = term,
                    page = page,
                    language = language,
                    sort = sort,
                )
            emitDiscoverRail(fallback, BUILTIN_INTERNET_ARCHIVE_EBOOKS, startedMs, false)
            fallback.takeIf { it.results.isNotEmpty() }
        } catch (err: Throwable) {
            if (err is CancellationException) throw err
            currentCoroutineContext().ensureActive()
            val code =
                (err as? CatalogException)?.code?.name
                    ?: CatalogErrorCode.UPSTREAM_ERROR.name
            SentryMetrics.count(
                "discover_search_error",
                mapOf("provider" to BUILTIN_INTERNET_ARCHIVE_EBOOKS, "code" to code),
            )
            null
        }
    }

    override fun supportsTopic(): Boolean = searchableProviders().any { it.supportsTopic() }

    private suspend fun readProviderTopicPage(
        provider: CatalogProvider,
        term: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
        active: Set<String>,
    ): PagedResult? {
        val store = cache ?: return null
        val source = singleSource(provider) ?: return null
        if (source.sourceId !in active) return null
        val key = topicCacheKey(source.sourceId, term, page, language, sort)
        val hit = store.read(key, nowEpochSecs()) ?: return null
        val decoded = runCatching { cacheJson.decodeFromString(PagedResult.serializer(), hit.payload) }.getOrNull() ?: return null
        if (!hit.fresh && backgroundRefreshes.add(key)) {
            refreshScope.launch {
                try {
                    val result = provider.topic(term, page, language, sort)
                    cacheProviderTopicPage(provider, term, page, language, sort, result, active)
                } catch (err: Throwable) {
                    if (err is CancellationException) throw err
                } finally {
                    backgroundRefreshes.remove(key)
                }
            }
        }
        return decoded
    }

    private suspend fun cacheProviderTopicPage(
        provider: CatalogProvider,
        term: String,
        page: Int,
        language: String?,
        sort: DiscoverSortOrder,
        result: PagedResult,
        active: Set<String>,
    ) {
        // Never-cache-empty: empty rails persist nothing and extend no TTL.
        if (result.results.isEmpty()) return
        val store = cache ?: return
        val source = singleSource(provider) ?: return
        if (source.sourceId !in active) return
        store.put(
            topicCacheKey(source.sourceId, term, page, language, sort),
            cacheJson.encodeToString(PagedResult.serializer(), result),
            nowEpochSecs(),
            FEATURED_TTL_S,
        )
    }

    /**
     * Exact-prefix routing over the active source set: `gutendex:`/`openlibrary:`
     * book ids hit the built-ins, `addon:<addonId>:<bookId>` the owning addon.
     * Namespaced addon ids (`gutenberg:1342`) have no owning source prefix, so
     * they fall through to the provider that answers them itself (the v3
     * fan-out, through `meta`). Unroutable ids reject NOT_FOUND without any I/O.
     */
    override suspend fun getDetails(id: String): CatalogBook {
        val route = routeDetails(id)
        if (route == null) {
            val namespaced =
                namespacedIdProvider()
                    ?: throw catalogError(CatalogErrorCode.NOT_FOUND, "unknown catalog id $id")
            return namespaced.getDetails(id)
        }
        val active = activeSourceIds()
        if (cache != null && route.source.sourceId in active) {
            val hit = cache.get(detailCacheKey(route.source.sourceId, id), nowEpochSecs())
            if (hit != null) return cacheJson.decodeFromString(CatalogBook.serializer(), hit)
        }
        val book = route.provider.getDetails(id)
        if (cache != null && route.source.sourceId in active) {
            cache.put(
                detailCacheKey(route.source.sourceId, id),
                cacheJson.encodeToString(CatalogBook.serializer(), book),
                nowEpochSecs(),
                DETAIL_TTL_S,
            )
        }
        return book
    }

    /**
     * The provider that answers ids no source prefix owns (`gutenberg:1342`).
     * Scanned across every registered provider, not only the ones with sources:
     * the fan-out's roster is an installed-addon snapshot, and it answers
     * NOT_FOUND (zero I/O) when no addon can describe the id.
     */
    private fun namespacedIdProvider(): CatalogProvider? = providers.firstOrNull { it.servesNamespacedIds() }

    private fun routeDetails(id: String): RoutedDetails? {
        var best: RoutedDetails? = null
        var bestPrefix = ""
        for (provider in searchableProviders()) {
            for (source in provider.listSources()) {
                val prefix = bookIdPrefixForSource(source.sourceId) ?: continue
                if (!id.startsWith(prefix) || id.length <= prefix.length) continue
                if (best == null || prefix.length > bestPrefix.length) {
                    best = RoutedDetails(provider, source)
                    bestPrefix = prefix
                }
            }
        }
        return best
    }

    override fun resolveDownloadUrl(
        formats: Map<String, String>,
        preferEpub: Boolean,
    ): String =
        com.nexo.data.remote.catalog
            .resolveDownloadUrl(formats, preferEpub)

    data class RoutedDetails(
        val provider: CatalogProvider,
        val source: CatalogSourceInfo,
    )

    companion object {
        /** Providers exposing exactly one source are page-cacheable under that source. */
        fun singleSource(provider: CatalogProvider): CatalogSourceInfo? = provider.listSources().singleOrNull()

        /**
         * Book-id prefix owned by a source: built-ins drop the `builtin:` namespace
         * (`builtin:gutendex` -> `gutendex:`); addons use the source id itself
         * (`addon:<id>` -> `addon:<id>:`).
         */
        fun bookIdPrefixForSource(sourceId: String): String? =
            when {
                sourceId == BUILTIN_INTERNET_ARCHIVE -> INTERNET_ARCHIVE_ID_PREFIX
                sourceId.startsWith("builtin:") -> "${sourceId.removePrefix("builtin:")}:"
                sourceId.startsWith("addon:") -> "$sourceId:"
                else -> null
            }
    }
}
