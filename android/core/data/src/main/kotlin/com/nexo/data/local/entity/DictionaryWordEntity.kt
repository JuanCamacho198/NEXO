package com.nexo.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "dictionary_words",
    indices = [
        Index(value = ["user_id"]),
        // Backs the DAO's prefix `search()`: its range stays on
        // `word_normalized`, and a composite index leading with `user_id` was
        // measured to fall back to a full table scan there.
        Index(value = ["word_normalized"]),
        // (user_id, normalized word) is the dictionary's natural key on every
        // store: Supabase declares `unique (user_id, normalized_word)` and Rust
        // creates `CREATE UNIQUE INDEX idx_dict_user_norm`. Without the same
        // constraint here Android can persist a duplicate the remote upsert
        // then rejects.
        Index(value = ["user_id", "word_normalized"], unique = true),
    ],
)
data class DictionaryWordEntity(
    @PrimaryKey
    val id: String,
    val word: String,
    val addedAtEpochMillis: Long,
    @ColumnInfo(name = "definition")
    val definition: String? = null,
    @ColumnInfo(name = "part_of_speech")
    val partOfSpeech: String? = null,
    @ColumnInfo(name = "phonetic")
    val phonetic: String? = null,
    @ColumnInfo(name = "example")
    val example: String? = null,
    @ColumnInfo(name = "quote")
    val quote: String? = null,
    @ColumnInfo(name = "source_book_id")
    val sourceBookId: String? = null,
    @ColumnInfo(name = "source_book_title")
    val sourceBookTitle: String? = null,
    @ColumnInfo(name = "source_book_author")
    val sourceBookAuthor: String? = null,
    @ColumnInfo(name = "source_chapter")
    val sourceChapter: String? = null,
    @ColumnInfo(name = "source_locator")
    val sourceLocator: String? = null,
    /**
     * Local LWW write clock (FR-09). Distinct from [addedAtEpochMillis], which
     * means "when the word was first added" and drives list ordering/date
     * display. An edit advances this value; dictionary sync compares the remote
     * `updated_at` against it so an older remote row can never clobber a newer
     * local edit.
     */
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long = 0L,
    /**
     * Indexed natural key (FR-11): the shared [com.nexo.data.local.DictionaryNormalizer]
     * form of [word] (trim, lowercase, NFD, strip combining marks). It backs the
     * `exists()` equality lookup and the prefix search without touching [word].
     * Written through `DictionaryWordDao.insert`, which normalizes on the way in;
     * pre-existing rows are backfilled by the v30→v31 migration.
     */
    @ColumnInfo(name = "word_normalized")
    val wordNormalized: String = "",
    @ColumnInfo(name = "user_id")
    val userId: String = "",
    @ColumnInfo(name = "translation")
    val translation: String? = null,
    @ColumnInfo(name = "srs_stage", defaultValue = "0")
    val srsStage: Int = 0,
    @ColumnInfo(name = "next_review_at_epoch_millis")
    val nextReviewAtEpochMillis: Long? = null,
    @ColumnInfo(name = "last_reviewed_at_epoch_millis")
    val lastReviewedAtEpochMillis: Long? = null,
    @ColumnInfo(name = "image_url")
    val imageUrl: String? = null,
    @ColumnInfo(name = "image_attribution")
    val imageAttribution: String? = null,
)
