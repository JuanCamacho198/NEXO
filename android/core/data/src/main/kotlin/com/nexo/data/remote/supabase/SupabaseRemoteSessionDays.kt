package com.nexo.data.remote.supabase

import com.nexo.data.sync.RemoteSessionDays
import com.nexo.data.sync.SessionDay
import com.nexo.domain.model.ReadingDay
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Reads the account's sessions from Supabase for the streak.
 *
 * `date` holds 00:00 UTC of the writer's local day (the reading-day contract),
 * so its date part is the reading day whatever the writer's zone. A row whose
 * date cannot be read is skipped rather than guessed.
 */
class SupabaseRemoteSessionDays(
    private val dataSource: SupabaseProgressDataSource,
    private val lookbackDays: Long = DEFAULT_LOOKBACK_DAYS,
) : RemoteSessionDays {
    override suspend fun fetch(userId: String): List<SessionDay> {
        if (userId.isBlank()) return emptyList()
        val since = LocalDate.now(ZoneOffset.UTC).minusDays(lookbackDays).toString()
        return dataSource.listSessionDays(userId, since).mapNotNull { row ->
            val day = runCatching { LocalDate.parse(row.date.take(ISO_DATE_LENGTH)) }.getOrNull() ?: return@mapNotNull null
            SessionDay(id = row.id, dayKey = ReadingDay.dayKey(day), minutes = row.durationMinutes)
        }
    }

    private companion object {
        /** A year and a bit: enough for any streak worth showing, small enough to fetch. */
        const val DEFAULT_LOOKBACK_DAYS = 400L
        const val ISO_DATE_LENGTH = 10
    }
}
