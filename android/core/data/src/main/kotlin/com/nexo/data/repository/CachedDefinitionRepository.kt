package com.nexo.data.repository

import com.nexo.data.local.DefinitionCacheKey
import com.nexo.data.local.DictionaryNormalizer
import com.nexo.data.local.dao.DefinitionCacheDao
import com.nexo.data.local.entity.DefinitionCacheEntity
import com.nexo.domain.connectivity.AlwaysOnlineConnectivityObserver
import com.nexo.domain.connectivity.ConnectivityObserver
import com.nexo.domain.definition.DefinitionRequest
import com.nexo.domain.definition.DefinitionResult
import com.nexo.domain.repository.DefinitionRepository
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Cache-first definition lookup, scoped to the active account.
 *
 * Reads the local `definition_cache` for an exact `(owner, readerLanguage,
 * wordLanguage, word)` hit and only drives the cascade on a miss; a real result
 * is written back so the next selection is free (and offline). The owner comes
 * from [ActiveUserProvider] and is resolved at call time, never captured.
 *
 * ## The anonymous path (decision D5)
 *
 * When [ActiveUserProvider.currentUserId] is `null` the repository is
 * read-only: nothing is read (nothing could match an empty owner anyway) and
 * nothing is stored. An anonymous lookup still works — it just is not
 * remembered, and it cannot observe another account's cached lookups.
 *
 * ## What is NOT cached, and why
 *
 * - **An empty result.** "No definition" is a statement about the network that
 *   day, not about the word; pinning it would trap the word forever. Handled in
 *   [DefinitionCacheCodec.encode], which returns `null` for it — so the ODD's
 *   rule lives with the DTO it protects rather than being re-decided here.
 * - **A failure.** Same reason: the service was down, the word was not absent.
 *
 * ## Offline
 *
 * The cache is read before the network, so a hit while [connectivity] reports
 * offline is marked [DefinitionResult.savedOffline] for the panel's "Saved
 * offline" label. A miss while offline reaches the cascade, which reports
 * [com.nexo.domain.definition.DefinitionErrorCode.NETWORK]; the panel turns that
 * into the "not saved yet" message.
 *
 * Retention is least-recently-used: a hit refreshes the row's `last_used_at`
 * and every write sweeps the account down to [MAX_CACHED_DEFINITIONS_PER_USER].
 *
 * ## The personal dictionary is untouched
 *
 * This decorator only reads and writes `definition_cache`. It never touches
 * `dictionary_words`: a lookup is read-only, and an explicit "add to my
 * dictionary" action is the only writer (ODD invariant 3).
 *
 * Room I/O runs on [ioDispatcher]; the delegate inherits it too, so a cache
 * write and a cascade miss share one off-main hop. The repository never throws
 * — [DefinitionRepository] implementations are total.
 */
class CachedDefinitionRepository(
    private val delegate: DefinitionRepository,
    private val cacheDao: DefinitionCacheDao,
    private val activeUser: ActiveUserProvider,
    private val connectivity: ConnectivityObserver = AlwaysOnlineConnectivityObserver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) : DefinitionRepository {
    override suspend fun define(request: DefinitionRequest): DefinitionResult {
        val word = request.word.trim()
        val owner = activeUser.currentUserId()
        val normalized = DictionaryNormalizer.normalize(word)
        val key =
            owner?.let {
                DefinitionCacheKey.of(
                    owner = it,
                    readerLanguage = request.readerLanguage,
                    wordLanguage = request.wordLanguage.wordLanguage,
                    wordNormalized = normalized,
                )
            }

        if (owner != null && key != null) {
            cachedOrNull(owner, key)?.let { return it.copy(savedOffline = !connectivity.current()) }
        }

        val fresh = delegate.define(request)

        // Anonymous path writes nothing; an empty or failed result writes
        // nothing either (the codec returns null for both).
        if (owner != null && key != null) {
            store(owner, key, word, normalized, request, fresh)
        }
        return fresh
    }

    /**
     * Caps the cache for the active account at [MAX_CACHED_DEFINITIONS_PER_USER]
     * rows, least recently used first. A row limit rather than a day-based cutoff, matching
     * the translation cache: a predictable ceiling on disk, not a punishment for
     * a heavy week.
     *
     * The anonymous path owns no cache, so it does nothing. Never throws.
     */
    suspend fun pruneCache(): Int =
        withContext(ioDispatcher) {
            val owner = activeUser.currentUserId() ?: return@withContext 0
            prune(owner)
        }

    private suspend fun prune(owner: String): Int {
        if (cacheDao.count(owner) <= MAX_CACHED_DEFINITIONS_PER_USER) return 0
        return cacheDao.deleteOldestBeyond(owner, MAX_CACHED_DEFINITIONS_PER_USER)
    }

    private suspend fun cachedOrNull(
        owner: String,
        key: String,
    ): DefinitionResult? =
        withContext(ioDispatcher) {
            val row = cacheDao.get(owner, key) ?: return@withContext null
            // A corrupt payload reads as a MISS, not an error: the cascade
            // repairs it on the next lookup.
            val decoded = DefinitionCacheCodec.decode(row.payload) ?: return@withContext null
            cacheDao.touch(owner, key, nowMillis())
            decoded
        }

    private suspend fun store(
        owner: String,
        key: String,
        word: String,
        normalized: String,
        request: DefinitionRequest,
        result: DefinitionResult,
    ) = withContext(ioDispatcher) {
        val payload = DefinitionCacheCodec.encode(result) ?: return@withContext
        cacheDao.put(
            DefinitionCacheEntity(
                key = key,
                userId = owner,
                word = word,
                wordNormalized = normalized,
                wordLanguage = request.wordLanguage.wordLanguage,
                readerLanguage = request.readerLanguage,
                payload = payload,
                createdAtEpochMillis = nowMillis(),
            ),
        )
        prune(owner)
    }

    companion object {
        /**
         * Per-account ceiling for the definition cache, shared with desktop and
         * the translation cache. Each row is a few hundred bytes, so 5,000 is
         * about a megabyte, and it is what makes the dictionary useful offline:
         * every word a reader has looked up across many books stays available.
         */
        const val MAX_CACHED_DEFINITIONS_PER_USER = 5_000
    }
}
