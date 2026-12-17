package com.nexo.data.remote.supabase

import com.nexo.data.local.dao.AddonDao
import com.nexo.data.local.entity.AddonEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.remote.addons.AddonConsentStore
import com.nexo.data.remote.addons.AddonId
import com.nexo.data.remote.addons.AddonOutbox
import com.nexo.data.remote.addons.InMemoryAddonConsentStore
import com.nexo.data.remote.addons.ManifestValidator
import com.nexo.data.remote.addons.protocol.AddonManifestParserV3
import kotlinx.serialization.json.JsonObject

private const val STORED_MANIFEST_CONTENT_TYPE = "application/json"
private const val MAX_ADDON_ID_CHARS = 64
private const val MAX_ADDON_URL_CHARS = 2048

/** Outbox push and catch-up pull of the account's installed addons. */
class AddonSync(
    private val addonDao: AddonDao,
    private val consent: AddonConsentStore = InMemoryAddonConsentStore(),
    private val dataSource: SupabaseAddonDataSource = SupabaseAddonDataSource(),
    private val outbox: AddonOutbox? = null,
    private val onChanged: () -> Unit = {},
) {
    /** Returns false when the payload is unreadable and the item should simply be dropped. */
    suspend fun push(
        item: SyncOutboxEntity,
        userId: String,
    ): Boolean {
        if (item.entityType != SyncEntityType.ADDON.name) return true
        val push = parseAddonPush(item.payloadJson) ?: return false
        dataSource.pushAddon(userId, push)
        return true
    }

    /** Returns the latest server `synced_at` among the pulled rows, null when nothing came back. */
    suspend fun pull(
        userId: String,
        sinceIso: String?,
    ): String? {
        val changes = dataSource.fetchChangesSince(userId, sinceIso)
        apply(userId, changes)
        return maxSyncedAt(changes.rows.map { it.syncedAt })
    }

    /** First-sync reconciliation: enqueue local-only installations for the signed-in account. */
    suspend fun reconcileLocal(userId: String): Int = outbox?.reconcileAll(userId) ?: 0

    internal suspend fun apply(
        userId: String,
        changes: AddonChanges,
    ) {
        var changed = false
        changes.rows.forEach { remote ->
            if (applyRow(remote)) changed = true
        }
        if (changed) onChanged()
    }

    private suspend fun applyRow(remote: RemoteAddonRow): Boolean {
        val remoteAt = remoteStampMillis(remote.updatedAt) ?: return false
        val local = addonDao.getById(remote.addonId)
        val localStamp =
            local?.let { maxOf(it.updatedAtEpochMillis, consent.consentUpdatedAt(remote.addonId)) } ?: 0L
        if (remoteAt <= localStamp) return false

        if (remote.deletedAt != null) {
            val hadConsent =
                consent.hasConsent(remote.addonId) ||
                    consent.hasLibraryMetaConsent(remote.addonId) ||
                    consent.consentUpdatedAt(remote.addonId) > 0L
            if (local != null) addonDao.delete(remote.addonId)
            if (hadConsent) consent.clearConsent(remote.addonId)
            return local != null || hadConsent
        }

        val manifestJson = validateRemote(remote) ?: return false
        addonDao.upsert(
            AddonEntity(
                id = remote.addonId,
                url = remote.url,
                manifestJson = manifestJson,
                enabled = remote.enabled,
                addedAt = local?.addedAt ?: remoteAt,
                position = remote.position,
                updatedAtEpochMillis = remoteAt,
                manifestEtag = local?.manifestEtag,
                manifestCheckedAt = local?.manifestCheckedAt ?: 0L,
                lastErrorCode = local?.lastErrorCode,
                lastErrorAt = local?.lastErrorAt ?: 0L,
                lastOkAt = local?.lastOkAt ?: 0L,
            ),
        )
        consent.setConsentSnapshot(
            addonId = remote.addonId,
            streamConsent = remote.streamConsent,
            libraryMetaConsent = remote.libraryMetaConsent,
            updatedAtMillis = remoteAt,
        )
        return true
    }

    /** Returns the stored manifest JSON when the row is a valid, hash-consistent addon snapshot. */
    private fun validateRemote(remote: RemoteAddonRow): String? {
        if (remote.addonId.isEmpty() || remote.addonId.length > MAX_ADDON_ID_CHARS) return null
        if (remote.url.isEmpty() || remote.url.length > MAX_ADDON_URL_CHARS) return null
        if (AddonId.fromUrl(remote.url) != remote.addonId) return null
        runCatching { ManifestValidator.assertHttpsInstallUrl(remote.url) }.getOrElse { return null }
        val manifest = remote.manifestJson as? JsonObject ?: return null
        val raw = manifest.toString()
        val bytes = raw.toByteArray(Charsets.UTF_8)
        if (bytes.size > ManifestValidator.MAX_MANIFEST_BYTES) return null
        runCatching {
            AddonManifestParserV3.loadManifestV3(bytes, STORED_MANIFEST_CONTENT_TYPE)
        }.getOrElse { return null }
        return raw
    }
}
