package com.nexo.data.connectivity

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkSetTest {
    @Test
    fun isOnline_noNetworks_offline() {
        assertFalse(NetworkSet<String>().isOnline)
    }

    @Test
    fun onAvailable_beforeValidation_offline() {
        assertFalse(NetworkSet<String>().onAvailable(WIFI).isOnline)
    }

    @Test
    fun onCapabilitiesChanged_internetWithoutValidation_offline() {
        val set = NetworkSet<String>().onAvailable(WIFI).onCapabilitiesChanged(WIFI, hasInternet = true, isValidated = false)

        assertFalse(set.isOnline)
    }

    @Test
    fun onCapabilitiesChanged_validatedInternet_online() {
        assertTrue(validated(WIFI).isOnline)
    }

    @Test
    fun onCapabilitiesChanged_validationDropped_offline() {
        val set = validated(WIFI).onCapabilitiesChanged(WIFI, hasInternet = true, isValidated = false)

        assertFalse(set.isOnline)
    }

    @Test
    fun onLost_lastValidatedNetwork_offline() {
        assertFalse(validated(WIFI).onLost(WIFI).isOnline)
    }

    @Test
    fun onLost_oneOfTwoValidatedNetworks_staysOnline() {
        val set = validated(WIFI).onCapabilitiesChanged(CELL, hasInternet = true, isValidated = true)

        assertTrue(set.onLost(WIFI).isOnline)
    }

    @Test
    fun onLost_wifiThenData_offline() {
        val set =
            validated(WIFI)
                .onCapabilitiesChanged(CELL, hasInternet = true, isValidated = true)
                .onLost(WIFI)
                .onLost(CELL)

        assertFalse(set.isOnline)
    }

    @Test
    fun onAvailable_knownNetwork_keepsValidation() {
        assertTrue(validated(WIFI).onAvailable(WIFI).isOnline)
    }

    private fun validated(network: String) = NetworkSet<String>().onAvailable(network).onCapabilitiesChanged(network, hasInternet = true, isValidated = true)

    private companion object {
        const val WIFI = "wifi"
        const val CELL = "cell"
    }
}
