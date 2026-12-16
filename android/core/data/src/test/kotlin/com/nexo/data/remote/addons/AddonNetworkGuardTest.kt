package com.nexo.data.remote.addons

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress

/**
 * Shared network-guard conformance corpus, read from the same JSON as the
 * TypeScript package (`packages/addon-protocol/test/fixtures/conformance/`).
 * The Gradle `syncAddonConformanceCorpus` task copies it into the unit-test
 * resources, so the Kotlin classifier cannot drift from the fixture.
 */
class AddonNetworkGuardTest {
    private fun readCorpusText(relativePath: String): String {
        val url =
            javaClass.classLoader?.getResource("conformance")
                ?: throw AssertionError(
                    "conformance corpus is not on the unit-test classpath: " +
                        "the conformance Sync task did not run or the generated directory is not a test resource root",
                )
        val file = File(File(url.toURI()), relativePath)
        if (!file.isFile) throw AssertionError("conformance corpus is unreadable: $relativePath")
        return file.readText()
    }

    @Test
    fun classify_matchesSharedNetworkGuardFixture() {
        val root = Json.parseToJsonElement(readCorpusText("network-guard.json")).jsonObject
        val cases = root["cases"]?.jsonArray ?: throw AssertionError("fixture has cases array")
        assertEquals("fixture case count", 140, cases.size)
        for (case in cases) {
            val obj = case.jsonObject
            val kind = obj["kind"]?.jsonPrimitive?.content ?: throw AssertionError("case kind")
            val input = obj["input"]?.jsonPrimitive?.content ?: throw AssertionError("case input")
            val expected =
                when (obj["class"]?.jsonPrimitive?.content) {
                    "public" -> AddressClass.PUBLIC
                    "lan" -> AddressClass.LAN
                    "blocked" -> AddressClass.BLOCKED
                    else -> throw AssertionError("unknown class in case: $input")
                }
            val actual =
                when (kind) {
                    "ip" -> AddonNetworkGuard.classifyIp(input)
                    "host" ->
                        AddonNetworkGuard.classifyHostLiteral(input)
                            ?: throw AssertionError("host literal expected: $input")
                    else -> throw AssertionError("unknown kind: $kind")
                }
            assertEquals("kind=$kind input=$input", expected, actual)
        }
    }

    @Test
    fun classifyHostLiteral_ordinaryDomainsRequireDns() {
        for (host in listOf("example.com", "cdn.example.com", "8.8.8.8.example.com", "addons.nextpage.app")) {
            assertNull(host, AddonNetworkGuard.classifyHostLiteral(host))
        }
    }

    @Test
    fun isAllowedClass_matrix() {
        assertTrue(AddonNetworkGuard.isAllowedClass(AddressClass.PUBLIC, allowLocal = false))
        assertTrue(AddonNetworkGuard.isAllowedClass(AddressClass.PUBLIC, allowLocal = true))
        assertFalse(AddonNetworkGuard.isAllowedClass(AddressClass.LAN, allowLocal = false))
        assertTrue(AddonNetworkGuard.isAllowedClass(AddressClass.LAN, allowLocal = true))
        assertFalse(AddonNetworkGuard.isAllowedClass(AddressClass.BLOCKED, allowLocal = false))
        assertFalse(AddonNetworkGuard.isAllowedClass(AddressClass.BLOCKED, allowLocal = true))
    }

    @Test
    fun classifyInetAddress_usesRawBytes() {
        assertEquals(
            AddressClass.LAN,
            AddonNetworkGuard.classifyIp(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))),
        )
        assertEquals(
            AddressClass.BLOCKED,
            AddonNetworkGuard.classifyIp(InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))),
        )
        val mapped = ByteArray(16)
        mapped[10] = 0xff.toByte()
        mapped[11] = 0xff.toByte()
        mapped[12] = 169.toByte()
        mapped[13] = 254.toByte()
        mapped[14] = 169.toByte()
        mapped[15] = 254.toByte()
        assertEquals(AddressClass.BLOCKED, AddonNetworkGuard.classifyIp(InetAddress.getByAddress(mapped)))
        val mappedLoopback = ByteArray(16)
        mappedLoopback[10] = 0xff.toByte()
        mappedLoopback[11] = 0xff.toByte()
        mappedLoopback[12] = 127
        mappedLoopback[15] = 1
        assertEquals(AddressClass.LAN, AddonNetworkGuard.classifyIp(InetAddress.getByAddress(mappedLoopback)))
    }
}
