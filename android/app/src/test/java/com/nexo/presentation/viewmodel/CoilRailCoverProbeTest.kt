package com.nexo.presentation.viewmodel

import android.content.Context
import coil3.request.CachePolicy
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class CoilRailCoverProbeTest {
    @Test
    fun buildProbeRequest_disablesDiskAndMemoryCachesToAvoidDiskLruCacheContention() {
        val context = mockk<Context>(relaxed = true)
        val request =
            CoilRailCoverProbe.buildProbeRequest(
                context = context,
                url = "https://upload.wikimedia.org/wikipedia/commons/thumb/a/ab/Book.jpg/200px-Book.jpg",
            )

        assertEquals(CachePolicy.DISABLED, request.diskCachePolicy)
        assertEquals(CachePolicy.DISABLED, request.memoryCachePolicy)
    }

    @Test
    fun loads_capsGlobalConcurrencyToSemaphoreLimitWithoutDroppingValidCovers() =
        runTest {
            val active = AtomicInteger(0)
            val maxObserved = AtomicInteger(0)
            val probe =
                CoilRailCoverProbe(
                    maxConcurrency = 4,
                    requestTimeoutMs = 5_000L,
                    executeRequest = {
                        val now = active.incrementAndGet()
                        maxObserved.accumulateAndGet(now, ::maxOf)
                        delay(50L)
                        active.decrementAndGet()
                        true
                    },
                )

            val urls =
                List(20) { index ->
                    if (index % 2 == 0) {
                        "https://upload.wikimedia.org/wikipedia/commons/thumb/cover_$index.jpg"
                    } else {
                        "https://archive.org/services/img/ebook_$index"
                    }
                }
            val results = urls.map { url -> async { probe.loads(url) } }.awaitAll()

            assertTrue(results.all { it })
            assertTrue("Expected maxConcurrency <= 4, got ${maxObserved.get()}", maxObserved.get() <= 4)
            assertEquals(4, maxObserved.get())
        }

    @Test
    fun loads_timesOutHangingProbeInsidePermitWithoutBlockingQueuedColdCovers() =
        runTest {
            val probe =
                CoilRailCoverProbe(
                    maxConcurrency = 2,
                    requestTimeoutMs = 1_000L,
                    executeRequest = { url ->
                        if ("hang" in url) {
                            awaitCancellation()
                        }
                        delay(100L)
                        true
                    },
                )

            val hanging = async { probe.loads("https://slow.example/hang.jpg") }
            val wikimedia = async { probe.loads("https://upload.wikimedia.org/wikipedia/commons/ok.jpg") }
            val archive = async { probe.loads("https://archive.org/services/img/ok") }

            assertFalse(hanging.await())
            assertTrue(wikimedia.await())
            assertTrue(archive.await())
        }
}
