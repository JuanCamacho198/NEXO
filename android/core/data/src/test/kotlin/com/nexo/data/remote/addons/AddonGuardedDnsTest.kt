package com.nexo.data.remote.addons

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class AddonGuardedDnsTest {
    private class CountingDns(
        private val result: List<InetAddress>,
    ) : Dns {
        var calls = 0
            private set

        override fun lookup(hostname: String): List<InetAddress> {
            calls++
            return result
        }
    }

    private fun ipv4(
        a: Int,
        b: Int,
        c: Int,
        d: Int,
    ): InetAddress = InetAddress.getByAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))

    private fun publicIp(): InetAddress = ipv4(93, 184, 216, 34)

    private fun privateIp(): InetAddress = ipv4(10, 0, 0, 1)

    private fun loopbackIp(): InetAddress = ipv4(127, 0, 0, 1)

    private fun metadataIp(): InetAddress = ipv4(169, 254, 169, 254)

    private fun metadataIpv6(): InetAddress {
        val bytes = ByteArray(16)
        bytes[0] = 0xfd.toByte()
        bytes[2] = 0x0e
        bytes[3] = 0xc2.toByte()
        bytes[14] = 0x02
        bytes[15] = 0x54
        return InetAddress.getByAddress(bytes)
    }

    private fun assertBlocked(
        hostname: String,
        dns: Dns,
    ) {
        try {
            dns.lookup(hostname)
            fail("expected UnknownHostException for $hostname")
        } catch (expected: UnknownHostException) {
            assertTrue(expected.message.orEmpty().isNotEmpty())
        }
    }

    @Test
    fun lookup_publicHost_returnsVettedAddresses() {
        val addresses = listOf(publicIp(), ipv4(8, 8, 8, 8))
        var calls = 0
        val dns =
            AddonGuardedDns(
                allowLocal = { false },
                lookup = {
                    calls++
                    addresses
                },
            )

        assertEquals(addresses, dns.lookup("cdn.example.com"))
        assertEquals(1, calls)
    }

    @Test
    fun lookup_ordinaryHost_callsFallbackOnce() {
        val fallback = CountingDns(listOf(publicIp()))
        val dns = AddonGuardedDns(allowLocal = { false }, fallback = fallback)

        assertEquals(listOf(publicIp()), dns.lookup("cdn.example.com"))
        assertEquals(1, fallback.calls)
    }

    @Test
    fun lookup_privateHost_withAllowLocalFalse_throwsUnknownHost() {
        val dns = AddonGuardedDns(allowLocal = { false }, lookup = { listOf(privateIp()) })

        assertBlocked("lan.example", dns)
    }

    @Test
    fun lookup_mixedPublicAndPrivate_withAllowLocalFalse_throwsUnknownHost() {
        val dns =
            AddonGuardedDns(
                allowLocal = { false },
                lookup = { listOf(publicIp(), privateIp()) },
            )

        assertBlocked("mixed.example", dns)
    }

    @Test
    fun lookup_emptyResolution_throwsUnknownHost() {
        val dns = AddonGuardedDns(allowLocal = { false }, lookup = { emptyList() })

        assertBlocked("empty.example", dns)
    }

    @Test
    fun lookup_privateHost_withAllowLocalTrue_returnsVettedAddresses() {
        val addresses = listOf(privateIp(), ipv4(192, 168, 1, 10))
        val dns = AddonGuardedDns(allowLocal = { true }, lookup = { addresses })

        assertEquals(addresses, dns.lookup("lan.example"))
    }

    @Test
    fun lookup_metadataLiterals_withAllowLocalTrue_throwUnknownHost() {
        val dns = AddonGuardedDns(allowLocal = { true }, lookup = { listOf(publicIp()) })

        assertBlocked("169.254.169.254", dns)
        assertBlocked("fd00:ec2::254", dns)
        assertBlocked("[fd00:ec2::254]", dns)
        assertBlocked("::ffff:169.254.169.254", dns)
    }

    @Test
    fun lookup_resolvedMetadata_withAllowLocalTrue_throwsUnknownHost() {
        val resolvedV4 = AddonGuardedDns(allowLocal = { true }, lookup = { listOf(metadataIp()) })
        val resolvedV6 = AddonGuardedDns(allowLocal = { true }, lookup = { listOf(metadataIpv6()) })

        assertBlocked("meta.example", resolvedV4)
        assertBlocked("meta6.example", resolvedV6)
    }

    @Test
    fun lookup_literalHosts_classifiedWithoutCallingFallback() {
        val fallback = CountingDns(listOf(publicIp()))
        val blockedDns = AddonGuardedDns(allowLocal = { false }, fallback = fallback)

        assertBlocked("127.0.0.1", blockedDns)
        assertBlocked("localhost", blockedDns)
        assertBlocked("300.1.1.1", blockedDns)
        assertEquals(0, fallback.calls)

        val allowLocalDns = AddonGuardedDns(allowLocal = { true }, fallback = fallback)
        assertEquals(listOf(loopbackIp()), allowLocalDns.lookup("127.0.0.1"))
        assertEquals(listOf(loopbackIp()), allowLocalDns.lookup("localhost"))
        assertEquals(listOf(loopbackIp()), allowLocalDns.lookup("sub.localhost"))
        assertEquals(listOf(loopbackIp()), allowLocalDns.lookup("2130706433"))
        assertEquals(listOf(privateIp()), allowLocalDns.lookup("10.0.0.1"))
        val ipv6Loopback = allowLocalDns.lookup("::1")
        assertEquals(1, ipv6Loopback.size)
        assertTrue(ipv6Loopback.single().isLoopbackAddress)
        assertEquals(0, fallback.calls)
    }

    @Test
    fun lookup_policyLambda_isReadOnEveryCall() {
        var allowLocal = false
        val dns = AddonGuardedDns(allowLocal = { allowLocal }, lookup = { listOf(privateIp()) })

        assertBlocked("lan.example", dns)
        allowLocal = true
        assertEquals(listOf(privateIp()), dns.lookup("lan.example"))
        allowLocal = false
        assertBlocked("lan.example", dns)
    }
}
