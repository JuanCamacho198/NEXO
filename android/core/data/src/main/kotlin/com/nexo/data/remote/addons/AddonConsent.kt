package com.nexo.data.remote.addons

/**
 * U4 registry-level consent store: per-addon capability-disclosure consent.
 *
 * No addon-specific preferences mechanism exists in the repo (grep:
 * SharedPreferences holders cover reader/theme/language/goals/drive-prompt
 * only), so no new storage mechanism is invented here — consent lives in
 * this registry-level store, recorded once per addon (set semantics:
 * re-recording is a no-op). U5 (consent/legal UI + its DataStore
 * disclaimer flag) persists the decision durably when it builds the
 * disclosure surface; until then the in-memory default keeps the gate
 * fail-closed (no consent ⇒ no resolve, no network).
 */
interface AddonConsentStore {
    fun hasConsent(addonId: String): Boolean

    /** Record disclosure consent for [addonId]; idempotent (recorded once). */
    fun recordConsent(addonId: String)

    fun revokeConsent(addonId: String)

    /**
     * The `library_meta` scope: may this addon be told which books the reader
     * owns, so it can enrich them? A separate scope, default off, and never
     * implied by [hasConsent] — that one covers the `stream` resolution only.
     */
    fun hasLibraryMetaConsent(addonId: String): Boolean

    fun setLibraryMetaConsent(
        addonId: String,
        granted: Boolean,
    )

    /** Last local consent mutation stamp for [addonId], 0 when never stamped. */
    fun consentUpdatedAt(addonId: String): Long = 0L

    /** Replaces both consent scopes and the stamp with a remote snapshot. */
    fun setConsentSnapshot(
        addonId: String,
        streamConsent: Boolean,
        libraryMetaConsent: Boolean,
        updatedAtMillis: Long,
    ) {
        if (streamConsent) recordConsent(addonId) else revokeConsent(addonId)
        setLibraryMetaConsent(addonId, libraryMetaConsent)
    }

    /** Removes both consent scopes and the stamp (uninstall / remote tombstone). */
    fun clearConsent(addonId: String) {
        revokeConsent(addonId)
        setLibraryMetaConsent(addonId, false)
    }
}

/** Process-local [AddonConsentStore]: consent recorded once per addon id. */
class InMemoryAddonConsentStore(
    private val now: () -> Long = { System.currentTimeMillis() },
) : AddonConsentStore {
    private val consentedIds = mutableSetOf<String>()
    private val libraryMetaIds = mutableSetOf<String>()
    private val updatedAt = mutableMapOf<String, Long>()

    @Synchronized
    override fun hasConsent(addonId: String): Boolean = addonId in consentedIds

    @Synchronized
    override fun recordConsent(addonId: String) {
        consentedIds.add(addonId)
        updatedAt[addonId] = now()
    }

    @Synchronized
    override fun revokeConsent(addonId: String) {
        consentedIds.remove(addonId)
        updatedAt[addonId] = now()
    }

    @Synchronized
    override fun hasLibraryMetaConsent(addonId: String): Boolean = addonId in libraryMetaIds

    @Synchronized
    override fun setLibraryMetaConsent(
        addonId: String,
        granted: Boolean,
    ) {
        if (granted) libraryMetaIds.add(addonId) else libraryMetaIds.remove(addonId)
        updatedAt[addonId] = now()
    }

    @Synchronized
    override fun consentUpdatedAt(addonId: String): Long = updatedAt[addonId] ?: 0L

    @Synchronized
    override fun setConsentSnapshot(
        addonId: String,
        streamConsent: Boolean,
        libraryMetaConsent: Boolean,
        updatedAtMillis: Long,
    ) {
        if (streamConsent) consentedIds.add(addonId) else consentedIds.remove(addonId)
        if (libraryMetaConsent) libraryMetaIds.add(addonId) else libraryMetaIds.remove(addonId)
        updatedAt[addonId] = updatedAtMillis
    }

    @Synchronized
    override fun clearConsent(addonId: String) {
        consentedIds.remove(addonId)
        libraryMetaIds.remove(addonId)
        updatedAt.remove(addonId)
    }
}
