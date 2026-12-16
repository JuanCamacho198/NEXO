package com.nexo.data.sync

import com.nexo.data.remote.sync.LastWriteWinsConflictResolver
import com.nexo.data.remote.sync.VersionedSyncRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Runs the shared sync rule cases in `packages/sync-contract-fixtures/` against the Android
 * implementations; desktop runs the same files (`syncContract.test.ts`). A divergent case must
 * return exactly its recorded `android` answer, so the recorded disagreement stays true.
 * The PDF bookmark file runs in `:app` (`BookmarkLocationContractTest`), where the code lives.
 */
class SyncContractTest {
    @Test
    fun `last-write-wins cases`() {
        val resolver = LastWriteWinsConflictResolver<Record>()
        runContract("last-write-wins.json") { input ->
            val local = input.jsonObject["local"]?.takeUnless { it is JsonNull }?.let(::record)
            val remote = record(input.jsonObject.getValue("remote"))
            val winner = resolver.resolve(local, remote)
            JsonPrimitive(
                when {
                    winner === remote -> "remote"
                    winner === local -> "local"
                    else -> "neither"
                },
            )
        }
    }

    @Test
    fun `locator cases`() {
        runContract("locator.json") { element ->
            val input = element.jsonObject
            when (val op = input.string("op")) {
                "normalizeHref" -> JsonPrimitive(LocatorCodec.normalizeHref(input.string("href")!!))
                "parseSpineIndex" -> JsonPrimitive(LocatorCodec.parseSpineIndex(input.string("cfi")))
                "locatorFromCfi" ->
                    LocatorCodec
                        .locatorFromCfi(
                            input.strings("readingOrder"),
                            input.string("cfi"),
                            input["chapter"]?.takeUnless { it is JsonNull }?.jsonObject?.let {
                                LocatorChapterMetric(
                                    chapterChars = it.getValue("chapterChars").jsonPrimitive.int,
                                    charOffset = it.getValue("charOffset").jsonPrimitive.int,
                                )
                            },
                        ).toJson()
                "deriveLocatorForChapter" ->
                    LocatorCodec
                        .deriveLocatorForChapter(input.strings("readingOrder"), input.string("chapterHref"))
                        .toJson()
                "locatorFromJson" -> LocatorCodec.locatorFromJson(input.string("json")).toJson()
                "normalizeLocatorJson" -> JsonPrimitive(LocatorCodec.normalizeLocatorJson(input.string("json")))
                "locatorToJson" -> JsonPrimitive(LocatorCodec.locatorToJson(locator(input.getValue("locator").jsonObject)))
                "charOffsetToProgression" ->
                    JsonPrimitive(
                        LocatorCodec.charOffsetToProgression(
                            input.getValue("charOffset").jsonPrimitive.int,
                            input.getValue("chapterChars").jsonPrimitive.int,
                        ),
                    )
                else -> error("unknown op $op")
            }
        }
    }

    @Test
    fun `highlight rect payload cases`() {
        runContract("highlight-rect.json") { input ->
            when (val value = input.jsonObject.getValue("value")) {
                is JsonObject -> JsonPrimitive(HighlightRectCodec.jsonToStored(value))
                is JsonPrimitive -> HighlightRectCodec.storedToJson(value.takeUnless { it is JsonNull }?.content) ?: JsonNull
                else -> error("unsupported value $value")
            }
        }
    }

    private data class Record(
        override val recordId: String,
        override val updatedAtEpochMillis: Long,
        override val deletedAtEpochMillis: Long?,
    ) : VersionedSyncRecord

    private fun record(element: JsonElement): Record {
        val obj = element.jsonObject
        return Record(
            recordId = obj.string("recordId")!!,
            updatedAtEpochMillis = obj.getValue("updatedAtEpochMillis").jsonPrimitive.longOrNull!!,
            deletedAtEpochMillis = obj["deletedAtEpochMillis"]?.jsonPrimitive?.longOrNull,
        )
    }

    private fun locator(obj: JsonObject): CanonicalLocator {
        val locations = obj["locations"]?.jsonObject
        return CanonicalLocator(
            href = obj.string("href")!!,
            type = obj.string("type")!!,
            locations =
                LocatorLocations(
                    progression = locations?.get("progression")?.jsonPrimitive?.double,
                    fragment = locations?.string("fragment"),
                ),
        )
    }

    private fun CanonicalLocator?.toJson(): JsonElement {
        val loc = this ?: return JsonNull
        return buildJsonObject {
            put("href", loc.href)
            put("type", loc.type)
            put(
                "locations",
                buildJsonObject {
                    loc.locations.progression?.let { put("progression", it) }
                    loc.locations.fragment?.let { put("fragment", it) }
                },
            )
        }
    }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

    private fun JsonObject.strings(key: String): List<String> = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun runContract(
        file: String,
        actualOf: (JsonElement) -> JsonElement,
    ) {
        val cases =
            Json
                .parseToJsonElement(locateFixture(file).readText())
                .jsonObject
                .getValue("cases")
                .jsonArray
        assertTrue(
            "$file keeps at least 5 shared cases",
            cases.count { it.jsonObject["divergent"]?.jsonPrimitive?.content != "true" } >= 5,
        )
        val failures =
            cases.mapNotNull { element ->
                val case = element.jsonObject
                val divergent = case["divergent"]?.jsonPrimitive?.content == "true"
                val expected = case.getValue(if (divergent) "android" else "expected")
                val actual = runCatching { actualOf(case.getValue("input")) }.getOrElse { JsonPrimitive("threw $it") }
                val label = if (divergent) "DIVERGENT (recorded android answer)" else "shared"
                if (matches(actual, expected)) null else "$label ${case.string("name")}: expected $expected, got $actual"
            }
        if (failures.isNotEmpty()) fail("$file:\n" + failures.joinToString("\n"))
    }

    /**
     * JSON text returned where an object is expected is compared after parsing (org.json writes
     * `/` as `\/`, the same JSON); numbers compare by value, so `0` equals `0.0`.
     */
    private fun matches(
        actual: JsonElement,
        expected: JsonElement,
    ): Boolean {
        if (expected is JsonObject && actual is JsonPrimitive && actual.isString) {
            return matches(runCatching { Json.parseToJsonElement(actual.content) }.getOrElse { return false }, expected)
        }
        return when (expected) {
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
}
