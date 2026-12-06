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

    private companion object {
        const val MINUTE = 60_000L
        const val SERVER_DATE = "Sat, 05 Dec 2026 14:00:00 GMT"
        const val SERVER_MILLIS = 1_796_479_200_000L
    }
}
