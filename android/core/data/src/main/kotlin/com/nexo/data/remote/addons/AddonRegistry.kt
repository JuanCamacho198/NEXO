package com.nexo.data.remote.addons

import com.nexo.data.local.dao.AddonDao
import com.nexo.data.local.entity.AddonEntity
import com.nexo.data.remote.addons.protocol.AddonClient
import com.nexo.data.remote.addons.protocol.AddonManifestParserV3
import com.nexo.data.remote.addons.protocol.AddonManifestV3
import com.nexo.data.remote.catalog.CatalogProvider
import com.nexo.data.remote.catalog.isHttpSuccess
import com.nexo.data.remote.supabase.AddonPush
import com.nexo.data.remote.supabase.isoTimestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** The stored column is always JSON, whatever shape the addon served. */
private const val STORED_MANIFEST_CONTENT_TYPE = "application/json"

/** Auto-refresh cadence for installed manifests. */
const val ADDON_MANIFEST_REFRESH_TTL_MS: Long = 24L * 60 * 60 * 1000

/** Per-request manifest refresh budget and fan-out bound. */
const val ADDON_MANIFEST_REFRESH_TIMEOUT_MS: Long = 8_000L
const val ADDON_MANIFEST_REFRESH_CONCURRENCY: Int = 3

/**
 * Row shape for [catalogProvidersWithAddons]; mirrors desktop `InstalledAddonRow`.
 *
 * [manifest] is the v3 view: a stored v2 row is adapted on read
 * (`loadManifestV3`), so the column keeps whatever the addon served and nothing
 * is rewritten or re-fetched. An adapted row is served by the same v3 fan-out as
 * every other addon — the `legacy-v2` shape is a payload reading, not a
 * separate provider.
 */

/** Local-only health derived from the two timestamps, mirroring desktop/Rust. */
enum class AddonHealth {
    OK,
    ERROR,
    UNKNOWN,
}

data class InstalledAddonRow(
    val id: String,
    val url: String,
    val manifest: AddonManifestV3,
    val enabled: Boolean,
    val addedAt: Long,
    val position: Int? = null,
    /** Local-only manifest refresh metadata. */
    val manifestEtag: String? = null,
    val manifestCheckedAt: Long = 0L,
    /** Local-only health history: an error at the same millisecond as the last ok wins. */
    val lastErrorCode: String? = null,
    val lastErrorAt: Long = 0L,
    val lastOkAt: Long = 0L,
) {
    val health: AddonHealth get() = deriveAddonHealth(lastOkAt, lastErrorAt)

    val isHealthy: Boolean get() = health == AddonHealth.OK
}

/** Outcome counts of one manifest auto-refresh pass. */
data class AddonRefreshSummary(
    /** Installed rows examined. */
    val total: Int = 0,
    val attempted: Int = 0,
    val updated: Int = 0,
    val notModified: Int = 0,
    val failed: Int = 0,
    /** Rows skipped because their last check is still inside the TTL. */
    val skipped: Int = 0,
)

/** Direction for [AddonRegistryLike.move]; bounds are a no-op. */
enum class AddonMoveDirection {
    UP,
    DOWN,
}

/**
 * A fetched-but-not-installed manifest: the parsed v3 view the confirm dialog
 * renders plus the bytes the addon served, so persisting never re-serializes and
 * never re-fetches.
 */
data class AddonManifestPreview(
    val manifest: AddonManifestV3,
    val rawJson: String,
    val etag: String? = null,
)

/**
 * Minimal install-by-URL seam contract (settings ViewModel + rebuild callers).
 *
 * Additive addon-deeplink-v1 surface: [fetchManifest] exposes fetch+validate
 * (preview, no persistence) and [installManifest] persists an already-fetched
 * manifest - the confirm-install split. `install()` keeps its atomic
 * fetch+validate+persist behavior.
 */
interface AddonRegistryLike {
    suspend fun listInstalled(): List<InstalledAddonRow>

    suspend fun install(url: String): AddonManifestV3

    suspend fun fetchManifest(url: String): AddonManifestPreview

