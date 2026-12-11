package com.nexo.domain.repository

import com.nexo.domain.model.TranslationHistoryEntry
import kotlinx.coroutines.flow.Flow

/**
 * Read model for the translation history shown in settings.
 *
 * Backed by the translation cache (see
 * [com.nexo.data.repository.RoomTranslationHistoryRepository] for why there is no
 * separate table). Implementations must never throw; an owner-less account reads
 * an empty list.
 */
interface TranslationHistoryRepository {
    /**
     * The active account's newest [limit] translations, newest first. Callers
     * page by raising [limit]; SQLite reads a negative limit as unbounded, so
     * implementations clamp it to at least 1.
     */
    fun history(limit: Int = DEFAULT_PAGE_SIZE): Flow<List<TranslationHistoryEntry>>

    companion object {
        const val DEFAULT_PAGE_SIZE: Int = 50
    }

    /** Forgets every translation this account looked up. No-op without an owner. */
    suspend fun clearHistory()
}
