package com.nexo.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.nexo.data.local.entity.AudiobookEpubLinkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AudiobookEpubLinkDao {
    @Query("SELECT * FROM audiobook_epub_links WHERE audiobook_id = :audiobookId LIMIT 1")
    suspend fun getLink(audiobookId: String): AudiobookEpubLinkEntity?

    @Query("SELECT * FROM audiobook_epub_links WHERE audiobook_id = :audiobookId LIMIT 1")
    fun observeLink(audiobookId: String): Flow<AudiobookEpubLinkEntity?>

    @Upsert
    suspend fun upsert(link: AudiobookEpubLinkEntity)

    @Query("DELETE FROM audiobook_epub_links WHERE audiobook_id = :audiobookId")
    suspend fun deleteLink(audiobookId: String)
}
