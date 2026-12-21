package com.nexo.domain.model

data class DictionaryWord(
    val id: String,
    val word: String,
    val addedAtEpochMillis: Long,
    val definition: String? = null,
    val partOfSpeech: String? = null,
    val phonetic: String? = null,
    val example: String? = null,
    val quote: String? = null,
    val sourceBookId: String? = null,
    val sourceBookTitle: String? = null,
    val sourceBookAuthor: String? = null,
    val sourceChapter: String? = null,
    val sourceLocator: String? = null,
    val translation: String? = null,
    val srsStage: Int = 0,
    val nextReviewAtEpochMillis: Long? = null,
    val lastReviewedAtEpochMillis: Long? = null,
    val imageUrl: String? = null,
    val imageAttribution: String? = null,
)
