package com.nexo.data.remote.supabase

import com.nexo.data.local.dao.CollectionDao
import com.nexo.data.local.entity.CollectionBookEntity
import com.nexo.data.local.entity.CollectionEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOutboxEntity

/** Outbox push and catch-up pull of collections and their memberships. */
class CollectionSync(
    private val collectionDao: CollectionDao,
    private val dataSource: SupabaseCollectionDataSource = SupabaseCollectionDataSource(),
) {
    /** Returns false when the payload is unreadable and the item should simply be dropped. */
    suspend fun push(
        item: SyncOutboxEntity,
        userId: String,
    ): Boolean {
        when (item.entityType) {
            SyncEntityType.COLLECTION.name -> {
                val push = parseCollectionPush(item.payloadJson) ?: return false
                dataSource.pushCollection(userId, push)
            }
            SyncEntityType.COLLECTION_BOOK.name -> {
                val push = parseCollectionBookPush(item.payloadJson) ?: return false
                dataSource.pushMembership(userId, push)
            }
        }
        return true
    }

    /** Returns the latest server `synced_at` among the pulled rows, null when nothing came back. */
    suspend fun pull(
        userId: String,
        sinceIso: String?,
    ): String? {
        val changes = dataSource.fetchChangesSince(userId, sinceIso)
        apply(userId, changes)
        return maxSyncedAt(changes.collections.map { it.syncedAt } + changes.memberships.map { it.syncedAt })
    }

    internal suspend fun apply(
        userId: String,
        changes: CollectionChanges,
    ) {
        changes.collections.forEach { applyCollection(userId, it) }
        changes.memberships.forEach { applyMembership(userId, it) }
    }

    private suspend fun applyCollection(
        userId: String,
        remote: RemoteCollectionRow,
    ) {
        val remoteAt = remoteStampMillis(remote.updatedAt) ?: return
        val local = collectionDao.getCollection(remote.id, userId)
        if (local != null && remoteAt <= local.updatedAtEpochMillis) return
        if (remote.deletedAt != null) {
            if (local != null) {
                collectionDao.deleteMembershipsOf(remote.id, userId)
                collectionDao.deleteCollection(remote.id, userId)
            }
            return
        }
        val name = remote.name.trim()
        if (name.isEmpty()) return
        collectionDao.upsertCollection(
            CollectionEntity(
                id = remote.id,
                userId = userId,
                name = name,
                color = remote.color,
                createdAtEpochMillis = remoteStampMillis(remote.createdAt) ?: remoteAt,
                updatedAtEpochMillis = remoteAt,
            ),
        )
    }

    private suspend fun applyMembership(
        userId: String,
        remote: RemoteCollectionBookRow,
    ) {
        val remoteAt = remoteStampMillis(remote.updatedAt) ?: return
        val local = collectionDao.getMembership(remote.collectionId, remote.bookId, userId)
        if (local != null && remoteAt <= local.updatedAtEpochMillis) return
        if (remote.deletedAt != null) {
            if (local != null) collectionDao.deleteMembership(remote.collectionId, remote.bookId, userId)
            return
        }
        val parent = collectionDao.getCollection(remote.collectionId, userId)
        if (parent == null || parent.deletedAtEpochMillis != null) return
        collectionDao.upsertMembership(
            CollectionBookEntity(
                collectionId = remote.collectionId,
                bookId = remote.bookId,
                userId = userId,
                addedAtEpochMillis = remoteAt,
                updatedAtEpochMillis = remoteAt,
            ),
        )
    }
}
