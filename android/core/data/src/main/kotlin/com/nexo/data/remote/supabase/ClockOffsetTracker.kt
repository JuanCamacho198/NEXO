package com.nexo.data.remote.supabase

import io.ktor.client.plugins.api.ClientPlugin
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.util.AttributeKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

fun interface ClockOffsetSampleStore {
    fun save(samples: List<Long>)
}

/**
 * How far this device's clock is from the server's, read from the HTTP `Date`
 * header of the Supabase responses the app already receives.
 *
 * Drives last-write-wins stamps ([serverNowMillis]): stamps stay client-side, but are shifted onto
 * the server's timeline so a wrong device clock cannot make a newer edit lose.
 */
class ClockOffsetTracker(
    private val deviceClock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var samples: List<Long> = emptyList()
    private var store: ClockOffsetSampleStore? = null
    private val _offsetMillis = MutableStateFlow<Long?>(null)

    /** Device minus server, in millis; positive when the device is ahead. Null until a response is seen. */
    val offsetMillis: StateFlow<Long?> = _offsetMillis.asStateFlow()

    /** Restores the samples of the last run so offline edits after a restart stay corrected. */
    fun restore(
        saved: List<Long>,
        store: ClockOffsetSampleStore,
    ) {
        synchronized(lock) {
            this.store = store
            if (samples.isEmpty()) {
                samples = saved.takeLast(SAMPLE_COUNT)
                _offsetMillis.value = median(samples)
            }
        }
    }

    /**
     * The server's `Date` was read somewhere between request start and response end, so the device
     * clock at that instant is taken as their midpoint. Slow round trips are too imprecise to use.
     */
    fun recordServerDate(
        dateHeader: String?,
        requestStartMillis: Long? = null,
    ) {
        val serverMillis = parseHttpDate(dateHeader) ?: return
        val responseEnd = deviceClock()
        val start = requestStartMillis ?: responseEnd
        if (responseEnd - start > MAX_SAMPLE_ROUND_TRIP_MS) return
        val midpoint = start + (responseEnd - start) / 2
        synchronized(lock) {
            samples = (samples + (midpoint - serverMillis)).takeLast(SAMPLE_COUNT)
            _offsetMillis.value = median(samples)
            store?.save(samples)
        }
    }

    /** What to add to the device clock to get server time; 0 while unknown. */
    fun serverOffsetMillis(): Long = -(_offsetMillis.value ?: 0L)

    /** The one source of last-write-wins stamps: device time shifted onto the server's timeline. */
    fun serverNowMillis(): Long = deviceClock() + serverOffsetMillis()

    /** Ktor plugin that feeds every response's `Date` header into [recordServerDate]. */
    fun ktorPlugin(): ClientPlugin<Unit> =
        createClientPlugin("ClockOffsetTracker") {
            onRequest { request, _ -> request.attributes.put(RequestStartKey, deviceClock()) }
            onResponse { response ->
                recordServerDate(
                    response.headers[HttpHeaders.Date],
                    response.call.request.attributes
                        .getOrNull(RequestStartKey),
                )
            }
        }

    companion object {
        /** The `Date` header has 1 s resolution plus network latency; two minutes clears both. */
        const val WARN_THRESHOLD_MS: Long = 2 * 60 * 1000L
        const val MAX_SAMPLE_ROUND_TRIP_MS: Long = 5000L
        const val SAMPLE_COUNT: Int = 5
        private val RequestStartKey = AttributeKey<Long>("ClockOffsetRequestStart")

        private fun median(values: List<Long>): Long? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else Math.round((sorted[mid - 1] + sorted[mid]) / 2.0)
        }

        fun isClockOff(offsetMillis: Long?): Boolean = offsetMillis != null && abs(offsetMillis) > WARN_THRESHOLD_MS

        fun parseHttpDate(value: String?): Long? =
            value?.let {
                runCatching {
                    ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                }.getOrNull()
            }
    }
}
