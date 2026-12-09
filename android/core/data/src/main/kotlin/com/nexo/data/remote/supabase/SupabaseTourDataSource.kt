package com.nexo.data.remote.supabase

import io.github.jan.supabase.postgrest.postgrest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Account-wide completed tours (`user_preferences.completed_tours`).
 *
 * Writes go ONLY through the RPCs: a table upsert of the array would be dropped or
 * overwritten by the row's LWW guard. Every call throws on failure; the caller decides
 * what offline means.
 */
@Singleton
class SupabaseTourDataSource
    @Inject
    constructor() {
        private val postgrest get() = SupabaseClientProvider.client.postgrest

        suspend fun fetchCompleted(userId: String): Set<String> =
            postgrest["user_preferences"]
                .select {
                    filter { eq("user_id", userId) }
                    limit(1)
                }.decodeSingleOrNullTolerant<CompletedToursRow>()
                ?.completedTours
                .orEmpty()
                .toSet()

        suspend fun markCompleted(tourId: String): Set<String> =
            postgrest
                .rpc("mark_tour_completed", buildJsonObject { put("p_tour_id", tourId) })
                .decodeAs<List<String>>()
                .toSet()

        suspend fun reset() {
            postgrest.rpc("reset_completed_tours")
        }
    }

@Serializable
private data class CompletedToursRow(
    @SerialName("completed_tours")
    val completedTours: List<String>? = null,
)
