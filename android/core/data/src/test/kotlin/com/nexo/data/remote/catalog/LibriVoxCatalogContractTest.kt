package com.nexo.data.remote.catalog

import com.nexo.domain.model.CatalogBook
import com.nexo.domain.model.CatalogMediaType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Runs every shared LibriVox normalization case in `packages/sync-contract-fixtures/`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibriVoxCatalogContractTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `librivox catalog cases match the shared contract`() {
        val cases =
            Json
                .parseToJsonElement(locateFixture("librivox-catalog.json").readText())
                .jsonObject
                .getValue("cases")
                .jsonArray
        assertTrue("fixture keeps shared cases", cases.size >= 3)
        val failures =
            cases.mapNotNull { element ->
                val case = element.jsonObject
                val input = case.getValue("input").jsonObject
                val expected = case.getValue("expected")
                val actual =
                    runCatching {
                        val dto = json.decodeFromString<LibriVoxBookDto>(input.getValue("json").toString())
                        val rss = input["rss"]?.let { if (it is JsonNull) null else it.jsonPrimitive.content }
                        mapLibriVoxBook(dto, rss)?.toJsonProjection() ?: JsonNull
                    }.getOrElse { JsonPrimitive("threw $it") }
                if (matches(actual, expected)) {
                    null
                } else {
                    "${case.getValue("name").jsonPrimitive.content}: expected $expected, got $actual"
                }
            }
        if (failures.isNotEmpty()) fail("librivox-catalog.json:\n" + failures.joinToString("\n"))
    }

    @Test
    fun `language filter maps ISO codes to LibriVox display names`() {
        assertEquals("Spanish", librivoxLanguageName("es"))
        assertEquals("English", librivoxLanguageName("en"))
        assertEquals("French", librivoxLanguageName("fr"))
        assertEquals("German", librivoxLanguageName("de"))
        assertEquals("Portuguese", librivoxLanguageName("pt"))
        assertEquals("Italian", librivoxLanguageName("it"))
        assertEquals("es", librivoxLanguageCode("Spanish"))
        assertEquals(CatalogMediaType.BOOK, CatalogMediaType.BOOK)
    }

    private fun CatalogBook.toJsonProjection(): JsonElement {
        val encoded = json.encodeToJsonElement(CatalogBook.serializer(), this).jsonObject
        return JsonObject(encoded.filterKeys { it in AUDIOBOOK_FIELDS })
    }

    private fun matches(
        actual: JsonElement,
        expected: JsonElement,
    ): Boolean =
        when (expected) {
            is JsonNull -> actual is JsonNull
            is JsonObject ->
                actual is JsonObject &&
                    actual.keys == expected.keys &&
                    expected.all { (key, value) -> matches(actual.getValue(key), value) }
            is JsonArray ->
                actual is JsonArray &&
                    actual.size == expected.size &&
                    expected.indices.all { matches(actual[it], expected[it]) }
            is JsonPrimitive ->
                when {
                    actual !is JsonPrimitive || actual is JsonNull -> false
                    expected.isString -> actual.isString && actual.content == expected.content
                    expected.doubleOrNull != null -> !actual.isString && actual.doubleOrNull == expected.doubleOrNull
                    else -> !actual.isString && actual.content == expected.content
                }
        }

    private fun locateFixture(file: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "packages/sync-contract-fixtures/$file")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$file not found above ${System.getProperty("user.dir")}")
    }

    private companion object {
        val AUDIOBOOK_FIELDS =
            setOf(
                "id",
                "provider",
                "mediaType",
                "title",
                "authors",
                "languages",
                "coverUrl",
                "durationSeconds",
                "chapterCount",
                "tracks",
            )
    }
}
