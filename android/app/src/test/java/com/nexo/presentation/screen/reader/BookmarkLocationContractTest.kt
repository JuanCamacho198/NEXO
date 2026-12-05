package com.nexo.presentation.screen.reader

import com.nexo.domain.model.Bookmark
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Runs `packages/sync-contract-fixtures/bookmark-location.json` on Android; desktop runs the same
 * file. A divergent case must return exactly its recorded `android` answer.
 *
 * op `write` has no Android function to call: `BookmarkManager` builds `"pdfpage:$currentPdfPage"`
 * inline from the 0-based page, so [writeLocation] mirrors that template.
 */
class BookmarkLocationContractTest {
    @Test
    fun `PDF bookmark location cases`() {
        val cases =
            Json
                .parseToJsonElement(locateFixture().readText())
                .jsonObject
                .getValue("cases")
                .jsonArray
                .map { it.jsonObject }
        assertTrue("at least 5 shared cases", cases.count { !it.isDivergent() } >= 5)
        val failures =
            cases.mapNotNull { case ->
                val expected = case.getValue(if (case.isDivergent()) "android" else "expected")
                val actual = actualOf(case.getValue("input").jsonObject)
                if (actual == expected) null else "${case["name"]}: expected $expected, got $actual"
            }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    private fun actualOf(input: JsonObject): JsonElement =
        when (val op = input.getValue("op").jsonPrimitive.content) {
            "read" -> JsonPrimitive(readPage(input.getValue("location").jsonPrimitive.content))
            "write" -> JsonPrimitive(writeLocation(input.getValue("page").jsonPrimitive.int))
            else -> error("unknown op $op")
        }

    private fun readPage(location: String): Int? =
        BookmarkSpots
            .spotOf(
                Bookmark(
                    id = "b",
                    bookId = "book",
                    cfiLocation = location,
                    titleOrSnippet = "",
                    updatedAtEpochMillis = 0L,
                    deletedAtEpochMillis = null,
                ),
            ).pdfPage
            ?.plus(1)

    private fun writeLocation(page: Int): String {
        val currentPdfPage = page - 1
        return "pdfpage:$currentPdfPage"
    }

    private fun JsonObject.isDivergent(): Boolean = this["divergent"]?.jsonPrimitive?.content == "true"

    private fun locateFixture(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "packages/sync-contract-fixtures/bookmark-location.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("bookmark-location.json not found above ${System.getProperty("user.dir")}")
    }
}
