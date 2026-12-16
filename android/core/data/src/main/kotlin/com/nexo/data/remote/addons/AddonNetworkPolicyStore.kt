package com.nexo.data.remote.addons

import android.content.Context

/**
 * User-chosen addon network policy. `allowLocalNetwork` defaults to false so
 * LAN/loopback addon endpoints stay blocked (SSRF guard) until opted in;
 * blocked addresses never pass regardless of this setting.
 */
interface AddonNetworkPolicyStore {
    fun allowLocalNetwork(): Boolean

    fun setAllowLocalNetwork(enabled: Boolean)
}

/** Durable [AddonNetworkPolicyStore] backed by SharedPreferences. */
class PersistentAddonNetworkPolicyStore(
    context: Context,
) : AddonNetworkPolicyStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    override fun allowLocalNetwork(): Boolean = prefs.getBoolean(KEY_ALLOW_LOCAL, false)

    @Synchronized
    override fun setAllowLocalNetwork(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ALLOW_LOCAL, enabled).apply()
    }

    companion object {
        private const val PREFS_NAME = "addon_network_policy"
        private const val KEY_ALLOW_LOCAL = "allow_local_network"
    }
}

/** Process-local [AddonNetworkPolicyStore] for tests and in-memory defaults. */
class InMemoryAddonNetworkPolicyStore(
    initialAllowLocalNetwork: Boolean = false,
) : AddonNetworkPolicyStore {
    @Volatile
    private var allowLocal: Boolean = initialAllowLocalNetwork

    override fun allowLocalNetwork(): Boolean = allowLocal

    override fun setAllowLocalNetwork(enabled: Boolean) {
        allowLocal = enabled
    }
}
