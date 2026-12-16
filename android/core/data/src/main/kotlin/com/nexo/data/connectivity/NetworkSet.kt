package com.nexo.data.connectivity

/**
 * Pure state of every network the callback has seen, keyed by network, valued by
 * "has validated internet". Online means at least one network reaches the internet,
 * so losing one transport while another still works does not flip the state.
 */
internal data class NetworkSet<K>(
    private val validatedByNetwork: Map<K, Boolean> = emptyMap(),
) {
    val isOnline: Boolean get() = validatedByNetwork.values.any { it }

    /** A network that just appeared is not online until its capabilities say so. */
    fun onAvailable(network: K): NetworkSet<K> = if (network in validatedByNetwork) this else copy(validatedByNetwork = validatedByNetwork + (network to false))

    fun onCapabilitiesChanged(
        network: K,
        hasInternet: Boolean,
        isValidated: Boolean,
    ): NetworkSet<K> = copy(validatedByNetwork = validatedByNetwork + (network to (hasInternet && isValidated)))

    fun onLost(network: K): NetworkSet<K> = copy(validatedByNetwork = validatedByNetwork - network)
}
