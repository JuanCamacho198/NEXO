package com.nexo.domain.dictionary

import com.nexo.domain.model.DictionaryWord
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId

/**
 * Self-assessment rating chosen by the user after flipping a dictionary flashcard.
 * Mirrors Desktop's Leitner 0-5 SRS contract 1:1.
 */
enum class ReviewRating {
    AGAIN,
    GOOD,
    EASY,
}

/**
 * Presentation mode for dictionary flashcard review sessions.
 */
enum class ReviewMode {
    STANDARD,
    CLOZE,
    REVERSE,
}

/**
 * Pure result of applying a [ReviewRating] to a word's current SRS stage.
 */
data class SrsOutcome(
    val srsStage: Int,
    val nextReviewAtEpochMillis: Long,
    val lastReviewedAtEpochMillis: Long,
)

/**
 * Aggregate mastery breakdown across a user's vocabulary.
 *
 * - `newCount`: `srsStage == 0`
 * - `learningCount`: `srsStage in 1..3`
 * - `masteredCount`: `srsStage >= 4`
 * - `dueCount`: words due at `nowEpochMillis`
 * - `incompleteCount`: words missing a definition (`definition.isNullOrBlank()`)
 */
data class VocabularyMastery(
    val total: Int,
    val newCount: Int,
    val learningCount: Int,
    val masteredCount: Int,
    val dueCount: Int,
    val incompleteCount: Int,
)

private const val MAX_SRS_STAGE = 5
private const val MASTERED_MIN_STAGE = 4
private const val DAY_MS = 86_400_000L
private const val CLOZE_BLANK = "_____"
private val COMBINING_MARKS_REGEX = Regex("\\p{Mn}+")

/** Interval in days for each target Leitner stage (0..5). */
private val INTERVAL_DAYS_BY_STAGE = intArrayOf(0, 1, 3, 7, 14, 30)

/**
 * Computes the next Leitner 0-5 SRS state for [currentStage] given [rating] at [nowEpochMillis].
 *
 * - `AGAIN`: resets stage to 0 and schedules immediately (`nowEpochMillis`).
 * - `GOOD`: advances stage by 1 (capped at 5) and schedules `INTERVAL_DAYS_BY_STAGE[stage]` days ahead.
 * - `EASY`: advances stage by 2 (capped at 5) and schedules `INTERVAL_DAYS_BY_STAGE[stage]` days ahead.
 */
fun computeNextReview(
    currentStage: Int,
    rating: ReviewRating,
    nowEpochMillis: Long,
): SrsOutcome {
    val safeStage = currentStage.coerceIn(0, MAX_SRS_STAGE)
    val nextStage =
        when (rating) {
            ReviewRating.AGAIN -> 0
            ReviewRating.GOOD -> (safeStage + 1).coerceAtMost(MAX_SRS_STAGE)
            ReviewRating.EASY -> (safeStage + 2).coerceAtMost(MAX_SRS_STAGE)
        }
    val nextReviewAt = nowEpochMillis + INTERVAL_DAYS_BY_STAGE[nextStage] * DAY_MS
    return SrsOutcome(
        srsStage = nextStage,
        nextReviewAtEpochMillis = nextReviewAt,
        lastReviewedAtEpochMillis = nowEpochMillis,
    )
}

/**
 * Returns true when [word] has never been scheduled or its scheduled review time has passed.
 */
fun isDueForReview(
    word: DictionaryWord,
    nowEpochMillis: Long,
): Boolean {
    val nextReviewAt = word.nextReviewAtEpochMillis
    return nextReviewAt == null || nextReviewAt <= nowEpochMillis
}

/**
 * Counts how many words in [words] are due for review at [nowEpochMillis].
 */
fun countDueWords(
    words: List<DictionaryWord>,
    nowEpochMillis: Long,
): Int = words.count { isDueForReview(it, nowEpochMillis) }

/**
 * Builds the deterministic flashcard review queue:
 * - When [bookIdFilter] is non-null, keeps only words captured from that book.
 * - When [includeAll] is false, keeps only words due at [nowEpochMillis].
 * - Sorts by `srsStage` ASC, then `nextReviewAtEpochMillis` ASC (nulls first), then `addedAtEpochMillis` ASC.
 */
fun buildReviewQueue(
    words: List<DictionaryWord>,
    nowEpochMillis: Long,
    includeAll: Boolean = false,
    bookIdFilter: String? = null,
): List<DictionaryWord> {
    val scoped = if (bookIdFilter != null) words.filter { it.sourceBookId == bookIdFilter } else words
    val candidates = if (includeAll) scoped else scoped.filter { isDueForReview(it, nowEpochMillis) }
    return candidates.sortedWith(
        compareBy<DictionaryWord> { it.srsStage }
            .thenBy(nullsFirst()) { it.nextReviewAtEpochMillis }
            .thenBy { it.addedAtEpochMillis },
    )
}

