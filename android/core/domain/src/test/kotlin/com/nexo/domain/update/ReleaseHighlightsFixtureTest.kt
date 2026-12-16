package com.nexo.domain.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Runs the SAME shared fixture as desktop
 * (`packages/release-notes-fixtures/release-notes-fixtures.json`).
 */
class ReleaseHighlightsFixtureTest {
    private fun fixtureFile(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "packages/release-notes-fixtures/release-notes-fixtures.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("release-notes-fixtures.json not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun sharedFixture_matchesTheReleaseNotesContract() {
        val cases = Json.parseToJsonElement(fixtureFile().readText()).jsonArray
        assertTrue("shared fixture must pin the load-bearing cases", cases.size >= 8)
        for (element in cases) {
            val case = element.jsonObject
            val expected = case.getValue("expected").jsonArray.map { it.jsonPrimitive.content }
            assertEquals(
                case.getValue("name").jsonPrimitive.content,
                expected,
                releaseHighlights(case.getValue("input").jsonPrimitive.content),
            )
        }
    }
}
