package com.nexo.data.remote.supabase

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockOffsetTrackerTest {
    @Test
    fun offsetIsDeviceMinusServer_positiveWhenTheDeviceIsAhead() {
        val tracker = ClockOffsetTracker(deviceClock = { SERVER_MILLIS + 5 * MINUTE })

        tracker.recordServerDate(SERVER_DATE)

        assertEquals(5 * MINUTE, tracker.offsetMillis.value)
    }

    @Test
    fun offsetIsNegativeWhenTheDeviceIsBehind() {
        val tracker = ClockOffsetTracker(deviceClock = { SERVER_MILLIS - 3 * MINUTE })

        tracker.recordServerDate(SERVER_DATE)

        assertEquals(-3 * MINUTE, tracker.offsetMillis.value)
    }

    @Test
    fun offsetStaysUnknownWithoutAUsableDateHeader() {
        val tracker = ClockOffsetTracker(deviceClock = { SERVER_MILLIS })

        tracker.recordServerDate(null)
        tracker.recordServerDate("not a date")

        assertNull(tracker.offsetMillis.value)
    }

    @Test
    fun parsesTheRfc1123FormatServersSend() {
        assertEquals(SERVER_MILLIS, ClockOffsetTracker.parseHttpDate(SERVER_DATE))
    }

    @Test
    fun warnsOnlyPastTwoMinutesEitherWay_andNeverWhenUnknown() {
        assertFalse(ClockOffsetTracker.isClockOff(null))
        assertFalse(ClockOffsetTracker.isClockOff(0L))
        assertFalse(ClockOffsetTracker.isClockOff(2 * MINUTE))
        assertFalse(ClockOffsetTracker.isClockOff(-2 * MINUTE))
        assertTrue(ClockOffsetTracker.isClockOff(2 * MINUTE + 1))
        assertTrue(ClockOffsetTracker.isClockOff(-2 * MINUTE - 1))
    }

    @Test
    fun ktorPluginRecordsTheDateHeaderOfEveryResponse() =
        runTest {
            val tracker = ClockOffsetTracker(deviceClock = { SERVER_MILLIS + 10 * MINUTE })
            val client =
                HttpClient(MockEngine { respond("", HttpStatusCode.OK, headersOf(HttpHeaders.Date, SERVER_DATE)) }) {
                    install(tracker.ktorPlugin())
                }

            client.get("https://example.supabase.co/rest/v1/books")

            assertEquals(10 * MINUTE, tracker.offsetMillis.value)
        }

    @Test
    fun offsetUsesTheRoundTripMidpoint() {
        var device = SERVER_MILLIS - 5 * MINUTE
        val tracker = ClockOffsetTracker(deviceClock = { device })
        val start = device
        device += 2_000L

        tracker.recordServerDate(SERVER_DATE, start)

        assertEquals(-5 * MINUTE + 1_000L, tracker.offsetMillis.value)
    }

    @Test
    fun slowRoundTripsAreDropped() {
        var device = SERVER_MILLIS
        val tracker = ClockOffsetTracker(deviceClock = { device })
        val start = device
        device += ClockOffsetTracker.MAX_SAMPLE_ROUND_TRIP_MS + 1

        tracker.recordServerDate(SERVER_DATE, start)

        assertNull(tracker.offsetMillis.value)
    }

    @Test
    fun estimateIsTheMedianOfTheLastFiveSamples() {
        var device = 0L
        val tracker = ClockOffsetTracker(deviceClock = { device })
        listOf(1_000L, 2_000L, 90_000L, 3_000L, 4_000L, 5_000L).forEach {
            device = SERVER_MILLIS + it
            tracker.recordServerDate(SERVER_DATE)
        }

        assertEquals(4_000L, tracker.offsetMillis.value)
    }

    @Test
    fun savedSamplesSurviveARestart() {
        var saved: List<Long> = emptyList()
        val first = ClockOffsetTracker(deviceClock = { SERVER_MILLIS - 5 * MINUTE })
        first.restore(emptyList()) { saved = it }
        first.recordServerDate(SERVER_DATE)

        val restarted = ClockOffsetTracker(deviceClock = { SERVER_MILLIS - 5 * MINUTE })
        restarted.restore(saved) { }

        assertEquals(-5 * MINUTE, restarted.offsetMillis.value)
        assertEquals(SERVER_MILLIS, restarted.serverNowMillis())
    }

    @Test
    fun serverNowIsDeviceTimePlusOffset_andPlainDeviceTimeWhenUnknown() {
        var device = SERVER_MILLIS - 5 * MINUTE
        val tracker = ClockOffsetTracker(deviceClock = { device })
        assertEquals(device, tracker.serverNowMillis())

        tracker.recordServerDate(SERVER_DATE)
        device += 60_000L

        assertEquals(SERVER_MILLIS + 60_000L, tracker.serverNowMillis())
    }

    private companion object {
        const val MINUTE = 60_000L
        const val SERVER_DATE = "Sat, 05 Dec 2026 14:00:00 GMT"
        const val SERVER_MILLIS = 1_796_479_200_000L
    }
}
