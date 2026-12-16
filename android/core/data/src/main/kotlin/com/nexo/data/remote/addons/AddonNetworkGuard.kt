package com.nexo.data.remote.addons

import java.net.InetAddress

enum class AddressClass { PUBLIC, LAN, BLOCKED }

/**
 * SSRF address classification. Pure, no I/O, no DNS.
 *
 * Mirrors `packages/addon-protocol/src/networkGuard.ts` and the shared
 * conformance fixture `network-guard.json`. Every entry point fails closed:
 * an input that cannot be parsed is `BLOCKED`, never `PUBLIC`. Hostnames are
 * never resolved here; callers resolve them and check every returned address.
 */
object AddonNetworkGuard {
    private val IPV4_OCTET = Regex("^(0|[1-9][0-9]{0,2})$")
    private val HEX_GROUP = Regex("^[0-9a-f]{1,4}$")
    private val DECIMAL_NUMBER = Regex("^[0-9]+$")
    private val HEX_NUMBER = Regex("^0[xX][0-9a-fA-F]+$")
    private val OCTAL_NUMBER = Regex("^0[0-7]*$")

    /** Classify a dotted or colon-separated IP literal. Malformed input is blocked. */
    fun classifyIp(ip: String): AddressClass {
        if (ip.isEmpty()) return AddressClass.BLOCKED
        if (ip.contains(':')) {
            val groups = parseIpv6(ip) ?: return AddressClass.BLOCKED
            return classifyIpv6(groups)
        }
        val value = parseIpv4Strict(ip) ?: return AddressClass.BLOCKED
        return classifyIpv4(value)
    }

    /** Classify a resolved address from its raw bytes (IPv4 or IPv6). */
    fun classifyIp(address: InetAddress): AddressClass {
        val bytes = address.address
        return when (bytes.size) {
            4 -> {
                val value =
                    ((bytes[0].toLong() and 0xff) shl 24) or
                        ((bytes[1].toLong() and 0xff) shl 16) or
                        ((bytes[2].toLong() and 0xff) shl 8) or
                        (bytes[3].toLong() and 0xff)
                classifyIpv4(value)
            }
            16 -> {
                val groups =
                    IntArray(8) { index ->
                        ((bytes[index * 2].toInt() and 0xff) shl 8) or (bytes[index * 2 + 1].toInt() and 0xff)
                    }
                classifyIpv6(groups)
            }
            else -> AddressClass.BLOCKED
        }
    }

    /**
     * Classify a URL host when it is an IP literal or localhost-like name.
     * Returns `null` for a domain name: the caller must resolve it and check
     * every resolved address.
     */
    fun classifyHostLiteral(host: String): AddressClass? {
        if (host.isEmpty()) return AddressClass.BLOCKED
        if (host.startsWith("[") && host.endsWith("]")) {
            val groups = parseIpv6(host.substring(1, host.length - 1)) ?: return AddressClass.BLOCKED
            return classifyIpv6(groups)
        }
        if (host.contains(':')) {
            val groups = parseIpv6(host) ?: return AddressClass.BLOCKED
            return classifyIpv6(groups)
        }
        val lower = host.lowercase()
        val withoutTrailingDot = if (lower.endsWith('.')) lower.dropLast(1) else lower
        if (withoutTrailingDot == "localhost" || withoutTrailingDot.endsWith(".localhost")) {
            return AddressClass.LAN
        }
        if (looksNumericHost(lower)) {
            val value = parseIpv4Loose(lower) ?: return AddressClass.BLOCKED
            return classifyIpv4(value)
        }
        return null
    }

    /** True when the address is public, or LAN when `allowLocal` is set. Blocked never passes. */
    fun isAllowedClass(
        addressClass: AddressClass,
        allowLocal: Boolean,
    ): Boolean = addressClass == AddressClass.PUBLIC || (allowLocal && addressClass == AddressClass.LAN)

    /**
     * `null` means the host is a domain name and must be resolved first.
     * Literal hosts are allowed or rejected immediately.
     */
    fun isHostLiteralAllowed(
        host: String,
        allowLocal: Boolean,
    ): Boolean? {
        val hostClass = classifyHostLiteral(host) ?: return null
        return isAllowedClass(hostClass, allowLocal)
    }

