package com.nexo.data.repository

import com.nexo.data.local.dao.CollectionDao
import com.nexo.data.local.dao.SyncOutboxDao
import com.nexo.data.local.entity.CollectionBookEntity
import com.nexo.data.local.entity.CollectionEntity
import com.nexo.data.local.entity.SyncEntityType
import com.nexo.data.local.entity.SyncOperation
import com.nexo.data.local.entity.SyncOutboxEntity
import com.nexo.data.remote.supabase.CollectionBookPush
import com.nexo.data.remote.supabase.CollectionPush
import com.nexo.data.remote.supabase.collectionBookEntityId
import com.nexo.data.remote.supabase.toPayload
import com.nexo.domain.model.BookCollection
import com.nexo.domain.repository.CollectionRepository
import com.nexo.domain.sync.OutboxDrainScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID

class CollectionRepositoryImpl(
    private val collectionDao: CollectionDao,
    private val outboxDao: SyncOutboxDao?,
    private val drainScheduler: OutboxDrainScheduler? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : CollectionRepository {
    override fun observeCollections(userId: String): Flow<List<BookCollection>> =
        collectionDao.observeWithCounts(userId).map { rows ->
            rows.map { BookCollection(id = it.id, name = it.name, color = it.color, bookCount = it.bookCount) }
        }

    override fun observeCollectionIdsForBook(
        bookId: String,
        userId: String,
    ): Flow<Set<String>> = collectionDao.observeCollectionIdsForBook(bookId, userId).map { it.toSet() }

    override fun observeBookIds(
        collectionId: String,
        userId: String,
    ): Flow<List<String>> = collectionDao.observeBookIds(collectionId, userId)

    override suspend fun create(
        name: String,
        color: String?,
        userId: String,
    ): String? {
        val clean = BookCollection.normalizeName(name) ?: return null
        val now = clock()
        val entity =
            CollectionEntity(
                id = newId(),
                userId = userId,
                name = clean,
                color = color,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        collectionDao.upsertCollection(entity)
        enqueueCollection(entity)
        return entity.id
    }

    override suspend fun rename(
        collectionId: String,
        name: String,
        userId: String,
    ) {
        val clean = BookCollection.normalizeName(name) ?: return
        val current = collectionDao.getCollection(collectionId, userId)?.takeIf { it.deletedAtEpochMillis == null } ?: return
        if (current.name == clean) return
        val updated = current.copy(name = clean, updatedAtEpochMillis = nextStamp(current.updatedAtEpochMillis))
        collectionDao.upsertCollection(updated)
        enqueueCollection(updated)
    }

    override suspend fun delete(
        collectionId: String,
        userId: String,
    ) {
        val current = collectionDao.getCollection(collectionId, userId)?.takeIf { it.deletedAtEpochMillis == null } ?: return
        val stamp = nextStamp(current.updatedAtEpochMillis)
        val deleted = current.copy(updatedAtEpochMillis = stamp, deletedAtEpochMillis = stamp)
        collectionDao.upsertCollection(deleted)
        enqueueCollection(deleted)
    }

    override suspend fun addBook(
        collectionId: String,
        bookId: String,
        userId: String,
    ) {
        collectionDao.getCollection(collectionId, userId)?.takeIf { it.deletedAtEpochMillis == null } ?: return
        val current = collectionDao.getMembership(collectionId, bookId, userId)
        if (current != null && current.deletedAtEpochMillis == null) return
        val stamp = nextStamp(current?.updatedAtEpochMillis)
        val membership =
            CollectionBookEntity(
                collectionId = collectionId,
                bookId = bookId,
                userId = userId,
                addedAtEpochMillis = stamp,
                updatedAtEpochMillis = stamp,
            )
        collectionDao.upsertMembership(membership)
        enqueueMembership(membership)
    }

    override suspend fun removeBook(
        collectionId: String,
        bookId: String,
        userId: String,
    ) {
        val current = collectionDao.getMembership(collectionId, bookId, userId)?.takeIf { it.deletedAtEpochMillis == null } ?: return
        val stamp = nextStamp(current.updatedAtEpochMillis)
        val removed = current.copy(updatedAtEpochMillis = stamp, deletedAtEpochMillis = stamp)
        collectionDao.upsertMembership(removed)
        enqueueMembership(removed)
    }

    private fun nextStamp(previous: Long?): Long = maxOf(clock(), (previous ?: 0L) + 1)

    private suspend fun enqueueCollection(entity: CollectionEntity) {
        val push =
            CollectionPush(
                id = entity.id,
                name = entity.name,
                color = entity.color,
                createdAt = iso(entity.createdAtEpochMillis),
                updatedAt = iso(entity.updatedAtEpochMillis),
                deletedAt = entity.deletedAtEpochMillis?.let(::iso),
            )
        enqueue(entity.userId, SyncEntityType.COLLECTION, entity.id, push.toPayload(), entity.updatedAtEpochMillis)
    }

    private suspend fun enqueueMembership(entity: CollectionBookEntity) {
        val push =
            CollectionBookPush(
                collectionId = entity.collectionId,
                bookId = entity.bookId,
                updatedAt = iso(entity.updatedAtEpochMillis),
                deletedAt = entity.deletedAtEpochMillis?.let(::iso),
            )
        enqueue(
            entity.userId,
            SyncEntityType.COLLECTION_BOOK,
            collectionBookEntityId(entity.collectionId, entity.bookId),
            push.toPayload(),
            entity.updatedAtEpochMillis,
        )
    }

    private suspend fun enqueue(
        userId: String,
        type: SyncEntityType,
        entityId: String,
        payload: String,
        stamp: Long,
    ) {
        val dao = outboxDao ?: return
        dao.upsertCoalesced(
            SyncOutboxEntity(
                id = "outbox-${UUID.randomUUID()}",
                entityType = type.name,
                entityId = entityId,
                operation = SyncOperation.UPDATE.name,
                payloadJson = payload,
                createdAtEpochMillis = stamp,
                userId = userId,
            ),
        )
        drainScheduler?.scheduleDrain()
    }

    private fun iso(epochMillis: Long): String = Instant.ofEpochMilli(epochMillis).toString()
}
