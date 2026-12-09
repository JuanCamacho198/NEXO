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
}
