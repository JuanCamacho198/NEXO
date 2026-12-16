package com.nexo.domain.discover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * S1: the topic rail rotation is a pure function of the LOCAL calendar day.
 * The index advances exactly one slot per day, is stable within a day, and the
 * two-entry window wraps at the end of the curated list.
 */
class TopicRotationTest {
    @Test
    fun rotation_hasTenCuratedTopicsInDesktopOrder() {
        assertEquals(10, TOPIC_ROTATION.size)
        assertEquals(
            listOf(
                "science-fiction",
                "adventure",
                "history",
                "travel",
                "poetry",
                "philosophy",
                "drama",
                "romance",
                "mystery",
                "horror",
            ),
            TOPIC_ROTATION.map { it.slug },
        )
    }

    @Test
    fun rotation_pinsTheTwoRequiredLeadingShelves() {
        // The target names these two explicitly; both are members and both lead.
        assertEquals("science fiction", TOPIC_ROTATION[0].term)
        assertEquals("adventure", TOPIC_ROTATION[1].term)
        // Measured-thinnest term stays last so it never leads a day.
        assertEquals("horror", TOPIC_ROTATION.last().term)
    }

    @Test
    fun rotation_termsAreCleanTopicValues() {
        for (entry in TOPIC_ROTATION) {
            assertTrue("term must not be blank", entry.term.isNotBlank())
            assertTrue("term must not carry a colon: ${entry.term}", ':' !in entry.term)
            assertNotEquals("popular", entry.term)
            assertTrue("key must be namespaced: ${entry.titleKey}", entry.titleKey.startsWith("discover_rail_topic_"))
        }
    }

    @Test
    fun startIndex_firstThreeDaysShareTheFirstWindow() {
        val year = 2026
        assertEquals(0, startIndexFor(LocalDate.of(year, 1, 1)))
        assertEquals(0, startIndexFor(LocalDate.of(year, 1, 2)))
        assertEquals(0, startIndexFor(LocalDate.of(year, 1, 3)))
        assertEquals(2, startIndexFor(LocalDate.of(year, 1, 4)))
    }

    @Test
    fun startIndex_advancesByOnePairEveryThreeDays() {
        assertEquals(2, startIndexFor(LocalDate.of(2026, 1, 6)))
        assertEquals(4, startIndexFor(LocalDate.of(2026, 1, 7)))
        assertEquals(8, startIndexFor(LocalDate.of(2026, 1, 15)))
        assertEquals(0, startIndexFor(LocalDate.of(2026, 1, 16)))
    }

    @Test
    fun startIndex_isStableForTheSameDay() {
        val date = LocalDate.of(2026, 7, 15)
        assertEquals(startIndexFor(date), startIndexFor(date))
        assertEquals(startIndexFor(date), startIndexFor(LocalDate.of(2026, 7, 15)))
    }

    @Test
    fun startIndex_windowsCountLocalDayOfYearAcrossMonthBoundaries() {
        // Jan 31 and Feb 1 are days 31 and 32, both in window 10 (days 31-33).
        assertEquals(startIndexFor(LocalDate.of(2026, 1, 31)), startIndexFor(LocalDate.of(2026, 2, 1)))
        assertEquals(startIndexFor(LocalDate.of(2026, 1, 31)), startIndexFor(LocalDate.of(2026, 2, 2)))
    }

    @Test
    fun entriesFor_returnsTwoConsecutiveTopicsFromTheStartIndex() {
        val date = LocalDate.of(2026, 1, 1)
        val start = startIndexFor(date)
        val entries = entriesFor(date)
        assertEquals(DISCOVER_RAIL_COUNT, entries.size)
        assertEquals(2, DISCOVER_RAIL_COUNT)
        assertEquals(TOPIC_ROTATION[start], entries[0])
        assertEquals(TOPIC_ROTATION[(start + 1) % 10], entries[1])
    }

    @Test
    fun entriesFor_holdsTheSameTopicsForThreeDays() {
        // May 19-21 are days 139-141: one window. May 22 opens the next one.
        val window = (19..21).map { entriesFor(LocalDate.of(2026, 5, it)).map { e -> e.slug } }
        assertEquals(1, window.toSet().size)
        assertNotEquals(window.first(), entriesFor(LocalDate.of(2026, 5, 22)).map { it.slug })
    }

    @Test
    fun entriesFor_nextWindowSharesNoTopicWithThePreviousOne() {
        val before = entriesFor(LocalDate.of(2026, 1, 3)).map { it.slug }.toSet()
        val after = entriesFor(LocalDate.of(2026, 1, 4)).map { it.slug }.toSet()
        assertEquals(emptySet<String>(), before intersect after)
    }

    @Test
    fun entriesFor_fullCycleTakesFifteenDays() {
        val dayOne = entriesFor(LocalDate.of(2026, 1, 1)).map { it.slug }
        val daySixteen = entriesFor(LocalDate.of(2026, 1, 16)).map { it.slug }
        assertEquals(dayOne, daySixteen)
    }

    @Test
    fun entriesFor_everyTopicAppearsOncePerCycle() {
        val shown = (0L until 15L step 3).flatMap { entriesFor(LocalDate.of(2026, 1, 1).plusDays(it)).map { e -> e.slug } }
        assertEquals(TOPIC_ROTATION.map { it.slug }.sorted(), shown.sorted())
    }

    @Test
    fun entriesFor_neverRepeatsATopicWithinADay() {
        for (dayOfYear in 1..30) {
            val slugs = entriesFor(LocalDate.ofYearDay(2026, dayOfYear)).map { it.slug }
            assertEquals(DISCOVER_RAIL_COUNT, slugs.toSet().size)
        }
    }

    @Test
    fun entriesFor_wideWindowWrapsAroundTheEndOfTheList() {
        // Day 10 is window 3; three shelves per window start at 9 (horror) and wrap.
        val entries = entriesFor(LocalDate.of(2026, 1, 10), count = 3)
        assertEquals(listOf("horror", "science-fiction", "adventure"), entries.map { it.slug })
    }

    @Test
    fun entriesFor_supportsACustomCount() {
        val entries = entriesFor(LocalDate.of(2026, 1, 1), count = 1)
        assertEquals(1, entries.size)
        assertTrue(entries.size <= TOPIC_ROTATION.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun entriesFor_rejectsACountAboveTheListLength() {
        entriesFor(LocalDate.of(2026, 1, 1), count = TOPIC_ROTATION.size + 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun entriesFor_rejectsAZeroCount() {
        entriesFor(LocalDate.of(2026, 1, 1), count = 0)
    }
}
