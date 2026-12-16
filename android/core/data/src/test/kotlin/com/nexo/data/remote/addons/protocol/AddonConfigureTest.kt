package com.nexo.data.remote.addons.protocol

import com.nexo.data.remote.addons.AddonFetchErrorCode
import com.nexo.data.remote.addons.AddonFetchException
import com.nexo.data.remote.addons.AddonId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonConfigureTest {
    private fun manifestObject(): JSONObject =
        JSONObject()
            .put("id", "org.example.configurable")
            .put("version", "3.0.0")
            .put("name", "Configurable Books")
            .put("types", JSONArray().put("book"))
            .put(
                "catalogs",
                JSONArray().put(JSONObject().put("type", "book").put("id", "popular").put("name", "Popular")),
            ).put(
                "resources",
                JSONArray().put("catalog").put(JSONObject().put("name", "meta").put("types", JSONArray().put("book"))),
            )

    private fun parse(source: JSONObject): AddonManifestV3 =
        AddonManifestParserV3.parseManifestV3(
            source.toString().toByteArray(Charsets.UTF_8),
            "application/json",
        )

    private fun codeOf(block: () -> Unit): AddonFetchErrorCode {
        try {
            block()
        } catch (error: AddonFetchException) {
            return error.code
        }
        throw AssertionError("expected AddonFetchException")
    }

    @Test
    fun `parseManifestV3 parses behaviorHints config fields and defaults them to false`() {
        val parsed =
            parse(
                manifestObject()
                    .put(
                        "behaviorHints",
                        JSONObject()
                            .put("adult", false)
                            .put("configurable", true)
                            .put("configurationRequired", true)
                            .put("unknownHint", "ignored"),
                    ).put("nexo", JSONObject().put("configure", "https://settings.example.org/configurable-books")),
            )

        assertEquals(false, parsed.behaviorHints?.adult)
        assertTrue(parsed.behaviorHints?.configurable == true)
        assertTrue(parsed.behaviorHints?.configurationRequired == true)
        assertEquals("https://settings.example.org/configurable-books", parsed.nexo?.configure)

        val defaults =
            parse(
                manifestObject()
                    .put("behaviorHints", JSONObject().put("adult", true).put("unknownHint", "ignored")),
            )
        assertEquals(true, defaults.behaviorHints?.adult)
        assertFalse(defaults.behaviorHints?.configurable == true)
        assertFalse(defaults.behaviorHints?.configurationRequired == true)
        assertNull(defaults.nexo?.configure)
        assertNull(parse(manifestObject()).behaviorHints)
    }

    @Test
    fun `parseManifestV3 accepts configurationRequired true without rejecting the manifest`() {
        val parsed =
            parse(
                manifestObject().put(
                    "behaviorHints",
                    JSONObject().put("configurationRequired", true),
                ),
            )

        assertTrue(parsed.behaviorHints?.configurationRequired == true)
        assertFalse(parsed.behaviorHints?.configurable == true)
    }

    @Test
    fun `parseManifestV3 rejects non-boolean behaviorHints config fields`() {
        val invalidValues = listOf<Any>("yes", 1, JSONObject.NULL)
        for (value in invalidValues) {
            assertEquals(
                AddonFetchErrorCode.INVALID_MANIFEST,
                codeOf {
                    parse(manifestObject().put("behaviorHints", JSONObject().put("configurable", value)))
                },
            )
            assertEquals(
                AddonFetchErrorCode.INVALID_MANIFEST,
                codeOf {
                    parse(manifestObject().put("behaviorHints", JSONObject().put("configurationRequired", value)))
                },
            )
        }
    }

    @Test
    fun `parseManifestV3 rejects a non-https or oversized nexo configure URL`() {
        val oversized = "https://example.org/" + "a".repeat(2048)
        val invalidValues = listOf<Any>("http://example.org/configure", "not a url", 42, oversized)
        for (value in invalidValues) {
            assertEquals(
                AddonFetchErrorCode.INVALID_MANIFEST,
                codeOf { parse(manifestObject().put("nexo", JSONObject().put("configure", value))) },
            )
        }
    }

    @Test
    fun `resolveConfigureUrl defaults to base configure and keeps configured path prefix`() {
        assertEquals(
            "https://a.test/configure",
            AddonTemplates.resolveConfigureUrl("https://a.test/manifest.json"),
        )
        assertEquals(
            "https://a.test/addons/x/config123/configure",
            AddonTemplates.resolveConfigureUrl("https://a.test/addons/x/config123/manifest.json"),
        )
        assertEquals(
            "https://a.test/addons/x/configure",
            AddonTemplates.resolveConfigureUrl("https://a.test/addons/x/manifest.json/"),
        )
    }

    @Test
    fun `resolveConfigureUrl uses a valid https override and falls back otherwise`() {
        val configured = "https://a.test/addons/x/config123/manifest.json"
        assertEquals(
            "https://settings.example.org/x",
            AddonTemplates.resolveConfigureUrl(configured, "https://settings.example.org/x"),
        )
        for (override in listOf(null, "", "http://settings.example.org/x", "not a url")) {
            assertEquals(
                "https://a.test/addons/x/config123/configure",
                AddonTemplates.resolveConfigureUrl(configured, override),
            )
        }
    }

    @Test
    fun `configured addon base keeps the config path segment in the routed base and routes`() {
        val configuredUrl = "https://a.test/addons/x/config123/manifest.json"
        assertEquals("https://a.test/addons/x/config123", AddonTemplates.resolveAddonBase(configuredUrl))
        assertEquals(
            "https://a.test/addons/x/config123/catalog/book/popular.json",
            AddonTemplates.buildRoutedUrl(
                configuredUrl,
                ResourceRequest(resource = "catalog", type = "book", id = "popular"),
            ),
        )
    }

    @Test
    fun `configured url hashes the full url to a distinct addonId`() {
        val configuredUrl = "https://a.test/addons/x/config123/manifest.json"
        val rootUrl = "https://a.test/addons/x/manifest.json"
        assertEquals("ce9bee890fc37e74", AddonId.fromUrl(configuredUrl))
        assertEquals("e4c102565d59f90b", AddonId.fromUrl(rootUrl))
        assertNotEquals(AddonId.fromUrl(configuredUrl), AddonId.fromUrl(rootUrl))
    }
}
