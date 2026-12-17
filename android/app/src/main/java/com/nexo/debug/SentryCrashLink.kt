package com.nexo.debug

import io.sentry.SentryEvent

/**
 * Links a crash reported by Sentry's own uncaught-exception handler to the
 * next-launch feedback sheet. Runs from beforeSend, which is the first place
 * the event id of an unhandled crash is known.
 */
object SentryCrashLink {
    fun recordIfCrash(
        event: SentryEvent,
        record: (String) -> Unit,
    ) {
        if (event.isCrashed) record(event.eventId.toString())
    }
}
