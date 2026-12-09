package com.nexo.data.remote.supabase

import java.time.OffsetDateTime

/** Last row seen by a keyset page, ordered by (updated_at, id). */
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