/**
 * Masks whole-word occurrences of [word] inside [quote] with `"_____"`, matching
 * case-insensitively and diacritic-insensitively while preserving the original
 * quote text everywhere else.
 */
fun maskWordInQuote(
    quote: String,
    word: String,
): String {
    val trimmedWord = word.trim()
    if (quote.isBlank() || trimmedWord.isEmpty()) return quote
    val normalizedTarget = foldForMatch(trimmedWord)
    if (normalizedTarget.isEmpty()) return quote

    val (foldedQuote, indexMap) = foldWithIndexMap(quote)
    if (foldedQuote.length < normalizedTarget.length) return quote

    val matches = mutableListOf<IntRange>()
    var searchFrom = 0
    while (searchFrom <= foldedQuote.length - normalizedTarget.length) {
        val found = foldedQuote.indexOf(normalizedTarget, startIndex = searchFrom)
        if (found < 0) break
        val endExclusive = found + normalizedTarget.length
        val startBoundaryOk = found == 0 || !foldedQuote[found - 1].isLetterOrDigit()
        val endBoundaryOk = endExclusive == foldedQuote.length || !foldedQuote[endExclusive].isLetterOrDigit()
        if (startBoundaryOk && endBoundaryOk) {
            val origStart = indexMap[found]
            val origEnd = if (endExclusive < indexMap.size) indexMap[endExclusive] else quote.length
            matches += origStart until origEnd
            searchFrom = endExclusive
        } else {
            searchFrom = found + 1
        }
    }

    if (matches.isEmpty()) return quote

    val out = StringBuilder(quote.length)
    var cursor = 0
    for (range in matches) {
        if (range.first > cursor) {
            out.append(quote, cursor, range.first)
        }
        out.append(CLOZE_BLANK)
        cursor = range.last + 1
    }
    if (cursor < quote.length) {
        out.append(quote, cursor, quote.length)
    }
    return out.toString()
}

/**
 * Returns true when [word] has a non-blank quote containing a maskable occurrence
 * of [word.word], making it eligible for [ReviewMode.CLOZE].
 */
fun canUseCloze(word: DictionaryWord): Boolean {
    val quote = word.quote ?: return false
    if (quote.isBlank() || word.word.isBlank()) return false
    return maskWordInQuote(quote, word.word) != quote
}

/**
 * Computes the [VocabularyMastery] summary for [words] at [nowEpochMillis].
 */
fun computeVocabularyMastery(
    words: List<DictionaryWord>,
    nowEpochMillis: Long,
): VocabularyMastery {
    var newCount = 0
    var learningCount = 0
    var masteredCount = 0
    var dueCount = 0
    var incompleteCount = 0

    for (word in words) {
        val stage = word.srsStage.coerceIn(0, MAX_SRS_STAGE)
        when {
            stage == 0 -> newCount++
            stage >= MASTERED_MIN_STAGE -> masteredCount++
            else -> learningCount++
        }
        if (isDueForReview(word, nowEpochMillis)) {
            dueCount++
        }
        if (word.definition.isNullOrBlank()) {
            incompleteCount++
        }
    }

    return VocabularyMastery(
        total = words.size,
        newCount = newCount,
        learningCount = learningCount,
        masteredCount = masteredCount,
        dueCount = dueCount,
        incompleteCount = incompleteCount,
    )
}

/**
 * Computes the current consecutive-day review streak ending today (or yesterday,
 * if the user has not yet reviewed today) in [zoneId].
 */
fun computeReviewStreakDays(
    words: List<DictionaryWord>,
    nowEpochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
): Int {
    val reviewDates =
        words
            .mapNotNull { it.lastReviewedAtEpochMillis }
            .map { Instant.ofEpochMilli(it).atZone(zoneId).toLocalDate() }
            .toHashSet()
    if (reviewDates.isEmpty()) return 0

    val today = Instant.ofEpochMilli(nowEpochMillis).atZone(zoneId).toLocalDate()
    var cursor =
        when {
            today in reviewDates -> today
            today.minusDays(1) in reviewDates -> today.minusDays(1)
            else -> return 0
        }

    var streak = 0
    while (cursor in reviewDates) {
        streak++
        cursor = cursor.minusDays(1)
    }
    return streak
}

private fun foldForMatch(text: String): String =
    Normalizer
        .normalize(text, Normalizer.Form.NFD)
        .replace(COMBINING_MARKS_REGEX, "")
        .lowercase()

/**
 * Produces a diacritic-stripped, lowercased version of [text] alongside a parallel
 * index list mapping each folded character back to its starting code unit in [text].
 */
private fun foldWithIndexMap(text: String): Pair<String, IntArray> {
    val folded = StringBuilder(text.length)
    val indices = ArrayList<Int>(text.length)
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val charCount = Character.charCount(cp)
        val piece = String(Character.toChars(cp))
        val stripped = foldForMatch(piece)
        for (ch in stripped) {
            folded.append(ch)
            indices.add(i)
        }
        i += charCount
    }
    return folded.toString() to indices.toIntArray()
}
