package com.nexo.presentation.viewmodel

import com.nexo.domain.model.DictionaryWord
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** How the saved-words list is ordered. */
enum class DictionarySort { RECENT, ALPHABETICAL }

/** Header of one block of the saved-words list; the UI resolves it to localized text. */
sealed interface DictionarySectionKey {
    data object Today : DictionarySectionKey

    data object Yesterday : DictionarySectionKey

    /** Two to six days ago. */
    data object LastSevenDays : DictionarySectionKey

    /** [month] is 1-based (January = 1). */
    data class Month(
        val year: Int,
        val month: Int,
    ) : DictionarySectionKey

    /** Accent-folded uppercase initial, or `#` for words that do not start with a letter. */
    data class Letter(
        val letter: String,
    ) : DictionarySectionKey
}

data class DictionarySection(
    val key: DictionarySectionKey,
    val words: List<DictionaryWord>,
)

/**
 * Pure list shaping for the dictionary screen: filtering, ordering and sectioning. Kept free of
 * Android types so it is unit-testable on the JVM.
 */
internal object DictionaryListBuilder {
    private const val YESTERDAY_DAYS = 1L
    private const val WEEK_DAYS = 6L
    private const val NON_LETTER_SECTION = "#"

    fun build(
        words: List<DictionaryWord>,
        query: String,
        missingDefinitionOnly: Boolean,
        hiddenIds: Set<String>,
        sort: DictionarySort,
    ): List<DictionaryWord> {
        val folded = fold(query.trim())
        val filtered =
            words.filter { word ->
                word.id !in hiddenIds &&
                    (!missingDefinitionOnly || word.definition.isNullOrBlank()) &&
                    (folded.isEmpty() || word.matches(folded))
            }
        return sort(filtered, sort)
    }

    fun sections(
        words: List<DictionaryWord>,
        sort: DictionarySort,
        nowMillis: Long,
        zone: ZoneId,
    ): List<DictionarySection> {
        val today = localDate(nowMillis, zone)
        return words
            .groupBy { word ->
                when (sort) {
                    DictionarySort.RECENT -> recencyKey(word.addedAtEpochMillis, today, zone)
                    DictionarySort.ALPHABETICAL -> letterKey(word.word)
                }
            }.map { (key, group) -> DictionarySection(key, group) }
    }

    /** Lowercases and strips diacritics so "indice" finds "Índice". */
    fun fold(text: String): String =
        Normalizer
            .normalize(text, Normalizer.Form.NFD)
            .replace(DIACRITICS, "")
            .lowercase()

    private fun sort(
        words: List<DictionaryWord>,
        sort: DictionarySort,
    ): List<DictionaryWord> =
        when (sort) {
            DictionarySort.RECENT -> words.sortedByDescending { it.addedAtEpochMillis }
            DictionarySort.ALPHABETICAL ->
                words.sortedWith(compareBy<DictionaryWord> { fold(it.word) }.thenBy { it.word })
        }

    private fun DictionaryWord.matches(foldedQuery: String): Boolean =
        fold(word).contains(foldedQuery) ||
            definition?.let { fold(it).contains(foldedQuery) } == true ||
            translation?.let { fold(it).contains(foldedQuery) } == true

    private fun recencyKey(
        epochMillis: Long,
        today: LocalDate,
        zone: ZoneId,
    ): DictionarySectionKey {
        val date = localDate(epochMillis, zone)
        val daysAgo = ChronoUnit.DAYS.between(date, today)
        return when {
            daysAgo <= 0L -> DictionarySectionKey.Today
            daysAgo == YESTERDAY_DAYS -> DictionarySectionKey.Yesterday
            daysAgo <= WEEK_DAYS -> DictionarySectionKey.LastSevenDays
            else -> DictionarySectionKey.Month(date.year, date.monthValue)
        }
    }

    private fun letterKey(word: String): DictionarySectionKey {
        val initial = fold(word.trim()).firstOrNull()
        val letter = if (initial != null && initial.isLetter()) initial.uppercase() else NON_LETTER_SECTION
        return DictionarySectionKey.Letter(letter)
    }

    private fun localDate(
        epochMillis: Long,
        zone: ZoneId,
    ): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()

    private val DIACRITICS = Regex("\\p{Mn}+")
}
