package com.nexo.data.remote.supabase

import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order

class SupabaseCollectionDataSource {
    private val postgrest get() = SupabaseClientProvider.client.postgrest

    suspend fun remoteCollectionStamp(
        userId: String,
        collectionId: String,
    ): Long? =
        postgrest["collections"]
            .select(Columns.list("updated_at")) {
                filter {
                    eq("user_id", userId)
                    eq("id", collectionId)
                }
                limit(1)
            }.decodeList<RemoteStampRow>()
            .firstOrNull()
            ?.let { remoteStampMillis(it.updatedAt) }

    suspend fun remoteMembershipStamp(
        userId: String,
        collectionId: String,
        bookId: String,
    ): Long? =
        postgrest["collection_books"]
            .select(Columns.list("updated_at")) {
                filter {
                    eq("user_id", userId)
                    eq("collection_id", collectionId)
                    eq("user_book_id", bookId)
                }
                limit(1)
            }.decodeList<RemoteStampRow>()
            .firstOrNull()
            ?.let { remoteStampMillis(it.updatedAt) }

    /** Skipped when the server row's `updated_at` is equal or newer. Returns whether a write was sent. */
    suspend fun pushCollection(
        userId: String,
        push: CollectionPush,
    ): Boolean {
        if (shouldSkipCollectionPush(remoteCollectionStamp(userId, push.id), push.updatedAt)) return false
        postgrest["collections"].upsert(push.toRow(userId)) { onConflict = "id" }
        return true
    }

    suspend fun pushMembership(
        userId: String,
        push: CollectionBookPush,
    ): Boolean {
        if (shouldSkipCollectionPush(remoteMembershipStamp(userId, push.collectionId, push.bookId), push.updatedAt)) return false
        postgrest["collection_books"].upsert(push.toRow(userId)) { onConflict = "collection_id,user_book_id" }
        return true
    }

    suspend fun fetchChangesSince(
        userId: String,
        sinceIso: String?,
    ): CollectionChanges =
        CollectionChanges(
            collections =
                collectKeysetPages(PAGE_SIZE.toInt(), { KeysetCursor(it.updatedAt, it.id) }) { cursor ->
                    postgrest["collections"]
                        .select {
                            filter {
                                eq("user_id", userId)
                                if (sinceIso != null) gt("updated_at", sinceIso)
                                if (cursor != null) {
                                    val updatedAt = keysetTimestamp(cursor.updatedAt)
                                    or {
                                        gt("updated_at", updatedAt)
                                        and {
                                            eq("updated_at", updatedAt)
                                            gt("id", cursor.id)
                                        }
                                    }
                                }
                            }
                            order("updated_at", Order.ASCENDING)
                            order("id", Order.ASCENDING)
                            limit(PAGE_SIZE)
                        }.decodeList<RemoteCollectionRow>()
                },
            memberships =
                collectKeysetPages(PAGE_SIZE.toInt(), { KeysetCursor(it.updatedAt, compositeCursorId(it.collectionId, it.bookId)) }) { cursor ->
                    postgrest["collection_books"]
                        .select {
                            filter {
                                eq("user_id", userId)
                                if (sinceIso != null) gt("updated_at", sinceIso)
                                if (cursor != null) {
                                    val updatedAt = keysetTimestamp(cursor.updatedAt)
                                    val (collectionId, bookId) = splitCompositeCursorId(cursor.id)
                                    or {
                                        gt("updated_at", updatedAt)
                                        and {
                                            eq("updated_at", updatedAt)
                                            gt("collection_id", collectionId)
                                        }
                                        and {
                                            eq("updated_at", updatedAt)
                                            eq("collection_id", collectionId)
                                            gt("user_book_id", bookId)
                                        }
                                    }
                                }
                            }
                            order("updated_at", Order.ASCENDING)
                            order("collection_id", Order.ASCENDING)
                            order("user_book_id", Order.ASCENDING)
                            limit(PAGE_SIZE)
                        }.decodeList<RemoteCollectionBookRow>()
                },
        )

    private companion object {
        const val PAGE_SIZE = 1000L
    }
}
