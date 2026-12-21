package com.nexo.domain.dictionary

/**
 * A visual mnemonic candidate returned by [DictionaryImageSearchRepository].
 */
data class DictionaryImageCandidate(
    val url: String,
    val thumbnailUrl: String,
    val title: String,
    val attribution: String,
)

/**
 * Searches public Wikimedia sources (Wikipedia REST summary + Wikimedia Commons)
 * for visual mnemonic images matching a dictionary word or phrase.
 */
interface DictionaryImageSearchRepository {
    suspend fun search(
        query: String,
        language: String = "es",
    ): Result<List<DictionaryImageCandidate>>
}
