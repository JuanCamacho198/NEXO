package com.nexo.data.remote.supabase

import com.nexo.data.local.entity.BookEntity
import com.nexo.domain.model.ReadingStatus
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant
import java.time.OffsetDateTime

/** The per-field user state columns of a `user_books` row, plus the keyset fields. */
@Serializable
data class UserBookStateRow(
    val id: String,
    @SerialName("updated_at") val updatedAt: String,
    val rating: Double? = null,
    @SerialName("rating_updated_at") val ratingUpdatedAt: String? = null,
    @SerialName("reading_status") val readingStatus: String? = null,
    @SerialName("reading_status_updated_at") val readingStatusUpdatedAt: String? = null,
    @SerialName("is_favorite") val isFavorite: Boolean? = null,
    @SerialName("favorite_updated_at") val favoriteUpdatedAt: String? = null,
    @SerialName("synced_at") val syncedAt: String? = null,
)

/** Server stars (0.5..5 in 0.5 steps, any JSON spelling) to local half-units 1..10; anything else is unrated. */
fun halfUnitsFromStars(stars: Double?): Int? {
    if (stars == null || stars.isNaN()) return null
    val halves = Math.round(stars * 2).toInt()
    return halves.takeIf { it in 1..10 }
}

/** Local half-units 1..10 to the server's star value. */
fun starsFromHalfUnits(halfUnits: Int): Double = halfUnits / 2.0

/** Outbox field names, shared with the desktop wire contract. */
enum class UserBookStateField(
    val wire: String,
    val valueColumn: String,
    val stampColumn: String,
) {
    RATING("rating", "rating", "rating_updated_at"),
    STATUS("readingStatus", "reading_status", "reading_status_updated_at"),
    FAVORITE("favorite", "is_favorite", "favorite_updated_at"),
    ;

    companion object {
        fun fromWire(wire: String?): UserBookStateField? = entries.firstOrNull { it.wire == wire }
    }
}

/** One field of one book, as queued in the outbox. [updatedAt] is the field's ISO stamp. */
data class UserBookStatePush(
    val bookId: String,
    val field: UserBookStateField,
    val value: Any?,
    val updatedAt: String,
)

/** Update body: the field, its stamp, and `updated_at` so other devices' catch-up sees the row. */
fun userBookStatePatch(
    push: UserBookStatePush,
    nowIso: String,
): JsonObject =
    buildJsonObject {
        put(
            push.field.valueColumn,
            when (val v = push.value) {
                null -> JsonNull
                is Boolean -> JsonPrimitive(v)
                is Number -> JsonPrimitive(v)
                else -> JsonPrimitive(v.toString())
            },
        )
        put(push.field.stampColumn, JsonPrimitive(push.updatedAt))
        put("updated_at", JsonPrimitive(nowIso))
    }

private fun stampMillis(iso: String?): Long? = iso?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }

/**
 * Per-field last-write-wins: a remote field applies only when its stamp is newer than
 * the local one (a null local stamp always loses to a stamped remote value; an
 * unstamped remote field is ignored). Returns the same instance when nothing changed.
 */
fun BookEntity.mergeRemoteUserState(remote: UserBookStateRow): BookEntity {
    var merged = this
    val ratingAt = stampMillis(remote.ratingUpdatedAt)
    if (ratingAt != null && ratingAt > (ratingUpdatedAtEpochMillis ?: Long.MIN_VALUE)) {
        merged = merged.copy(userRating = halfUnitsFromStars(remote.rating), ratingUpdatedAtEpochMillis = ratingAt)
    }
    val statusAt = stampMillis(remote.readingStatusUpdatedAt)
    if (statusAt != null && statusAt > (readingStatusUpdatedAtEpochMillis ?: Long.MIN_VALUE)) {
        merged =
            merged.copy(
                readingStatus = ReadingStatus.fromWire(remote.readingStatus)?.wire,
                readingStatusUpdatedAtEpochMillis = statusAt,
            )
    }
    val favoriteAt = stampMillis(remote.favoriteUpdatedAt)
    if (favoriteAt != null && favoriteAt > (favoriteUpdatedAtEpochMillis ?: Long.MIN_VALUE)) {
        merged = merged.copy(isFavorite = remote.isFavorite ?: false, favoriteUpdatedAtEpochMillis = favoriteAt)
    }
    return merged
}

/** True only when the server holds a strictly newer stamp, the sole reason a guarded update may match nothing and still be dropped. */
internal fun serverStampIsNewer(
    serverStamp: String?,
    pushStamp: String,
): Boolean {
    val server = stampMillis(serverStamp) ?: return false
    val push = stampMillis(pushStamp) ?: return false
    return server >= push
}

internal fun isoStamp(epochMillis: Long): String = Instant.ofEpochMilli(epochMillis).toString()

/** A timestamp as a quoted PostgREST filter value, so a `+00:00` offset is not decoded as a space. */
internal fun quotedFilterValue(value: String): String = "\"" + value.replace("\"", "") + "\""

/** The `or` group of the guarded update: stamp null or older than [stamp]. */
internal fun guardedStampFilter(
    stampColumn: String,
    stamp: String,
): String = "($stampColumn.is.null,$stampColumn.lt.${quotedFilterValue(stamp)})"
