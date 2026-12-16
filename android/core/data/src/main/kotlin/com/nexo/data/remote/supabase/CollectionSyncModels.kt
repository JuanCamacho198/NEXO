package com.nexo.data.remote.supabase

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.json.JSONObject
import java.time.OffsetDateTime

private const val COMPOSITE_SEPARATOR = "|"

/** A collection write as queued in the outbox; every field is the full state, so coalescing is safe. */
data class CollectionPush(
    val id: String,
    val name: String,
    val color: String?,
    val createdAt: String,
    val updatedAt: String,
    val deletedAt: String?,
)

data class CollectionBookPush(
    val collectionId: String,
    val bookId: String,
    val updatedAt: String,
    val deletedAt: String?,
)

fun collectionBookEntityId(
    collectionId: String,
    bookId: String,
): String = "$collectionId:$bookId"

fun CollectionPush.toPayload(): String =
    JSONObject()
        .put("id", id)
        .put("name", name)
        .put("color", color ?: JSONObject.NULL)
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)
        .put("deletedAt", deletedAt ?: JSONObject.NULL)
        .toString()

fun CollectionBookPush.toPayload(): String =
    JSONObject()
        .put("collectionId", collectionId)
        .put("bookId", bookId)
        .put("updatedAt", updatedAt)
        .put("deletedAt", deletedAt ?: JSONObject.NULL)
        .toString()

private fun JSONObject.optNullableString(key: String): String? = if (isNull(key)) null else getString(key)

fun parseCollectionPush(payload: String): CollectionPush? =
    runCatching {
        val json = JSONObject(payload)
        CollectionPush(
            id = json.getString("id"),
            name = json.getString("name"),
            color = json.optNullableString("color"),
            createdAt = json.getString("createdAt"),
            updatedAt = json.getString("updatedAt"),
            deletedAt = json.optNullableString("deletedAt"),
        )
    }.getOrNull()

fun parseCollectionBookPush(payload: String): CollectionBookPush? =
    runCatching {
        val json = JSONObject(payload)
        CollectionBookPush(
            collectionId = json.getString("collectionId"),
            bookId = json.getString("bookId"),
            updatedAt = json.getString("updatedAt"),
            deletedAt = json.optNullableString("deletedAt"),
        )
    }.getOrNull()

/** Upsert body for `collections`, nulls explicit so a rename or restore clears `deleted_at` and `color`. */
fun CollectionPush.toRow(userId: String): JsonObject =
    buildJsonObject {
        put("id", JsonPrimitive(id))
        put("user_id", JsonPrimitive(userId))
        put("name", JsonPrimitive(name))
        put("color", color?.let(::JsonPrimitive) ?: JsonNull)
        put("created_at", JsonPrimitive(createdAt))
        put("updated_at", JsonPrimitive(updatedAt))
        put("deleted_at", deletedAt?.let(::JsonPrimitive) ?: JsonNull)
    }

fun CollectionBookPush.toRow(userId: String): JsonObject =
    buildJsonObject {
        put("collection_id", JsonPrimitive(collectionId))
        put("user_book_id", JsonPrimitive(bookId))
        put("user_id", JsonPrimitive(userId))
        put("updated_at", JsonPrimitive(updatedAt))
        put("deleted_at", deletedAt?.let(::JsonPrimitive) ?: JsonNull)
    }

@Serializable
data class RemoteCollectionRow(
    val id: String,
    val name: String = "",
    val color: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("synced_at") val syncedAt: String? = null,
)

@Serializable
data class RemoteCollectionBookRow(
    @SerialName("collection_id") val collectionId: String,
    @SerialName("user_book_id") val bookId: String,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("synced_at") val syncedAt: String? = null,
)

@Serializable
internal data class RemoteStampRow(
    @SerialName("updated_at") val updatedAt: String,
)

data class CollectionChanges(
    val collections: List<RemoteCollectionRow>,
    val memberships: List<RemoteCollectionBookRow>,
)

fun compositeCursorId(
    collectionId: String,
    bookId: String,
): String = "$collectionId$COMPOSITE_SEPARATOR$bookId"

fun splitCompositeCursorId(id: String): Pair<String, String> {
    val at = id.indexOf(COMPOSITE_SEPARATOR)
    return id.substring(0, at) to id.substring(at + 1)
}

fun remoteStampMillis(iso: String?): Long? = iso?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }

/** The desktop skip rule: the server row wins when its `updated_at` is equal or newer. */
fun shouldSkipCollectionPush(
    remoteUpdatedAtMillis: Long?,
    pushUpdatedAt: String,
): Boolean {
    val pushed = remoteStampMillis(pushUpdatedAt) ?: return false
    return remoteUpdatedAtMillis != null && remoteUpdatedAtMillis >= pushed
}
