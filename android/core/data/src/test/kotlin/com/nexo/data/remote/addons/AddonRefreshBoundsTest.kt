package com.nexo.data.remote.addons

import com.nexo.data.local.dao.AddonDao
import com.nexo.data.local.entity.AddonEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

private class MemoryAddonDao(
    rows: List<AddonEntity>,
) : AddonDao {
    val rows = rows.toMutableList()

    override suspend fun getAll(): List<AddonEntity> = rows.toList()

    override suspend fun getById(id: String): AddonEntity? = rows.firstOrNull { it.id == id }

    override suspend fun getByUrl(url: String): AddonEntity? = rows.firstOrNull { it.url == url }

    override suspend fun upsert(addon: AddonEntity) {
        val index = rows.indexOfFirst { it.id == addon.id }
        if (index >= 0) rows[index] = addon else rows.add(addon)
    }

    override suspend fun setEnabled(
        id: String,
        enabled: Boolean,
    ) {
        val index = rows.indexOfFirst { it.id == id }
        if (index >= 0) rows[index] = rows[index].copy(enabled = enabled)
    }

    override suspend fun delete(id: String) {
        rows.removeAll { it.id == id }
    }
}

private fun refreshRow(index: Int): AddonEntity {
    val url = "https://addon$index.example.com/manifest.json"
    return AddonEntity(
        id = AddonId.fromUrl(url),
        url = url,
        manifestJson = refreshManifest("1.0.0"),
        enabled = true,
        addedAt = index.toLong(),
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
class AddonRefreshBoundsTest {
    @Test
    fun `manifest refresh runs at most three requests concurrently`() =
        runTest {
            val dao = MemoryAddonDao((1..6).map(::refreshRow))
            val gate = CompletableDeferred<Unit>()
            val active = AtomicInteger(0)
            var peak = 0
            val transport =
                object : AddonHttpTransport {
                    override suspend fun fetch(
                        url: String,
                        ifNoneMatch: String?,
                    ): AddonResource {
                        val current = active.incrementAndGet()
                        synchronized(active) { peak = maxOf(peak, current) }
                        try {
                            gate.await()
                            return AddonResource(304, null, ByteArray(0))
                        } finally {
                            active.decrementAndGet()
                        }
                    }
                }
            val registry = AddonRegistry(dao, transport, now = { 1_000L })

            val job = launch { registry.refreshManifests(force = true) }
            runCurrent()
            assertEquals(3, peak)

            gate.complete(Unit)
            advanceUntilIdle()
            assertTrue(job.isCompleted)
            assertEquals(6, dao.rows.count { it.manifestCheckedAt == 1_000L && it.lastOkAt == 1_000L })
        }

    @Test
    fun `a manifest request past the deadline records timeout health and keeps the row`() =
        runTest {
            val dao = MemoryAddonDao(listOf(refreshRow(1)))
            val transport =
                object : AddonHttpTransport {
                    override suspend fun fetch(
                        url: String,
                        ifNoneMatch: String?,
                    ): AddonResource {
                        delay(ADDON_MANIFEST_REFRESH_TIMEOUT_MS + 1_000)
                        return AddonResource(304, null, ByteArray(0))
                    }
                }
            val registry = AddonRegistry(dao, transport, now = { 1_000L })

            val summary = registry.refreshManifests(force = true)

            assertEquals(
                AddonRefreshSummary(total = 1, attempted = 1, updated = 0, notModified = 0, failed = 1, skipped = 0),
                summary,
            )
            val stored = dao.rows.single()
            assertEquals(AddonHealthCodes.TIMEOUT, stored.lastErrorCode)
            assertEquals(1_000L, stored.lastErrorAt)
            assertEquals(refreshManifest("1.0.0"), stored.manifestJson)
        }
}
