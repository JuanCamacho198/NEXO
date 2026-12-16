package com.nexo.data.remote.addons

import com.nexo.data.local.dao.AddonDao
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.AddonEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.remote.supabase.AddonPush
import com.nexo.data.remote.supabase.isoTimestamp
import com.nexo.data.remote.supabase.parseManifestJsonObject
import com.nexo.data.remote.supabase.remoteStampMillis
import com.nexo.data.remote.supabase.toPayload
import com.nexo.domain.sync.OutboxDrainScheduler
import java.util.UUID

/** Builds the full-row push snapshot from the local DAO row and consent store. */
fun buildAddonPush(
    row: AddonEntity,
    consent: AddonConsentStore,
): AddonPush? {
    val manifest = parseManifestJsonObject(row.manifestJson) ?: return null
    val stamp = maxOf(row.updatedAtEpochMillis, consent.consentUpdatedAt(row.id))
    return AddonPush(
        addonId = row.id,
        url = row.url,
        manifestJson = manifest.toString(),
        enabled = row.enabled,
        position = row.position,
        streamConsent = consent.hasConsent(row.id),
        libraryMetaConsent = consent.hasLibraryMetaConsent(row.id),
        updatedAt = isoTimestamp(stamp),
        deletedAt = null,
    )
}

/**
 * Writes full addon rows / tombstones to the existing outbox, scoped to the
 * signed-in account. Signed-out mutations stay local only; the first-sync
 * reconciliation re-enqueues every local row when the account signs in.
 */
class AddonOutbox(
    private val outboxDao: SyncOutboxDao,
    private val addonDao: AddonDao,
    private val consent: AddonConsentStore,
    private val currentUserId: suspend () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val drainScheduler: OutboxDrainScheduler? = null,
) {
    suspend fun enqueueCurrent(
        addonId: String,
        userIdOverride: String? = null,
    ): Boolean {
        val userId = userIdOverride ?: currentUserId() ?: return false
        val row = addonDao.getById(addonId) ?: return false
        val push = buildAddonPush(row, consent) ?: return false
        return enqueuePush(userId, push)
    }

    suspend fun enqueueTombstone(
        addonId: String,
        tombstone: AddonPush,
    ): Boolean {
        val userId = currentUserId() ?: return false
        if (parseManifestJsonObject(tombstone.manifestJson) == null) return false
        return enqueuePush(userId, tombstone.copy(addonId = addonId))
    }

    /** First-sync reconciliation: pushes every locally installed addon for [userId]. */
    suspend fun reconcileAll(userId: String): Int {
        var enqueued = 0
        for (row in addonDao.getAll()) {
            val push = buildAddonPush(row, consent) ?: continue
            if (enqueuePush(userId, push)) enqueued += 1
        }
        return enqueued
    }

    private suspend fun enqueuePush(
        userId: String,
        push: AddonPush,
    ): Boolean {
        val operation = if (push.deletedAt != null) SyncOperation.DELETE else SyncOperation.UPDATE
        val existing = outboxDao.getByTypeAndEntityId(SyncEntityType.ADDON.name, push.addonId, userId)
        if (existing != null) outboxDao.deleteById(existing.id, userId)
        outboxDao.insert(
            SyncOutboxEntity(
                id = "outbox-${newId()}",
                entityType = SyncEntityType.ADDON.name,
                entityId = push.addonId,
                operation = operation.name,
                payloadJson = push.toPayload(),
                createdAtEpochMillis = remoteStampMillis(push.updatedAt) ?: clock(),
                userId = userId,
            ),
        )
        drainScheduler?.scheduleDrain()
        return true
    }
}
