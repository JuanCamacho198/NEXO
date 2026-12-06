package com.nexo.presentation.viewmodel

import com.nexo.domain.model.DictionaryMarkStyle
import com.nexo.domain.model.DictionaryWord

data class DictionaryMarks(
    val style: DictionaryMarkStyle,
    val words: List<String>,
) {
    companion object {
        val Empty = DictionaryMarks(DictionaryMarkStyle.OFF, emptyList())
    }
}

internal fun buildDictionaryMarks(
    style: DictionaryMarkStyle,
    saved: List<DictionaryWord>,
): DictionaryMarks {
    val seen = HashSet<String>()
    val words =
        saved
            .map { it.word.trim() }
            .filter { it.isNotEmpty() && it.none(Char::isWhitespace) }
            .filter { seen.add(it.lowercase()) }
    return DictionaryMarks(style, words)
}