    suspend fun installManifest(
        url: String,
        preview: AddonManifestPreview,
    ): AddonManifestV3

    suspend fun setEnabled(
        id: String,
        enabled: Boolean,
    )

    suspend fun uninstall(id: String)

    /** Priority reorder within the installed list; boundaries are a no-op. */
    suspend fun move(
        id: String,
        direction: AddonMoveDirection,
    ) = Unit

    suspend fun moveUp(id: String) = move(id, AddonMoveDirection.UP)

    suspend fun moveDown(id: String) = move(id, AddonMoveDirection.DOWN)

    /**
     * Refresh installed manifests due by the 24 h TTL, or all when [force].
     * An unchanged/failed manifest is kept; failures never abort the pass.
     */
    suspend fun refreshManifests(force: Boolean = false): AddonRefreshSummary = AddonRefreshSummary()
}

/**
 * Install-by-URL service over the [AddonDao] registry (Android mirror of desktop
 * `AddonRegistry.ts`). install(url): HTTPS check → platform transport →
 * `loadManifestV3` → sha256 addonId → UPSERT preserving enabled. Enable/
 * disable/uninstall mutate rows; the composite's existence-check cache guard
 * (design A1) keeps uninstalled or disabled addon sources from ever serving
 * cached entries.
 */
class AddonRegistry(
    private val dao: AddonDao,
    private val transport: AddonHttpTransport,
    val consent: AddonConsentStore = InMemoryAddonConsentStore(),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val syncOutbox: AddonOutbox? = null,
    private val syncScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : AddonRegistryLike {
    private val changeListeners = mutableListOf<(Int) -> Unit>()
    private var mutationVersion = 0
    private val consentSyncMutex = Mutex()
    private val pendingSyncJobs = mutableListOf<Job>()

    /** Live-composite hook: fires after every registry mutation. */
    fun addOnChangedListener(listener: (Int) -> Unit) {
        changeListeners.add(listener)
    }

    /** Called by the sync apply path after remote rows changed locally. */
    fun notifyExternalChange() = notifyChanged()

    private fun notifyChanged() {
        mutationVersion += 1
        for (listener in changeListeners.toList()) listener(mutationVersion)
    }

    private fun nextStamp(previous: Long): Long = maxOf(now(), previous + 1)

    /**
     * U4: record capability-disclosure consent for [addonId] (idempotent —
     * recorded once per addon). Called after the disclosure surface (U5 UI);
     * until recorded, the addon's `stream` resource stays unanswered.
     */
    fun recordAddonConsent(addonId: String) {
        consent.recordConsent(addonId)
        launchConsentSync(addonId)
    }

    /** U4: true once disclosure consent was recorded for [addonId]. */
    fun hasAddonConsent(addonId: String): Boolean = consent.hasConsent(addonId)

    /** U4: withdraw disclosure consent for [addonId] (resolve goes empty again). */
    fun revokeAddonConsent(addonId: String) {
        consent.revokeConsent(addonId)
        launchConsentSync(addonId)
    }

    /**
     * `library_meta` scope: may [addonId] be told which books the reader owns, so
     * it can enrich them? Default off, and never granted by stream consent.
     */
    fun hasLibraryMetaConsent(addonId: String): Boolean = consent.hasLibraryMetaConsent(addonId)

    fun setLibraryMetaConsent(
        addonId: String,
        granted: Boolean,
    ) {
        consent.setLibraryMetaConsent(addonId, granted)
        launchConsentSync(addonId)
    }

    private fun launchConsentSync(addonId: String) {
        val job =
            syncScope.launch {
                consentSyncMutex.withLock {
                    val row = dao.getById(addonId) ?: return@withLock
                    val stamp = nextStamp(maxOf(row.updatedAtEpochMillis, consent.consentUpdatedAt(addonId)))
                    consent.setConsentSnapshot(
                        addonId,
                        consent.hasConsent(addonId),
                        consent.hasLibraryMetaConsent(addonId),
                        stamp,
                    )
                    dao.upsert(row.copy(updatedAtEpochMillis = stamp))
                    syncOutbox?.enqueueCurrent(addonId)
                }
            }
        synchronized(pendingSyncJobs) { pendingSyncJobs += job }
        job.invokeOnCompletion { synchronized(pendingSyncJobs) { pendingSyncJobs.remove(job) } }
    }

    /** Awaits queued consent-sync writes (tests / orderly shutdown). */
    suspend fun awaitPendingSync() {
        while (true) {
            val jobs = synchronized(pendingSyncJobs) { pendingSyncJobs.toList() }
            if (jobs.isEmpty()) return
            jobs.joinAll()
        }
    }

    /** install(url): HTTPS check → fetch → validate → addonId → upsert preserving enabled. */
    override suspend fun install(url: String): AddonManifestV3 {
        val preview = fetchManifest(url)
        return installManifest(url, preview)
    }

    /**
     * Fetch + validate only (no persistence) - the deep-link preview step.
     * HTTPS is enforced here so a preview can never trigger non-https I/O.
     * The returned preview carries the served bytes, so the confirm step
     * persists exactly what the addon answered.
     */
    override suspend fun fetchManifest(url: String): AddonManifestPreview {
        ManifestValidator.assertHttpsInstallUrl(url)
        val fetched = transport.fetch(url)
        if (!fetched.status.isHttpSuccess()) {
            throw AddonFetchException(AddonFetchErrorCode.NETWORK, "addon fetch status ${fetched.status}")
        }
        val manifest = AddonManifestParserV3.loadManifestV3(fetched.body, fetched.contentType)
        assertNotConfigurationRequired(manifest)
        return AddonManifestPreview(manifest = manifest, rawJson = fetched.body.decodeToString(), etag = fetched.etag)
    }

    private fun assertNotConfigurationRequired(manifest: AddonManifestV3) {
        if (manifest.behaviorHints?.configurationRequired == true) {
            throw AddonFetchException(
                AddonFetchErrorCode.CONFIGURATION_REQUIRED,
                "addon requires configuration before install: ${manifest.id}",
            )
        }
    }

    /**
     * Persist an already-fetched manifest (sha256 addonId → upsert preserving
     * enabled/addedAt → notifyChanged). No fetch; built-in id collision guard.
     */
    override suspend fun installManifest(
        url: String,
        preview: AddonManifestPreview,
    ): AddonManifestV3 {
        val manifest = preview.manifest
        assertNotConfigurationRequired(manifest)
        if (
            manifest.id in BUILTIN_SOURCE_NAMES ||
            manifest.id.contains(':') ||
            manifest.id.startsWith("builtin")
        ) {
            throw AddonFetchException(
                AddonFetchErrorCode.INVALID_MANIFEST,
                "addon id must not collide with built-in source ids: ${manifest.id}",
            )
        }
        val addonId = AddonId.fromUrl(url)
        val existing = dao.getById(addonId)
        val timestamp = now()
        val previousStamp = maxOf(existing?.updatedAtEpochMillis ?: 0L, consent.consentUpdatedAt(addonId))
        val stamp = existing?.let { nextStamp(previousStamp) } ?: timestamp
        val position = existing?.position ?: ((dao.getAll().maxOfOrNull { it.position } ?: -1) + 1)
        dao.upsert(
            AddonEntity(
                id = addonId,
                url = url,
                // The column keeps the bytes the addon served: a v2 row stays v2
                // on disk and is adapted on read, and no field is lost on the way.
                manifestJson = preview.rawJson,
                enabled = existing?.enabled ?: true,
                addedAt = existing?.addedAt ?: timestamp,
                position = position,
                updatedAtEpochMillis = stamp,
                manifestEtag = preview.etag,
                manifestCheckedAt = timestamp,
                lastErrorCode = existing?.lastErrorCode,
                lastErrorAt = existing?.lastErrorAt ?: 0L,
                lastOkAt = timestamp,
            ),
        )
        syncOutbox?.enqueueCurrent(addonId)
        notifyChanged()
        return manifest
    }

    /** Rows in priority order (position, then id tiebreak) with parsed manifests. */
    override suspend fun listInstalled(): List<InstalledAddonRow> =
        withContext(Dispatchers.IO) { dao.getAll() }
            .mapNotNull { row -> row.toInstalledAddon() }
            .sortedWith(compareBy({ it.position ?: Int.MAX_VALUE }, { it.id }))

    private fun AddonEntity.toInstalledAddon(): InstalledAddonRow? {
        val bytes = manifestJson.toByteArray(Charsets.UTF_8)
        val manifest =
            runCatching { AddonManifestParserV3.loadManifestV3(bytes, STORED_MANIFEST_CONTENT_TYPE) }
                .getOrNull() ?: return null
        return InstalledAddonRow(
            id = id,
            url = url,
            manifest = manifest,
            enabled = enabled,
            addedAt = addedAt,
            position = position,
            manifestEtag = manifestEtag,
            manifestCheckedAt = manifestCheckedAt,
            lastErrorCode = lastErrorCode,
            lastErrorAt = lastErrorAt,
            lastOkAt = lastOkAt,
        )
    }

    override suspend fun refreshManifests(force: Boolean): AddonRefreshSummary {
        val checkedAt = now()
        val rows = dao.getAll().sortedWith(compareBy({ it.position }, { it.id }))
        val due =
            rows.filter { row ->
                parseStoredManifest(row.manifestJson) != null &&
                    (
                        force ||
                            row.manifestCheckedAt <= 0L ||
                            checkedAt - row.manifestCheckedAt >= ADDON_MANIFEST_REFRESH_TTL_MS
                    )
            }
        val base =
            AddonRefreshSummary(
                total = rows.size,
                attempted = due.size,
                skipped = rows.size - due.size,
            )
        if (due.isEmpty()) return base

        val semaphore = Semaphore(ADDON_MANIFEST_REFRESH_CONCURRENCY)
        val outcomes =
            coroutineScope {
                due
                    .map { row ->
                        async {
                            semaphore.withPermit {
                                try {
                                    refreshManifest(row, checkedAt)
                                } catch (cancellation: CancellationException) {
                                    throw cancellation
                                } catch (_: Exception) {
                                    RefreshResult(
                                        RefreshOutcome.FAILED,
                                        recordRefreshError(row.id, AddonHealthCodes.NETWORK, checkedAt),
                                    )
                                }
                            }
                        }
                    }.awaitAll()
            }

        if (outcomes.any { it.notify }) notifyChanged()
        return base.copy(
            updated = outcomes.count { it.outcome == RefreshOutcome.UPDATED },
            notModified = outcomes.count { it.outcome == RefreshOutcome.NOT_MODIFIED },
            failed = outcomes.count { it.outcome == RefreshOutcome.FAILED },
        )
    }

    private enum class RefreshOutcome {
        UPDATED,
        NOT_MODIFIED,
        FAILED,
    }

    private data class RefreshResult(
        val outcome: RefreshOutcome,
        val notify: Boolean,
    )

    private suspend fun refreshManifest(
        row: AddonEntity,
        checkedAt: Long,
    ): RefreshResult {
        val fetched =
            try {
                withTimeout(ADDON_MANIFEST_REFRESH_TIMEOUT_MS) {
                    transport.fetch(row.url, ifNoneMatch = row.manifestEtag)
                }
            } catch (_: TimeoutCancellationException) {
                return RefreshResult(
                    RefreshOutcome.FAILED,
                    recordRefreshError(row.id, AddonHealthCodes.TIMEOUT, checkedAt),
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (err: AddonFetchException) {
                return RefreshResult(
                    RefreshOutcome.FAILED,
                    recordRefreshError(row.id, err.code.wireCode, checkedAt),
                )
            } catch (_: Exception) {
                return RefreshResult(
                    RefreshOutcome.FAILED,
                    recordRefreshError(row.id, AddonHealthCodes.NETWORK, checkedAt),
                )
            }

        if (fetched.status == HTTP_NOT_MODIFIED) {
            val current = dao.getById(row.id) ?: return RefreshResult(RefreshOutcome.FAILED, false)
            val updated =
                current.copy(
                    manifestEtag = fetched.etag ?: current.manifestEtag,
                    manifestCheckedAt = checkedAt,
                    lastOkAt = checkedAt,
                )
            dao.upsert(updated)
            return RefreshResult(
                RefreshOutcome.NOT_MODIFIED,
                deriveAddonHealth(current.lastOkAt, current.lastErrorAt) !=
                    deriveAddonHealth(updated.lastOkAt, updated.lastErrorAt),
            )
        }
        if (fetched.status !in 200..299) {
            return RefreshResult(
                RefreshOutcome.FAILED,
                recordRefreshError(row.id, AddonHealthCodes.refreshStatus(fetched.status), checkedAt),
            )
        }

        val manifest =
            try {
                AddonManifestParserV3.loadManifestV3(fetched.body, fetched.contentType)
            } catch (err: AddonFetchException) {
                return RefreshResult(
                    RefreshOutcome.FAILED,
                    recordRefreshError(row.id, err.code.wireCode, checkedAt),
                )
            } catch (_: Exception) {
                return RefreshResult(
                    RefreshOutcome.FAILED,
                    recordRefreshError(row.id, AddonFetchErrorCode.INVALID_MANIFEST.wireCode, checkedAt),
                )
            }

        val current = dao.getById(row.id) ?: return RefreshResult(RefreshOutcome.FAILED, false)
        val previousManifest = parseStoredManifest(current.manifestJson)
        if (previousManifest != null && manifest.id != previousManifest.id) {
            return RefreshResult(
                RefreshOutcome.FAILED,
                recordRefreshError(current.id, AddonHealthCodes.MANIFEST_ID_CHANGED, checkedAt),
            )
        }
        if (isReservedAddonId(manifest.id)) {
            return RefreshResult(
                RefreshOutcome.FAILED,
                recordRefreshError(current.id, AddonFetchErrorCode.INVALID_MANIFEST.wireCode, checkedAt),
            )
        }

        val newRaw = fetched.body.decodeToString()
        if (newRaw == current.manifestJson) {
            val updated =
                current.copy(
                    manifestEtag = fetched.etag ?: current.manifestEtag,
                    manifestCheckedAt = checkedAt,
                    lastOkAt = checkedAt,
                )
            dao.upsert(updated)
            return RefreshResult(
                RefreshOutcome.NOT_MODIFIED,
                deriveAddonHealth(current.lastOkAt, current.lastErrorAt) !=
                    deriveAddonHealth(updated.lastOkAt, updated.lastErrorAt),
            )
        }

        val stamp = nextStamp(maxOf(current.updatedAtEpochMillis, consent.consentUpdatedAt(current.id)))
        val updated =
            current.copy(
                manifestJson = newRaw,
                manifestEtag = fetched.etag,
                manifestCheckedAt = checkedAt,
                lastOkAt = checkedAt,
                updatedAtEpochMillis = stamp,
            )
        dao.upsert(updated)
        syncOutbox?.enqueueCurrent(current.id)
        return RefreshResult(RefreshOutcome.UPDATED, true)
    }

    /** Returns true when the error persisted (a repeat of the same error state is a no-op). */
    private suspend fun recordRefreshError(
        addonId: String,
        code: String,
        at: Long,
    ): Boolean {
        val current = dao.getById(addonId) ?: return false
        val alreadySameError =
            current.lastErrorAt > 0L &&
                current.lastErrorAt >= current.lastOkAt &&
                current.lastErrorCode == code
        if (alreadySameError) return false
        dao.upsert(current.copy(lastErrorCode = code, lastErrorAt = at))
        return true
    }

    private fun parseStoredManifest(raw: String): AddonManifestV3? =
        runCatching {
            AddonManifestParserV3.loadManifestV3(raw.toByteArray(Charsets.UTF_8), STORED_MANIFEST_CONTENT_TYPE)
        }.getOrNull()

    private fun isReservedAddonId(id: String): Boolean = id in BUILTIN_SOURCE_NAMES || id.contains(':') || id.startsWith("builtin")

    override suspend fun setEnabled(
        id: String,
        enabled: Boolean,
    ) {
        try {
            val existing = dao.getById(id) ?: return
            if (existing.enabled == enabled) return
            val stamp = nextStamp(maxOf(existing.updatedAtEpochMillis, consent.consentUpdatedAt(id)))
            dao.upsert(existing.copy(enabled = enabled, updatedAtEpochMillis = stamp))
            syncOutbox?.enqueueCurrent(id)
        } finally {
            notifyChanged()
        }
    }

    override suspend fun move(
        id: String,
        direction: AddonMoveDirection,
    ) {
        try {
            val ordered = dao.getAll().sortedWith(compareBy({ it.position }, { it.id }))
            val index = ordered.indexOfFirst { it.id == id }
            if (index < 0) return
            val target = if (direction == AddonMoveDirection.UP) index - 1 else index + 1
            if (target !in ordered.indices) return
            val reordered = ordered.toMutableList().apply { add(target, removeAt(index)) }
            for ((newPosition, row) in reordered.withIndex()) {
                if (row.position == newPosition) continue
                val stamp = nextStamp(maxOf(row.updatedAtEpochMillis, consent.consentUpdatedAt(row.id)))
                dao.upsert(row.copy(position = newPosition, updatedAtEpochMillis = stamp))
                syncOutbox?.enqueueCurrent(row.id)
            }
        } finally {
            notifyChanged()
        }
    }

    override suspend fun uninstall(id: String) {
        try {
            val existing = dao.getById(id) ?: return
            val stamp = nextStamp(maxOf(existing.updatedAtEpochMillis, consent.consentUpdatedAt(id)))
            val streamConsent = consent.hasConsent(id)
            val libraryMetaConsent = consent.hasLibraryMetaConsent(id)
            val deletedAt = isoTimestamp(stamp)
            val tombstone =
                AddonPush(
                    addonId = existing.id,
                    url = existing.url,
                    manifestJson = existing.manifestJson,
                    enabled = existing.enabled,
                    position = existing.position,
                    streamConsent = streamConsent,
                    libraryMetaConsent = libraryMetaConsent,
                    updatedAt = deletedAt,
                    deletedAt = deletedAt,
                )
            dao.delete(id)
            consent.clearConsent(id)
            syncOutbox?.enqueueTombstone(id, tombstone)
        } finally {
            notifyChanged()
        }
    }

    private companion object {
        const val HTTP_NOT_MODIFIED = 304

        /** Closed set of built-in source names addon manifests must not claim. */
        val BUILTIN_SOURCE_NAMES = setOf("gutendex", "openlibrary")
    }
}

/**
 * Ordered provider list: built-ins first, curated, then the addons.
 *
 * Every enabled row — v3 or adapted from v2 — is served by the single
 * [AddonCatalogProvider] fan-out, which reads each payload through its
 * `nexo.shape` adapter. Disabled rows are excluded, and an addon is only
 * registered when a transport (or a ready client) can actually reach it:
 * fail-closed, never a source that can only fail. Mirrors desktop
 * `defaultCatalogProviders` + `AddonFanoutCatalogProvider`.
 */
fun catalogProvidersWithAddons(
    builtIns: List<CatalogProvider>,
    curated: CatalogProvider,
    installedAddons: List<InstalledAddonRow>,
    addonTransport: AddonHttpTransport? = null,
    addonConsent: AddonConsentStore? = null,
    addonClient: AddonClient? = null,
    isOwned: suspend (sourceItemId: String) -> Boolean = { false },
    addonHealth: AddonHealthRecorder? = null,
): List<CatalogProvider> {
    val enabled = installedAddons.filter { it.enabled }
    val consent = addonConsent ?: InMemoryAddonConsentStore()
    val client = addonClient ?: addonTransport?.let { AddonClient(AddonProtocolTransport(it)) }
    val addons =
        client
            ?.takeIf { enabled.isNotEmpty() }
            ?.let { AddonCatalogProvider(enabled, it, consent, isOwned, addonHealth) }
    return builtIns + curated + listOfNotNull(addons)
}
