package com.nexo.data.local.model

import androidx.room.ColumnInfo

/** One stored reading session reduced to what a streak needs: its id, day and minutes. */
data class SessionDayRow(
    val id: String,
    @ColumnInfo(name = "date")
    val dateEpochMillis: Long,
    @ColumnInfo(name = "duration_minutes")
    val durationMinutes: Int,
)
