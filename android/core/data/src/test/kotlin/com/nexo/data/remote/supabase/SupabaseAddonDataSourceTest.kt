package com.nexo.data.remote.supabase

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SupabaseAddonDataSourceTest {
    private fun row(
        index: Int,
        syncedAt: String = "synced-$index",
    ) = RemoteAddonRow(
        addonId = "addon-$index",
        updatedAt = "2026-12-16T10:00:00Z",
        syncedAt = syncedAt,
    )

    @Test
    fun `fetchChangesSince pages 500 rows per keyset and stops on a short page`() =
        runBlocking {
            val requests = mutableListOf<Triple<String?, KeysetCursor?, Int>>()
            val dataSource =
                SupabaseAddonDataSource(
                    pageFetcher = { _, sinceIso, cursor, limit ->
                        requests.add(Triple(sinceIso, cursor, limit))
                        when (requests.size) {
                            1 -> (0 until 500).map { row(it) }
                            else -> listOf(row(500))
                        }
                    },
                )

            val changes = dataSource.fetchChangesSince("user-1", "2026-12-16T00:00:00Z")

            assertEquals(501, changes.rows.size)
            assertEquals(2, requests.size)
            assertEquals("2026-12-16T00:00:00Z", requests[0].first)
            assertNull(requests[0].second)
            assertEquals(500, requests[0].third)
            assertEquals("synced-499", requests[1].second?.updatedAt)
            assertEquals("addon-499", requests[1].second?.id)
            assertEquals(500, requests[1].third)
        }
}
