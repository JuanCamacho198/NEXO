package com.nexo.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * Gives books saved with no owner (`user_id = ''`) to an account.
 *
 * A Discover download made while no account was active wrote its row with an
 * empty owner, which no owner-filtered query matches, so the book never showed
 * up. Adoption hands those rows, and the local rows hanging off them, to the
 * account that becomes active. Rows that already have an owner are never read
 * or written.
 */
@Dao
interface OrphanBookDao {
    /** Returns how many books were adopted; 0 once there is nothing left. */
    @Transaction
    suspend fun adoptOrphans(userId: String): Int {
        if (userId.isBlank()) return 0
        adoptProgress(userId)
        adoptHighlights(userId)
        adoptBookmarks(userId)
        adoptReadingSessions(userId)
        adoptFileMappings(userId)
        adoptBookOutbox(userId)
        return adoptBooks(userId)
    }

    // OR IGNORE: progress is unique per (user_id, book_id); a clash keeps the
    // account's own row and leaves the orphan one invisible, as it already was.
    @Query(
        "UPDATE OR IGNORE reading_progress SET user_id = :userId " +
            "WHERE user_id = '' AND book_id IN (SELECT id FROM books WHERE user_id = '')",
    )
    suspend fun adoptProgress(userId: String)

    @Query(
        "UPDATE highlights SET user_id = :userId " +
            "WHERE user_id = '' AND book_id IN (SELECT id FROM books WHERE user_id = '')",
    )
    suspend fun adoptHighlights(userId: String)

    @Query(
        "UPDATE bookmarks SET user_id = :userId " +
            "WHERE user_id = '' AND book_id IN (SELECT id FROM books WHERE user_id = '')",
    )
    suspend fun adoptBookmarks(userId: String)

    @Query(
        "UPDATE reading_sessions SET user_id = :userId " +
            "WHERE user_id = '' AND book_id IN (SELECT id FROM books WHERE user_id = '')",
    )
    suspend fun adoptReadingSessions(userId: String)

    @Query(
        "UPDATE sync_file_mappings SET user_id = :userId " +
            "WHERE user_id = '' AND book_id IN (SELECT id FROM books WHERE user_id = '')",
    )
    suspend fun adoptFileMappings(userId: String)

    @Query(
        "UPDATE sync_outbox SET user_id = :userId " +
            "WHERE user_id = '' AND entity_type = 'BOOK' " +
            "AND entity_id IN (SELECT id FROM books WHERE user_id = '')",
    )
    suspend fun adoptBookOutbox(userId: String)

    @Query("UPDATE books SET user_id = :userId WHERE user_id = ''")
    suspend fun adoptBooks(userId: String): Int
}
