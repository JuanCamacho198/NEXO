package com.nexo.debug

import io.sentry.SentryEvent
import io.sentry.protocol.Mechanism
import io.sentry.protocol.SentryException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentryCrashLinkTest {
    private fun eventWithMechanismHandled(handled: Boolean): SentryEvent =
        SentryEvent().apply {
            exceptions =
                listOf(
                    SentryException().apply {
                        mechanism = Mechanism().apply { isHandled = handled }
                    },
                )
        }

    @Test
    fun unhandledEvent_recordsItsEventId() {
        val event = eventWithMechanismHandled(handled = false)
        val recorded = mutableListOf<String>()

        SentryCrashLink.recordIfCrash(event) { recorded += it }

        assertEquals(listOf(event.eventId.toString()), recorded)
    }

    @Test
    fun handledEvent_isNotRecorded() {
        val recorded = mutableListOf<String>()

        SentryCrashLink.recordIfCrash(eventWithMechanismHandled(handled = true)) { recorded += it }
        SentryCrashLink.recordIfCrash(SentryEvent()) { recorded += it }

        assertTrue(recorded.isEmpty())
    }

    @Test
    fun environment_separatesEmulatorReleaseFromRealDevices() {
        assertEquals("development", SentryEnvironment.resolve(isDebug = true, isEmulator = true))
        assertEquals("development", SentryEnvironment.resolve(isDebug = true, isEmulator = false))
        assertEquals("emulator", SentryEnvironment.resolve(isDebug = false, isEmulator = true))
        assertEquals("production", SentryEnvironment.resolve(isDebug = false, isEmulator = false))
    }
}
