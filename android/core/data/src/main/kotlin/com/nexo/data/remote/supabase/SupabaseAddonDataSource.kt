package com.nexo.data.remote.supabase

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order

open class SupabaseAddonDataSource(
    private val clientProvider: () -> SupabaseClient = { SupabaseClientProvider.client },
    private val pageFetcher: (suspend (userId: String, sinceIso: String?, cursor: KeysetCursor?, limit: Int) -> List<RemoteAddonRow>)? = null,
) {
    private val postgrest get() = clientProvider().postgrest

    /** Blind upsert: the server LWW trigger drops stale writes. */
    open suspend fun pushAddon(
        userId: String,
        push: AddonPush,
    ) {
        postgrest["user_addons"].upsert(push.toRow(userId)) { onConflict = "user_id,addon_id" }
    }

    /** Pages by server `synced_at`, then `addon_id`, so slow device clocks cannot skip rows. */
    open suspend fun fetchChangesSince(
        userId: String,
        sinceIso: String?,
    ): AddonChanges =
        AddonChanges(
            rows =
                collectKeysetPages(
                    PAGE_SIZE.toInt(),
                    { KeysetCursor(it.syncedAt.orEmpty(), it.addonId) },
                ) { cursor ->
                    pageFetcher?.invoke(userId, sinceIso, cursor, PAGE_SIZE.toInt())
                        ?: fetchPage(userId, sinceIso, cursor)
                },
        )

    private suspend fun fetchPage(
        userId: String,
        sinceIso: String?,
        cursor: KeysetCursor?,
    ): List<RemoteAddonRow> =
        postgrest["user_addons"]
            .select {
                filter {
                    eq("user_id", userId)
                    if (sinceIso != null) gt("synced_at", sinceIso)
                    if (cursor != null) {
                        val syncedAt = keysetTimestamp(cursor.updatedAt)
                        or {
                            gt("synced_at", syncedAt)
                            and {
                                eq("synced_at", syncedAt)
                                gt("addon_id", cursor.id)
                            }
                        }
                    }
                }
                order("synced_at", Order.ASCENDING)
                order("addon_id", Order.ASCENDING)
                limit(PAGE_SIZE)
            }.decodeList<RemoteAddonRow>()

    internal companion object {
        const val PAGE_SIZE = 500L
    }
}
