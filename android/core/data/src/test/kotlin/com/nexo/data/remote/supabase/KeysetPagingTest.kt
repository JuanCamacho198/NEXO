package com.nexo.data.remote.supabase

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class KeysetPagingTest {
    private data class Row(
        val updatedAt: String,
        val id: String,
    )

    private val cursorOf: (Row) -> KeysetCursor = { KeysetCursor(it.updatedAt, it.id) }

    /** In-memory stand-in for `(updated_at, id) > cursor ORDER BY updated_at, id LIMIT n`. */
    private fun server(
        rows: List<Row>,
        pageSize: Int,
        calls: MutableList<KeysetCursor?>,
    ): suspend (KeysetCursor?) -> List<Row> =
        { cursor ->
            calls += cursor
            rows
                .sortedWith(compareBy({ it.updatedAt }, { it.id }))
                .filter { cursor == null || it.updatedAt > cursor.updatedAt || (it.updatedAt == cursor.updatedAt && it.id > cursor.id) }
                .take(pageSize)
        }

    @Test
    fun `pages return every row once, in order, including ties on updated_at across a page boundary`() =
        runTest {
            val t1 = "2026-12-08T10:00:00.000001Z"
            val t2 = "2026-12-08T10:00:00.000002Z"
            val rows = listOf(Row(t1, "a"), Row(t1, "b"), Row(t1, "c"), Row(t2, "a"), Row(t2, "d"))
            val calls = mutableListOf<KeysetCursor?>()

            val result = collectKeysetPages(2, cursorOf, server(rows, 2, calls))

            assertEquals(rows, result)
            assertEquals(listOf(null, KeysetCursor(t1, "b"), KeysetCursor(t2, "a")), calls)
        }

    @Test
    fun `a short first page stops after one request`() =
        runTest {
            val calls = mutableListOf<KeysetCursor?>()

            val result = collectKeysetPages(1000, cursorOf, server(listOf(Row("t", "x")), 1000, calls))

            assertEquals(listOf(Row("t", "x")), result)
            assertEquals(1, calls.size)
        }

    @Test
    fun `an exactly full last page costs one extra empty request`() =
        runTest {
            val rows = listOf(Row("t", "a"), Row("t", "b"))
            val calls = mutableListOf<KeysetCursor?>()

            val result = collectKeysetPages(2, cursorOf, server(rows, 2, calls))

            assertEquals(rows, result)
            assertEquals(2, calls.size)
        }

    @Test
    fun `cursor timestamps are sent as UTC Z with microseconds kept`() {
        assertEquals("2026-12-08T22:25:46.228103Z", keysetTimestamp("2026-12-08T22:25:46.228103+00:00"))
        assertEquals("2026-12-08T20:25:46.228103Z", keysetTimestamp("2026-12-08T22:25:46.228103+02:00"))
        assertEquals("not-a-date", keysetTimestamp("not-a-date"))
    }

    @Test
    fun `keyset by synced_at returns rows a slow client clock wrote below the cursor`() =
        runTest {
            val rows =
                listOf(
                    Row("2026-12-10T22:00:00Z", "a"),
                    Row("2026-12-10T22:00:05Z", "slow-clock-row"),
                    Row("2026-12-10T22:00:05Z", "b"),
                )
            val calls = mutableListOf<KeysetCursor?>()

            val result = collectKeysetPages(2, cursorOf, server(rows, 2, calls))

            assertEquals(rows.map { it.id }.sorted(), result.map { it.id }.sorted())
        }

    @Test
    fun `marker is the latest server synced_at with its own spelling`() {
        val marker = maxSyncedAt(listOf("2026-12-10T22:00:00.100+00:00", null, "2026-12-10T22:00:00.900Z", "2026-12-10T21:59:59Z"))

        assertEquals("2026-12-10T22:00:00.900Z", marker)
        assertEquals(null, maxSyncedAt(listOf(null, "not a date")))
    }

    @Test
    fun `no marker means a full pull and a marker re-reads five seconds`() {
        assertEquals(null, userStatePullSince(null))
        assertEquals("2026-12-10T22:04:55.500Z", userStatePullSince("2026-12-10T22:05:00.500Z"))
        assertEquals("1970-01-01T00:00:00Z", userStatePullSince("1970-01-01T00:00:01Z"))
    }

    private data class SyncedRow(
        val syncedAt: String,
        val updatedAt: String,
        val id: String,
    )

    @Test
    fun `reading data keyset pages by synced_at and ties on equal synced_at break by id`() =
        runTest {
            val s1 = "2026-12-11T10:00:00.000001Z"
            val s2 = "2026-12-11T10:00:00.000002Z"
            val rows =
                listOf(
                    SyncedRow(s1, "2026-12-11T09:59:00Z", "a"),
                    SyncedRow(s1, "2020-01-01T00:00:00Z", "b"),
                    SyncedRow(s1, "2030-01-01T00:00:00Z", "c"),
                    SyncedRow(s2, "2000-01-01T00:00:00Z", "a"),
                )
            val calls = mutableListOf<KeysetCursor?>()

            val result =
                collectKeysetPages(2, { KeysetCursor(it.syncedAt, it.id) }) { cursor ->
                    calls += cursor
                    rows
                        .sortedWith(compareBy({ it.syncedAt }, { it.id }))
                        .filter { cursor == null || it.syncedAt > cursor.updatedAt || (it.syncedAt == cursor.updatedAt && it.id > cursor.id) }
                        .take(2)
                }

            assertEquals(rows.sortedWith(compareBy({ it.syncedAt }, { it.id })), result)
            assertEquals(listOf(null, KeysetCursor(s1, "b"), KeysetCursor(s2, "a")), calls)
        }
}
