package com.nexo.domain.dictionary

import com.nexo.domain.model.DictionaryWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class DictionarySrsTest {
    private val now = 1_700_000_000_000L
    private val dayMs = 86_400_000L

    private fun word(
        id: String,
        wordText: String = "word-$id",
        addedAt: Long = 1_000L,
        definition: String? = "def-$id",
        quote: String? = null,
        sourceBookId: String? = null,
        srsStage: Int = 0,
        nextReviewAt: Long? = null,
        lastReviewedAt: Long? = null,
    ) = DictionaryWord(
        id = id,
        word = wordText,
        addedAtEpochMillis = addedAt,
        definition = definition,
        quote = quote,
        sourceBookId = sourceBookId,
        srsStage = srsStage,
        nextReviewAtEpochMillis = nextReviewAt,
        lastReviewedAtEpochMillis = lastReviewedAt,
    )

    @Test
    fun `computeNextReview AGAIN always resets to stage 0 and schedules immediately`() {
        for (stage in 0..5) {
            val outcome = computeNextReview(stage, ReviewRating.AGAIN, now)
            assertEquals("stage $stage -> 0", 0, outcome.srsStage)
            assertEquals(now, outcome.nextReviewAtEpochMillis)
            assertEquals(now, outcome.lastReviewedAtEpochMillis)
        }
    }

    @Test
    fun `computeNextReview GOOD advances by 1 up to stage 5 with Leitner intervals`() {
        val expected =
            listOf(
                0 to (1 to 1L),
                1 to (2 to 3L),
                2 to (3 to 7L),
                3 to (4 to 14L),
                4 to (5 to 30L),
                5 to (5 to 30L),
            )
        for ((current, target) in expected) {
            val (expectedStage, expectedDays) = target
            val outcome = computeNextReview(current, ReviewRating.GOOD, now)
            assertEquals("GOOD from $current", expectedStage, outcome.srsStage)
            assertEquals(now + expectedDays * dayMs, outcome.nextReviewAtEpochMillis)
            assertEquals(now, outcome.lastReviewedAtEpochMillis)
        }
    }

    @Test
    fun `computeNextReview EASY advances by 2 up to stage 5 with Leitner intervals`() {
        val expected =
            listOf(
                0 to (2 to 3L),
                1 to (3 to 7L),
                2 to (4 to 14L),
                3 to (5 to 30L),
                4 to (5 to 30L),
                5 to (5 to 30L),
            )
        for ((current, target) in expected) {
            val (expectedStage, expectedDays) = target
            val outcome = computeNextReview(current, ReviewRating.EASY, now)
            assertEquals("EASY from $current", expectedStage, outcome.srsStage)
            assertEquals(now + expectedDays * dayMs, outcome.nextReviewAtEpochMillis)
            assertEquals(now, outcome.lastReviewedAtEpochMillis)
        }
    }

    @Test
    fun `computeNextReview clamps out-of-range input stages defensively`() {
        val fromNegative = computeNextReview(-3, ReviewRating.GOOD, now)
        assertEquals(1, fromNegative.srsStage)
        assertEquals(now + 1 * dayMs, fromNegative.nextReviewAtEpochMillis)

        val fromTooHigh = computeNextReview(99, ReviewRating.GOOD, now)
        assertEquals(5, fromTooHigh.srsStage)
        assertEquals(now + 30 * dayMs, fromTooHigh.nextReviewAtEpochMillis)
    }

    @Test
    fun `isDueForReview treats null, past, and exact now as due, and future as not due`() {
        assertTrue(isDueForReview(word("never", nextReviewAt = null), now))
        assertTrue(isDueForReview(word("past", nextReviewAt = now - 1L), now))
        assertTrue(isDueForReview(word("exact", nextReviewAt = now), now))
        assertFalse(isDueForReview(word("future", nextReviewAt = now + 1L), now))
    }

    @Test
    fun `countDueWords counts only due entries`() {
        val words =
            listOf(
                word("a", nextReviewAt = null),
                word("b", nextReviewAt = now - 5_000L),
                word("c", nextReviewAt = now),
                word("d", nextReviewAt = now + 10_000L),
            )
        assertEquals(3, countDueWords(words, now))
    }

    @Test
    fun `buildReviewQueue filters due words and sorts by stage, nextReviewAt nulls-first, addedAt`() {
        val words =
            listOf(
                word("future-stage0", addedAt = 100L, srsStage = 0, nextReviewAt = now + dayMs),
                word("stage2-due", addedAt = 100L, srsStage = 2, nextReviewAt = now - 100L),
                word("stage0-scheduled-late", addedAt = 100L, srsStage = 0, nextReviewAt = now - 10L),
                word("stage0-scheduled-early", addedAt = 500L, srsStage = 0, nextReviewAt = now - 500L),
                word("stage0-null-newer", addedAt = 2_000L, srsStage = 0, nextReviewAt = null),
                word("stage0-null-older", addedAt = 1_000L, srsStage = 0, nextReviewAt = null),
                word("stage1-due", addedAt = 50L, srsStage = 1, nextReviewAt = now),
            )

        val dueQueue = buildReviewQueue(words, now, includeAll = false)
        assertEquals(
            listOf(
                "stage0-null-older",
                "stage0-null-newer",
                "stage0-scheduled-early",
                "stage0-scheduled-late",
                "stage1-due",
                "stage2-due",
            ),
            dueQueue.map { it.id },
        )

        val allQueue = buildReviewQueue(words, now, includeAll = true)
        assertEquals(
            listOf(
                "stage0-null-older",
                "stage0-null-newer",
                "stage0-scheduled-early",
                "stage0-scheduled-late",
                "future-stage0",
                "stage1-due",
                "stage2-due",
            ),
            allQueue.map { it.id },
        )
    }

    @Test
    fun `buildReviewQueue filters by bookIdFilter when provided`() {
        val words =
            listOf(
                word("b1-due", sourceBookId = "book-1", srsStage = 0, nextReviewAt = null),
                word("b1-future", sourceBookId = "book-1", srsStage = 2, nextReviewAt = now + dayMs),
                word("b2-due", sourceBookId = "book-2", srsStage = 0, nextReviewAt = null),
                word("no-book", sourceBookId = null, srsStage = 0, nextReviewAt = null),
            )

        assertEquals(
            listOf("b1-due"),
            buildReviewQueue(words, now, includeAll = false, bookIdFilter = "book-1").map { it.id },
        )
        assertEquals(
            listOf("b1-due", "b1-future"),
            buildReviewQueue(words, now, includeAll = true, bookIdFilter = "book-1").map { it.id },
        )
    }

    @Test
    fun `maskWordInQuote masks case and accent insensitively on word boundaries`() {
        assertEquals(
            "Todo lo que nace está condenado a lo _____.",
            maskWordInQuote("Todo lo que nace está condenado a lo efímero.", "Efímero"),
        )
        assertEquals(
            "Un instante _____ y otro _____.",
            maskWordInQuote("Un instante efimero y otro EFÍMERO.", "efímero"),
        )
        // Does not mask substrings inside larger words
        assertEquals(
            "En su _____ casada.",
            maskWordInQuote("En su casa casada.", "casa"),
        )
        // Handles blank inputs gracefully
        assertEquals("Sin cambios", maskWordInQuote("Sin cambios", "   "))
        assertEquals("   ", maskWordInQuote("   ", "casa"))
    }

    @Test
    fun `canUseCloze requires non-blank quote containing a maskable occurrence`() {
        assertTrue(
            canUseCloze(
                word(
                    id = "1",
                    wordText = "Efímero",
                    quote = "Todo es efímero en este mundo.",
                ),
            ),
        )
        assertFalse(canUseCloze(word(id = "2", wordText = "Efímero", quote = null)))
        assertFalse(canUseCloze(word(id = "3", wordText = "Efímero", quote = "   ")))
        assertFalse(
            canUseCloze(
                word(
                    id = "4",
                    wordText = "Efímero",
                    quote = "Esta cita no contiene la palabra.",
                ),
            ),
        )
    }

    @Test
    fun `computeVocabularyMastery aggregates stages, due, and incomplete counts`() {
        val words =
            listOf(
                word("n1", srsStage = 0, nextReviewAt = null, definition = null),
                word("n2", srsStage = 0, nextReviewAt = now + dayMs, definition = "   "),
                word("l1", srsStage = 1, nextReviewAt = now - 1L, definition = "def"),
                word("l2", srsStage = 3, nextReviewAt = now + dayMs, definition = "def"),
                word("m1", srsStage = 4, nextReviewAt = now + dayMs, definition = "def"),
                word("m2", srsStage = 5, nextReviewAt = now, definition = "def"),
            )

        val mastery = computeVocabularyMastery(words, now)

        assertEquals(6, mastery.total)
        assertEquals(2, mastery.newCount)
        assertEquals(2, mastery.learningCount)
        assertEquals(2, mastery.masteredCount)
        assertEquals(3, mastery.dueCount)
        assertEquals(2, mastery.incompleteCount)
    }

    @Test
    fun `computeReviewStreakDays counts consecutive days ending today or yesterday`() {
        val zone = ZoneOffset.UTC

        fun dayMillis(
            date: String,
            hour: Int = 12,
        ): Long =
            LocalDate
                .parse(date)
                .atTime(hour, 0)
                .toInstant(zone)
                .toEpochMilli()

        val todayMillis = dayMillis("2026-12-21", hour = 15)

        // No reviews -> 0
        assertEquals(0, computeReviewStreakDays(listOf(word("a")), todayMillis, zone))

        // Reviewed today, yesterday, and 2 days ago (with duplicate on yesterday) -> 3
        val threeDayWords =
            listOf(
                word("a", lastReviewedAt = dayMillis("2026-12-21", 9)),
                word("b", lastReviewedAt = dayMillis("2026-12-20", 10)),
                word("c", lastReviewedAt = dayMillis("2026-12-20", 18)),
                word("d", lastReviewedAt = dayMillis("2026-12-19", 11)),
                // Gap on Dec 18 breaks older days
                word("e", lastReviewedAt = dayMillis("2026-12-17", 11)),
            )
        assertEquals(3, computeReviewStreakDays(threeDayWords, todayMillis, zone))

        // Not yet reviewed today, but reviewed yesterday and day before -> 2
        val yesterdayStreak =
            listOf(
                word("a", lastReviewedAt = dayMillis("2026-12-20", 20)),
                word("b", lastReviewedAt = dayMillis("2026-12-19", 8)),
            )
        assertEquals(2, computeReviewStreakDays(yesterdayStreak, todayMillis, zone))

        // Last review 2 days ago -> streak broken (0)
        val brokenStreak = listOf(word("a", lastReviewedAt = dayMillis("2026-12-19", 20)))
        assertEquals(0, computeReviewStreakDays(brokenStreak, todayMillis, zone))
    }

    @Test
    fun `ReviewMode exposes STANDARD, CLOZE, and REVERSE`() {
        assertEquals(listOf(ReviewMode.STANDARD, ReviewMode.CLOZE, ReviewMode.REVERSE), ReviewMode.entries)
    }
}
