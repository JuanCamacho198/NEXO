package com.nexo.data.remote.supabase

import io.ktor.client.plugins.api.ClientPlugin
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/**
 * How far this device's clock is from the server's, read from the HTTP `Date`
 * header of the Supabase responses the app already receives.
 *
 * Detection only: last-write-wins still compares device timestamps, so a clock
 * running ahead lets older edits win. Nothing here adjusts a timestamp.
 */
class ClockOffsetTracker(
    private val deviceClock: () -> Long = System::currentTimeMillis,
) {
    private val _offsetMillis = MutableStateFlow<Long?>(null)

    /** Device minus server, in millis; positive when the device is ahead. Null until a response is seen. */
    val offsetMillis: StateFlow<Long?> = _offsetMillis.asStateFlow()

    fun recordServerDate(dateHeader: String?) {
        val serverMillis = parseHttpDate(dateHeader) ?: return
        _offsetMillis.value = deviceClock() - serverMillis
    }

    /** Ktor plugin that feeds every response's `Date` header into [recordServerDate]. */
    fun ktorPlugin(): ClientPlugin<Unit> =
        createClientPlugin("ClockOffsetTracker") {
            onResponse { response -> recordServerDate(response.headers[HttpHeaders.Date]) }
        }

    companion object {
        /** The `Date` header has 1 s resolution plus network latency; two minutes clears both. */
        const val WARN_THRESHOLD_MS: Long = 2 * 60 * 1000L

        fun isClockOff(offsetMillis: Long?): Boolean = offsetMillis != null && abs(offsetMillis) > WARN_THRESHOLD_MS

        fun parseHttpDate(value: String?): Long? =
            value?.let {
                runCatching {
                    ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                }.getOrNull()
            }
    }
}