    /**
     * Canonical address for a literal/localhost host, parsed without DNS.
     * `null` when the host is not a literal (or is malformed).
     */
    internal fun literalAddress(host: String): InetAddress? {
        if (host.startsWith("[") && host.endsWith("]")) {
            val groups = parseIpv6(host.substring(1, host.length - 1)) ?: return null
            return InetAddress.getByAddress(ipv6Bytes(groups))
        }
        if (host.contains(':')) {
            val groups = parseIpv6(host) ?: return null
            return InetAddress.getByAddress(ipv6Bytes(groups))
        }
        val lower = host.lowercase()
        val withoutTrailingDot = if (lower.endsWith('.')) lower.dropLast(1) else lower
        if (withoutTrailingDot == "localhost" || withoutTrailingDot.endsWith(".localhost")) {
            return InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        }
        val value = parseIpv4Loose(lower) ?: return null
        return InetAddress.getByAddress(
            byteArrayOf(
                ((value shr 24) and 0xff).toByte(),
                ((value shr 16) and 0xff).toByte(),
                ((value shr 8) and 0xff).toByte(),
                (value and 0xff).toByte(),
            ),
        )
    }

    private fun ipv6Bytes(groups: IntArray): ByteArray {
        val bytes = ByteArray(16)
        for (index in 0 until 8) {
            bytes[index * 2] = ((groups[index] shr 8) and 0xff).toByte()
            bytes[index * 2 + 1] = (groups[index] and 0xff).toByte()
        }
        return bytes
    }

    private fun parseIpv4Strict(input: String): Long? {
        val parts = input.split('.')
        if (parts.size != 4) return null
        var value = 0L
        for (part in parts) {
            if (!IPV4_OCTET.matches(part)) return null
            val octet = part.toIntOrNull() ?: return null
            if (octet > 255) return null
            value = value * 256 + octet
        }
        return value and 0xffffffffL
    }

    private fun parseIpv6Groups(
        parts: List<String>,
        allowIpv4Tail: Boolean,
    ): List<Int>? {
        val groups = mutableListOf<Int>()
        for (index in parts.indices) {
            val part = parts[index]
            if (part.isEmpty()) return null
            val isLast = index == parts.lastIndex
            if (allowIpv4Tail && isLast && part.contains('.')) {
                val embedded = parseIpv4Strict(part) ?: return null
                groups.add(((embedded shr 16) and 0xffff).toInt())
                groups.add((embedded and 0xffff).toInt())
                continue
            }
            if (!HEX_GROUP.matches(part)) return null
            val group = part.toIntOrNull(16) ?: return null
            groups.add(group)
        }
        return groups
    }

    private fun parseIpv6(input: String): IntArray? {
        val lower = input.lowercase()
        if (lower.isEmpty() || lower.contains('%')) return null
        val compression = lower.indexOf("::")
        if (compression != -1 && lower.indexOf("::", compression + 2) != -1) return null
        if (compression == -1) {
            if (lower.startsWith(':') || lower.endsWith(':')) return null
            val groups = parseIpv6Groups(lower.split(':'), true) ?: return null
            if (groups.size != 8) return null
            return groups.toIntArray()
        }
        val left = lower.substring(0, compression)
        val right = lower.substring(compression + 2)
        if (left.startsWith(':') || right.startsWith(':') || right.endsWith(':')) return null
        val leftGroups = parseIpv6Groups(if (left.isEmpty()) emptyList() else left.split(':'), false) ?: return null
        val rightGroups = parseIpv6Groups(if (right.isEmpty()) emptyList() else right.split(':'), true) ?: return null
        val missing = 8 - (leftGroups.size + rightGroups.size)
        if (missing < 1) return null
        return (leftGroups + List(missing) { 0 } + rightGroups).toIntArray()
    }

    private fun classifyIpv4(value: Long): AddressClass {
        val a = ((value shr 24) and 0xff).toInt()
        val b = ((value shr 16) and 0xff).toInt()
        val c = ((value shr 8) and 0xff).toInt()
        val d = (value and 0xff).toInt()
        if (a == 0) return AddressClass.BLOCKED
        if (a == 127) return AddressClass.LAN
        if (a == 10) return AddressClass.LAN
        if (a == 172 && b in 16..31) return AddressClass.LAN
        if (a == 192 && b == 168) return AddressClass.LAN
        if (a == 100 && b in 64..127) return AddressClass.LAN
        if (a == 169 && b == 254) return if (c == 169 && d == 254) AddressClass.BLOCKED else AddressClass.LAN
        if (a >= 224) return AddressClass.BLOCKED
        if (a == 192 && b == 0 && (c == 0 || c == 2)) return AddressClass.BLOCKED
        if (a == 198 && b == 51 && c == 100) return AddressClass.BLOCKED
        if (a == 203 && b == 0 && c == 113) return AddressClass.BLOCKED
        if (a == 198 && (b == 18 || b == 19)) return AddressClass.BLOCKED
        if (a == 192 && b == 88 && c == 99) return AddressClass.BLOCKED
        return AddressClass.PUBLIC
    }

