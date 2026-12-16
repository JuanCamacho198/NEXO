package com.nexo.data.remote.addons

import android.content.Context

/**
 * Durable [AddonConsentStore] (U5 — delivers the consent persistence
 * deferred from U4).
 *
 * U4 kept consent in [InMemoryAddonConsentStore], so a recorded disclosure
 * consent was lost on process restart and the resolve gate closed again.
 * This store persists the same set semantics (record-once, idempotent,
 * revocable) in SharedPreferences, mirroring the [DriveConnectPromptPrefs]
 * pattern: a per-addon boolean marker keyed by addon id, no encryption
 * needed (consent markers, not secrets).
 *
 * Thread-safety: `SharedPreferences.edit().apply()` is atomic per write;
 * reads go through the in-memory cache, so this is safe to call from any
 * dispatcher, including the providers' I/O threads.
 */
class PersistentAddonConsentStore(
    context: Context,
    private val now: () -> Long = { System.currentTimeMillis() },
) : AddonConsentStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    override fun hasConsent(addonId: String): Boolean = prefs.getBoolean(consentKey(addonId), false)

    @Synchronized
    override fun recordConsent(addonId: String) {
        prefs
            .edit()
            .putBoolean(consentKey(addonId), true)
            .putLong(updatedAtKey(addonId), now())
            .apply()
    }

    @Synchronized
    override fun revokeConsent(addonId: String) {
        prefs
            .edit()
            .remove(consentKey(addonId))
            .putLong(updatedAtKey(addonId), now())
            .apply()
    }

    /**
     * The `library_meta` grant: a distinct key in the same store, so revoking
     * one scope can never touch the other and an upgrade keeps both.
     */
    @Synchronized
    override fun hasLibraryMetaConsent(addonId: String): Boolean = prefs.getBoolean(libraryMetaKey(addonId), false)

    @Synchronized
    override fun setLibraryMetaConsent(
        addonId: String,
        granted: Boolean,
    ) {
        val editor =
            prefs
                .edit()
                .putLong(updatedAtKey(addonId), now())
        if (granted) {
            editor.putBoolean(libraryMetaKey(addonId), true).apply()
        } else {
            editor.remove(libraryMetaKey(addonId)).apply()
        }
    }

    @Synchronized
    override fun consentUpdatedAt(addonId: String): Long = prefs.getLong(updatedAtKey(addonId), 0L)

    @Synchronized
    override fun setConsentSnapshot(
        addonId: String,
        streamConsent: Boolean,
        libraryMetaConsent: Boolean,
        updatedAtMillis: Long,
    ) {
        val editor = prefs.edit()
        if (streamConsent) editor.putBoolean(consentKey(addonId), true) else editor.remove(consentKey(addonId))
        if (libraryMetaConsent) editor.putBoolean(libraryMetaKey(addonId), true) else editor.remove(libraryMetaKey(addonId))
        editor.putLong(updatedAtKey(addonId), updatedAtMillis).apply()
    }

    @Synchronized
    override fun clearConsent(addonId: String) {
        prefs
            .edit()
            .remove(consentKey(addonId))
            .remove(libraryMetaKey(addonId))
            .remove(updatedAtKey(addonId))
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "addon_consent"
        private const val KEY_PREFIX_CONSENT = "consented:"
        private const val KEY_PREFIX_LIBRARY_META = "library_meta:"
        private const val KEY_PREFIX_UPDATED_AT = "updated_at:"

        private fun consentKey(addonId: String): String = KEY_PREFIX_CONSENT + addonId

        private fun libraryMetaKey(addonId: String): String = KEY_PREFIX_LIBRARY_META + addonId

        private fun updatedAtKey(addonId: String): String = KEY_PREFIX_UPDATED_AT + addonId
    }
}
