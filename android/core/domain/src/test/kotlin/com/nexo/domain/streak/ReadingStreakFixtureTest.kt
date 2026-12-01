package com.nexo.domain.streak

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Runs the SAME shared fixture as desktop
 * (`packages/streak-fixtures/streak-fixtures.json`): if either client's rule
 * drifts, that client's test fails.
 */
class ReadingStreakFixtureTest {
    private fun fixtureFile(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "packages/streak-fixtures/streak-fixtures.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("streak-fixtures.json not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun sharedFixture_matchesTheAccountStreakContract() {
        val cases = Json.parseToJsonElement(fixtureFile().readText()).jsonArray
        assertTrue("shared fixture must pin the load-bearing cases", cases.size >= 10)
        for (element in cases) {
            val case = element.jsonObject
            val name = case.getValue("name").jsonPrimitive.content
            val minutesByDay =
                case.getValue("days").jsonObject.entries.associate { (day, minutes) ->
                    LocalDate.parse(day) to minutes.jsonPrimitive.int
                }
            val streak =
                ReadingStreakRule.compute(
                    minutesByDay = minutesByDay,
                    goalMinutes = case.getValue("goalMinutes").jsonPrimitive.int,
                    today = LocalDate.parse(case.getValue("today").jsonPrimitive.content),
                )
            val expected = case.getValue("expected").jsonObject
            assertEquals(name, expected.getValue("days").jsonPrimitive.int, streak.days)
            assertEquals(name, StreakStatus.valueOf(expected.getValue("status").jsonPrimitive.content), streak.status)
            assertEquals(name, expected.getValue("best").jsonPrimitive.int, streak.best)
        }
    }

    @Test
    fun recentDays_marksTheLastSevenDaysOldestFirst() {
        val today = LocalDate.of(2026, 12, 1)
        val streak =
            ReadingStreakRule.compute(
                mapOf(today to 20, today.minusDays(1) to 20, today.minusDays(6) to 20, today.minusDays(3) to 5),
                goalMinutes = 15,
                today = today,
            )
        assertEquals(listOf(true, false, false, false, false, true, true), streak.recentDays)
    }

    @Test
    fun minutesLeftToday_isWhatTheGoalStillAsks() {
        val today = LocalDate.of(2026, 12, 1)
        val streak = ReadingStreakRule.compute(mapOf(today to 6), goalMinutes = 15, today = today)
        assertEquals(6, streak.todayMinutes)
        assertEquals(9, streak.minutesLeftToday)
        val done = ReadingStreakRule.compute(mapOf(today to 20), goalMinutes = 15, today = today)
        assertEquals(0, done.minutesLeftToday)
    }
}
