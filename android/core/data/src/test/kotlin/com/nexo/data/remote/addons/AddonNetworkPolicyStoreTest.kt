package com.nexo.data.remote.addons

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AddonNetworkPolicyStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPreferences() {
        context
            .getSharedPreferences("addon_network_policy", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun allowLocalNetwork_defaultsOff() {
        assertFalse(PersistentAddonNetworkPolicyStore(context).allowLocalNetwork())
    }

    @Test
    fun allowLocalNetwork_survivesRestart() {
        PersistentAddonNetworkPolicyStore(context).setAllowLocalNetwork(true)

        assertTrue(PersistentAddonNetworkPolicyStore(context).allowLocalNetwork())
    }

    @Test
    fun allowLocalNetwork_isRevocable() {
        val store = PersistentAddonNetworkPolicyStore(context)
        store.setAllowLocalNetwork(true)

        store.setAllowLocalNetwork(false)

        assertFalse(store.allowLocalNetwork())
    }

    @Test
    fun inMemoryStore_tracksToggle() {
        val store = InMemoryAddonNetworkPolicyStore()

        assertFalse(store.allowLocalNetwork())
        store.setAllowLocalNetwork(true)
        assertTrue(store.allowLocalNetwork())
        store.setAllowLocalNetwork(false)
        assertFalse(store.allowLocalNetwork())
    }
}
