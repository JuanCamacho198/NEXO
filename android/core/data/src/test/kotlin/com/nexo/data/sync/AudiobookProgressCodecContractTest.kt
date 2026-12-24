package com.nexo.data.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** Runs every shared audiobook progress case in `packages/sync-contract-fixtures/`. */
class AudiobookProgressCodecContractTest {
    @Test
    fun `audiobook progress cases match the shared contract`() {
        val cases =
            Json
                .parseToJsonElement(locateFixture("audiobook-progress.json").readText())
                .jsonObject
                .getValue("cases")
                .jsonArray
        assertEquals(26, cases.size)
        val failures =
            cases.mapNotNull { element ->
                val case = element.jsonObject
                val input = case.getValue("input").jsonObject
                val expected = case.getValue("expected")
                val actual =
                    runCatching { actualOf(input) }
                        .getOrElse { JsonPrimitive("threw $it") }
                if (matches(actual, expected)) {
                    null
                } else {
                    "${case.getValue("name").jsonPrimitive.content}: expected $expected, got $actual"
                }
            }
        if (failures.isNotEmpty()) fail("audiobook-progress.json:\n" + failures.joinToString("\n"))
    }

    private fun actualOf(input: JsonObject): JsonElement =
        when (val op = input.getValue("op").jsonPrimitive.content) {
            "write" -> {
                val tracks =
                    input.getValue("tracks").jsonArray.map { track ->
                        val obj = track.jsonObject
                        AudiobookProgressTrack(
                            fileName = obj.getValue("fileName").jsonPrimitive.content,
                            durationMs = obj.getValue("durationMs").jsonPrimitive.longOrNull!!,
                        )
                    }
                val result =
                    AudiobookProgressCodec.write(
                        trackIndex = input.getValue("trackIndex").jsonPrimitive.int,
                        positionMs = input.getValue("positionMs").jsonPrimitive.longOrNull!!,
                        tracks = tracks,
                    )
                if (result == null) {
                    JsonNull
                } else {
                    buildJsonObject {
                        put("cfiLocation", result.cfiLocation)
                        put("percentage", result.percentage)
                        put("locatorJson", Json.parseToJsonElement(result.locatorJson))
                    }
                }
            }
            "read" -> {
                val position = AudiobookProgressCodec.read(input.getValue("cfiLocation").jsonPrimitive.content)
                if (position == null) {
                    JsonNull
                } else {
                    buildJsonObject {
                        put("trackIndex", position.trackIndex)
                        put("positionMs", position.positionMs)
                    }
                }
            }
            "open" -> {
                val opened =
                    AudiobookProgressCodec.open(
                        rowOf(input["local"]),
                        rowOf(input["remote"]),
                    )
                if (opened == null) {
                    JsonNull
                } else {
                    buildJsonObject {
                        put("trackIndex", opened.trackIndex)
                        put("positionMs", opened.positionMs)
                        put("from", opened.from)
                    }
                }
            }
            else -> error("unknown op $op")
        }

    private fun rowOf(element: JsonElement?): AudiobookProgressRow? {
        if (element == null || element is JsonNull) return null
        val obj = element.jsonObject
        return AudiobookProgressRow(
            cfiLocation = obj.getValue("cfiLocation").jsonPrimitive.content,
            updatedAt = obj.getValue("updatedAt").jsonPrimitive.content,
        )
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
}
