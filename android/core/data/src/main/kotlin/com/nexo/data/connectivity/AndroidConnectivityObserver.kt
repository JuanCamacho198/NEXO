package com.nexo.data.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.nexo.domain.connectivity.ConnectivityObserver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [ConnectivityObserver] backed by [ConnectivityManager] + [ConnectivityManager.NetworkCallback].
 *
 * App-lifetime singleton: network callbacks are process-global, so there is no
 * cleanup hook. Callbacks are delivered on the looper of the registering thread.
 *
 * The initial value is read from the active network so the first UI frame is
 * already correct without waiting for a callback.
 */
class AndroidConnectivityObserver(
    context: Context,
    @Suppress("UNUSED_PARAMETER") mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) : ConnectivityObserver {
    private val connectivityManager: ConnectivityManager? =
        context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val online = MutableStateFlow(connectivityManager?.isCurrentlyOnline() ?: true)

    override val isOnline: StateFlow<Boolean> = online.asStateFlow()

    private val lock = Any()
    private var networks = NetworkSet<Network>()

    // Callbacks never query ConnectivityManager: inside onLost the active network can
    // still be the one being lost, which kept the state "online" after Wi-Fi and data
    // were turned off. Each callback carries what it needs, and the set decides.
    private val callback =
        object : ConnectivityManager.NetworkCallback() {
            // Not published: onCapabilitiesChanged always follows (API 26+), and
            // publishing an unvalidated entry first would flash the seed to offline.
            override fun onAvailable(network: Network) {
                synchronized(lock) { networks = networks.onAvailable(network) }
            }

            override fun onLost(network: Network) {
                publish { it.onLost(network) }
            }

            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) {
                publish {
                    it.onCapabilitiesChanged(
                        network = network,
                        hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                        isValidated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    )
                }
            }
        }

    private fun publish(transition: (NetworkSet<Network>) -> NetworkSet<Network>) {
        synchronized(lock) {
            networks = transition(networks)
            online.value = networks.isOnline
        }
    }

    init {
        connectivityManager?.let { manager ->
            val request =
                NetworkRequest
                    .Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .build()
            // Degrade to "assume online" rather than crash when registration is
            // rejected (e.g. missing permission on a custom/rooted ROM).
            runCatching { manager.registerNetworkCallback(request, callback) }
                .onFailure { online.value = true }
        }
    }

    override fun current(): Boolean = online.value
}

private fun ConnectivityManager.isCurrentlyOnline(): Boolean {
    val network = activeNetwork ?: return false
    val capabilities = getNetworkCapabilities(network) ?: return false
    return capabilities.hasInternet()
}

private fun NetworkCapabilities.hasInternet(): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
