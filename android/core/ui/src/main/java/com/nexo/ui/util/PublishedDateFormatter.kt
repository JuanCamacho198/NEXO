package com.nexo.ui.util

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val YearOnly = Regex("""\d{4}""")

/**
 * Localized publication date: full date for `yyyy-MM-dd`, month and year for `yyyy-MM`,
 * the bare year for `yyyy`; null when [iso] is blank or unparseable.
 */
fun formatPublishedDate(
    iso: String?,
    locale: Locale = Locale.getDefault(),
): String? {
    val value = iso?.trim().orEmpty()
    if (value.isEmpty()) return null
    if (YearOnly.matches(value)) return value
    val day = runCatching { LocalDate.parse(value.take(DAY_LENGTH)) }.getOrNull()
    if (day != null) return day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale))
    val month = runCatching { YearMonth.parse(value.take(MONTH_LENGTH)) }.getOrNull() ?: return null
    return month.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
}

private const val DAY_LENGTH = 10
private const val MONTH_LENGTH = 7
