package com.nexo.domain.repository

import com.nexo.domain.dictionary.ReviewRating
import com.nexo.domain.model.DictionaryWord
import kotlinx.coroutines.flow.Flow

interface DictionaryRepository {
    fun observeAll(userId: String): Flow<List<DictionaryWord>>

    fun search(
        query: String,
        userId: String,
    ): Flow<List<DictionaryWord>>

    /**
     * Creates the full row. The user-authored fields and the six evidence fields are all
     * optional; Android's reader path passes none of them (there is no Android capture path).
     */
    suspend fun save(
        word: String,
        userId: String,
        definition: String? = null,
        partOfSpeech: String? = null,
        phonetic: String? = null,
        example: String? = null,
        quote: String? = null,
        sourceBookId: String? = null,
        sourceBookTitle: String? = null,
        sourceBookAuthor: String? = null,
        sourceChapter: String? = null,
        sourceLocator: String? = null,
        translation: String? = null,
        imageUrl: String? = null,
        imageAttribution: String? = null,
    ): Result<DictionaryWord>

    /** Rewrites the user-authored fields; the six evidence columns are not addressable here. */
    suspend fun updateUserFields(
        wordId: String,
        userId: String,
        definition: String?,
        partOfSpeech: String?,
        phonetic: String?,
        example: String?,
        translation: String? = null,
    ): Result<DictionaryWord>

    /**
     * Applies a Leitner SRS [rating] to [wordId], updates local persistence and LWW clock,
     * and pushes the updated entry to remote sync.
     */
    suspend fun recordReview(
        wordId: String,
        userId: String,
        rating: ReviewRating,
    ): Result<DictionaryWord>

    /**
     * Updates or clears the visual mnemonic image (`imageUrl` and `imageAttribution`)
     * for [wordId], advances the LWW clock, and pushes to remote sync.
     */
    suspend fun updateImage(
        wordId: String,
        userId: String,
        imageUrl: String?,
        imageAttribution: String?,
    ): Result<DictionaryWord>

    suspend fun delete(
        wordId: String,
        userId: String,
    )

    suspend fun exists(
        word: String,
        userId: String,
    ): Boolean
}
