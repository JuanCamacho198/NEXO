package com.nexo.data.remote.supabase

import java.time.Instant
import java.time.OffsetDateTime

/** Last row seen by a keyset page: the ordering timestamp (`updated_at` or `synced_at`) plus the row id. */
internal data class KeysetCursor(
    val updatedAt: String,
    val id: String,
)

/**
 * Pages with `(updated_at, id) > cursor` instead of OFFSET: every page is an index
 * seek, and a row updated mid-pull moves to the end instead of shifting the rows
 * after it past an offset that already skipped them.
 */
internal suspend fun <T> collectKeysetPages(
    pageSize: Int,
    cursorOf: (T) -> KeysetCursor,
    fetchPage: suspend (KeysetCursor?) -> List<T>,
): List<T> {
    val rows = mutableListOf<T>()
    var cursor: KeysetCursor? = null
    while (true) {
        val page = fetchPage(cursor)
        rows += page
        if (page.size < pageSize) return rows
        cursor = cursorOf(page.last())
    }
}

/** `+00:00` would reach the query string as a raw `+`; UTC `Z` keeps microseconds and needs no escaping. */
internal fun keysetTimestamp(updatedAt: String): String = runCatching { OffsetDateTime.parse(updatedAt).toInstant().toString() }.getOrDefault(updatedAt)

/** Re-read window before the server-time marker, covering commit-order skew between concurrent transactions. */
internal const val USER_STATE_OVERLAP_MS = 5_000L

/** Latest server `synced_at` among [values]; null when none parses. The returned string is the server's own value. */
internal fun maxSyncedAt(values: List<String?>): String? =
    values
        .filterNotNull()
        .mapNotNull { value -> runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()?.let { it to value } }
        .maxByOrNull { it.first }
        ?.second

/** Lower bound for the next user-state pull; no marker means a full pull. */
internal fun userStatePullSince(marker: String?): String? =
    marker
        ?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
        ?.let { Instant.ofEpochMilli(maxOf(0L, it.toEpochMilli() - USER_STATE_OVERLAP_MS)).toString() }
