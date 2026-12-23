package com.nexo.presentation.feature.audiobook

import com.nexo.data.remote.supabase.SupabaseProgressSync
import com.nexo.data.sync.AudiobookProgressRow

class SupabaseAudiobookRemoteProgressSource(
    private val sync: SupabaseProgressSync,
) : AudiobookRemoteProgressSource {
    override suspend fun fetch(bookId: String): AudiobookProgressRow? =
        sync.fetchRemoteProgressRow(bookId)?.let { row ->
            AudiobookProgressRow(
                cfiLocation = row.cfiLocation,
                updatedAt = row.updatedAt,
            )
        }
}
