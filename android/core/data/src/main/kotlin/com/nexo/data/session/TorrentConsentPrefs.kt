package com.nexo.data.session

import android.content.Context

/**
 * Durable one-time legal-consent preference for external torrent/magnet
 * handoff actions (open in external torrent app or copy magnet link).
 *
 * Mirrors [LegalDisclaimerPrefs]: plain `getSharedPreferences`, no encryption
 * needed for a boolean acknowledgement marker. Survives process restarts so
 * the user is prompted once before their first magnet action.
 */
class TorrentConsentPrefs(
    context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** True once the user accepted the one-time torrent legal consent notice. */
    fun hasAccepted(): Boolean = prefs.getBoolean(KEY_TORRENT_CONSENT_ACCEPTED, false)

    /** Persist torrent legal consent durably (one-time; never re-prompted). */
    fun accept() {
        prefs.edit().putBoolean(KEY_TORRENT_CONSENT_ACCEPTED, true).apply()
    }

    companion object {
        private const val PREFS_NAME = "torrent_legal_consent"
        private const val KEY_TORRENT_CONSENT_ACCEPTED = "torrent_consent_accepted"
    }
}