    private fun classifyIpv6(groups: IntArray): AddressClass {
        val g0 = groups[0]
        val g1 = groups[1]
        val g2 = groups[2]
        val g3 = groups[3]
        val g4 = groups[4]
        val g5 = groups[5]
        val g6 = groups[6]
        val g7 = groups[7]
        if (groups.all { it == 0 }) return AddressClass.BLOCKED
        if (g0 == 0 && g1 == 0 && g2 == 0 && g3 == 0 && g4 == 0 && g5 == 0 && g6 == 0 && g7 == 1) {
            return AddressClass.LAN
        }
        if (g0 == 0 && g1 == 0 && g2 == 0 && g3 == 0 && g4 == 0 && g5 == 0xffff) {
            return classifyIpv4(((g6 shl 16) or g7).toLong() and 0xffffffffL)
        }
        if (g0 == 0x0064 && g1 == 0xff9b) {
            if ((g2 or g3 or g4 or g5) == 0) return AddressClass.BLOCKED
            if (g2 == 0x0001) return AddressClass.BLOCKED
        }
        if (g0 == 0x2002) return AddressClass.BLOCKED
        if (g0 == 0x2001 && g1 == 0x0000) return AddressClass.BLOCKED
        if (g0 == 0x2001 && g1 == 0x0db8) return AddressClass.BLOCKED
        if (g0 == 0x2001 && g1 == 0x0002 && g2 == 0x0000) return AddressClass.BLOCKED
        if (g0 == 0xfd00 && g1 == 0x0ec2 && g2 == 0 && g3 == 0 && g4 == 0 && g5 == 0 && g6 == 0 && g7 == 0x0254) {
            return AddressClass.BLOCKED
        }
        if ((g0 and 0xfe00) == 0xfc00) return AddressClass.LAN
        if ((g0 and 0xffc0) == 0xfe80) return AddressClass.LAN
        if ((g0 and 0xff00) == 0xff00) return AddressClass.BLOCKED
        if ((g0 and 0xe000) == 0x2000) return AddressClass.PUBLIC
        return AddressClass.BLOCKED
    }

    private fun lastLabel(host: String): String? {
        val labels = host.split('.').toMutableList()
        if (labels.isNotEmpty() && labels.last().isEmpty()) {
            if (labels.size == 1) return null
            labels.removeAt(labels.lastIndex)
        }
        return labels.lastOrNull()
    }

    private fun looksNumericHost(host: String): Boolean {
        val last = lastLabel(host) ?: return false
        if (last.isEmpty()) return false
        return DECIMAL_NUMBER.matches(last) || HEX_NUMBER.matches(last)
    }

    private fun parseIpv4Loose(input: String): Long? {
        val parts = input.split('.').toMutableList()
        if (parts.size > 1 && parts.last().isEmpty()) parts.removeAt(parts.lastIndex)
        if (parts.isEmpty() || parts.size > 4) return null
        val numbers = mutableListOf<Long>()
        for (part in parts) {
            if (part.isEmpty()) return null
            val value: Long =
                when {
                    part.startsWith("0x") || part.startsWith("0X") -> {
                        if (!HEX_NUMBER.matches(part)) return null
                        part.substring(2).toLongOrNull(16) ?: return null
                    }
                    part.length > 1 && part.startsWith('0') -> {
                        if (!OCTAL_NUMBER.matches(part)) return null
                        part.toLongOrNull(8) ?: return null
                    }
                    else -> {
                        if (!DECIMAL_NUMBER.matches(part)) return null
                        part.toLongOrNull(10) ?: return null
                    }
                }
            if (value > 0xffffffffL) return null
            numbers.add(value)
        }
        for (index in 0 until numbers.size - 1) {
            if (numbers[index] > 255) return null
        }
        val lastIndex = numbers.lastIndex
        val last = numbers[lastIndex]
        if (last >= pow256(4 - lastIndex)) return null
        var value = last
        for (index in 0 until lastIndex) {
            value += numbers[index] * pow256(3 - index)
        }
        if (value > 0xffffffffL) return null
        return value
    }

    private fun pow256(exponent: Int): Long {
        var result = 1L
        repeat(exponent) { result *= 256 }
        return result
    }
}
