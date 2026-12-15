package com.nexo.data.remote.addons

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Defence-in-depth DNS guard for the addon OkHttp client (closes the
 * DNS-rebinding TOCTOU window): OkHttp resolves through this [Dns] at connect
 * time instead of re-resolving the hostname itself, so the addresses the
 * socket actually connects to are the vetted ones.
 *
 * Literal/localhost hosts are classified without touching the fallback;
 * ordinary hostnames are resolved once through [fallback] and rejected if the
 * list is empty or ANY address is disallowed. The policy lambda is read on
 * every call so a setting toggle takes effect without rebuilding the client.
 */
class AddonGuardedDns(
    private val allowLocal: () -> Boolean,
    private val fallback: Dns = Dns.SYSTEM,
    lookup: ((String) -> List<InetAddress>)? = null,
) : Dns {
    private val lookupAddresses: (String) -> List<InetAddress> = lookup ?: { hostname -> fallback.lookup(hostname) }

    @Throws(UnknownHostException::class)
    override fun lookup(hostname: String): List<InetAddress> {
        val allowLocalNow = allowLocal()
        val literalClass = AddonNetworkGuard.classifyHostLiteral(hostname)
        if (literalClass != null) {
            if (!AddonNetworkGuard.isAllowedClass(literalClass, allowLocalNow)) {
                throw UnknownHostException("blocked address: $hostname")
            }
            val address =
                AddonNetworkGuard.literalAddress(hostname)
                    ?: throw UnknownHostException("blocked address: $hostname")
            return listOf(address)
        }
        val addresses = lookupAddresses(hostname)
        if (addresses.isEmpty()) {
            throw UnknownHostException("no addresses resolved for $hostname")
        }
        for (address in addresses) {
            if (!AddonNetworkGuard.isAllowedClass(AddonNetworkGuard.classifyIp(address), allowLocalNow)) {
                throw UnknownHostException("blocked address: $hostname")
            }
        }
        return addresses
    }
}
