package com.nexo.data.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountReadingDaysTest {
    private val day1 = 1_000L
    private val day2 = 2_000L

    @Test
    fun merge_sumsOtherDevicesSessionsIntoTheSameDay() {
        val local = listOf(SessionDay("phone-1", day1, 10))
        val remote = listOf(SessionDay("phone-1", day1, 10), SessionDay("desktop-1", day1, 12), SessionDay("desktop-2", day2, 5))

        val days = mergeSessionDays(local, remote).associate { it.dateEpochMillis to it.minutesRead }

        // phone-1 is on both sides and counts once.
        assertEquals(mapOf(day1 to 22, day2 to 5), days)
    }

    @Test
    fun merge_keepsLocalSessionsTheCloudHasNotReceivedYet() {
        val days = mergeSessionDays(listOf(SessionDay("offline-1", day2, 7)), emptyList())

        assertEquals(7, days.single().minutesRead)
    }

    @Test
    fun cache_servesTheSameAnswerWithinItsLifetime() =
        runBlocking {
            var calls = 0
            var now = 0L
            val cache =
                CachedRemoteSessionDays({
                    calls++
                    listOf(SessionDay("a", day1, 1))
                }, ttlMillis = 100, clock = { now })

            now = 10
            cache.fetch("u")
            now = 50
            cache.fetch("u")
            assertEquals(1, calls)
            now = 200
            cache.fetch("u")
            assertEquals(2, calls)
        }

    @Test
    fun cache_keepsTheLastGoodAnswerWhenTheCloudFails() =
        runBlocking {
            var fail = false
            var now = 1L
            val cache =
                CachedRemoteSessionDays(
                    { if (fail) error("offline") else listOf(SessionDay("a", day1, 3)) },
                    ttlMillis = 10,
                    clock = { now },
                )
            cache.fetch("u")
            fail = true
            now = 100

            assertEquals(listOf(SessionDay("a", day1, 3)), cache.fetch("u"))
        }

    @Test
    fun cache_neverServesOneAccountsSessionsToAnother() =
        runBlocking {
            val cache = CachedRemoteSessionDays({ userId -> listOf(SessionDay(userId, day1, 1)) }, clock = { 5L })

            cache.fetch("alice")

            assertEquals("bob", cache.fetch("bob").single().id)
        }
}
