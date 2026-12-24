package com.nexo.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.nexo.data.local.entity.AudiobookTrackEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AudiobookTrackDao {
    @Query("SELECT * FROM audiobook_tracks WHERE book_id = :bookId ORDER BY track_index ASC")
    suspend fun getTracksForBook(bookId: String): List<AudiobookTrackEntity>

    @Query("SELECT * FROM audiobook_tracks WHERE book_id = :bookId ORDER BY track_index ASC")
    fun observeTracksForBook(bookId: String): Flow<List<AudiobookTrackEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracks(tracks: List<AudiobookTrackEntity>)

    @Query("DELETE FROM audiobook_tracks WHERE book_id = :bookId")
    suspend fun deleteTracksForBook(bookId: String)

    @Transaction
    suspend fun replaceTracksForBook(
        bookId: String,
        tracks: List<AudiobookTrackEntity>,
    ) {
        deleteTracksForBook(bookId)
        insertTracks(tracks)
    }
}
