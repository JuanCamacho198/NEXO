package com.nexo.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Whispersync pairing: one EPUB book from the library linked to one audiobook
 * book. Both foreign keys cascade on delete so removing either side cleans up
 * the link automatically.
 */
@Entity(
    tableName = "audiobook_epub_links",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["audiobook_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["epub_book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["epub_book_id"])],
)
data class AudiobookEpubLinkEntity(
    @PrimaryKey
    @ColumnInfo(name = "audiobook_id")
    val audiobookId: String,
    @ColumnInfo(name = "epub_book_id")
    val epubBookId: String,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
)
