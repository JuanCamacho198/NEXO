package com.nexo.data.metadata

/**
 * Pure-Kotlin ISBN-13 / ISBN-10 extractor with strict checksum validation.
 *
 * Valid ISBN-10 values are automatically normalized to their canonical 13-digit
 * ISBN-13 form (`978...`) so downstream metadata enrichment receives a uniform
 * 13-digit identifier.
 */
object IsbnExtractor {
    const val DEFAULT_SCAN_CHAR_LIMIT = 15_000

    private const val ISBN_10_LENGTH = 10
    private const val ISBN_13_LENGTH = 13
    private const val ISBN_10_PREFIX_DIGITS = 9
    private const val ISBN_13_DATA_DIGITS = 12
    private const val ISBN_10_MODULUS = 11
    private const val ISBN_13_MODULUS = 10
    private const val ISBN_13_ODD_WEIGHT = 3
    private const val ISBN_10_CHECK_X_VALUE = 10

    private val PREFIX_REGEX =
        Regex("""^(?:urn:isbn:|e-?isbn(?:-?(?:10|13))?|isbn(?:-?(?:10|13))?)\s*:?\s*""", RegexOption.IGNORE_CASE)

    private val SEPARATOR_REGEX = Regex("""[-\s\u2010-\u2015\u2212]+""")

    private val LABELED_ISBN_REGEX =
        Regex(
            """(?i)\b(?:e-?isbn|isbn|international\s+standard\s+book\s+number)(?:\s*-?\s*(?:13|10))?\s*[:#]?\s*""" +
                """((?:97[89][-\s\u2010-\u2015\u2212]?)?(?:\d[-\s\u2010-\u2015\u2212]?){9}[\dXx])\b""",
        )

    private val BARE_ISBN_13_REGEX =
        Regex("""(?<![0-9A-Za-z])(97[89][-\s\u2010-\u2015\u2212]?(?:\d[-\s\u2010-\u2015\u2212]?){9}\d)(?![0-9A-Za-z])""")

    /**
     * Validates a raw ISBN-13 or ISBN-10 string (with optional `urn:isbn:` prefix,
     * hyphens, or spaces) and returns its canonical 13-digit ISBN-13, or `null`
     * if invalid.
     */
    fun normalize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val strippedPrefix = PREFIX_REGEX.replace(raw.trim(), "")
        val compact = SEPARATOR_REGEX.replace(strippedPrefix, "").uppercase()
        return when (compact.length) {
            ISBN_13_LENGTH -> compact.takeIf(::isValidIsbn13)
            ISBN_10_LENGTH -> isbn10ToIsbn13(compact)
            else -> null
        }
    }

    /**
     * Extracts the first valid ISBN-13 from a list of identifier values,
     * preferring native ISBN-13 values over converted ISBN-10 values.
     */
    fun extractFromIdentifiers(candidates: Iterable<String>): String? {
        var fallbackFromIsbn10: String? = null
        for (raw in candidates) {
            val strippedPrefix = PREFIX_REGEX.replace(raw.trim(), "")
            val compact = SEPARATOR_REGEX.replace(strippedPrefix, "").uppercase()
            if (compact.length == ISBN_13_LENGTH && isValidIsbn13(compact)) {
                return compact
            }
            if (fallbackFromIsbn10 == null && compact.length == ISBN_10_LENGTH) {
                fallbackFromIsbn10 = isbn10ToIsbn13(compact)
            }
        }
        return fallbackFromIsbn10
    }

    /**
     * Scans the beginning of plain text (up to [maxChars]) for a valid ISBN.
     *
     * Labeled matches (`ISBN ...`) are checked first (accepting both ISBN-13
     * and ISBN-10), followed by unlabeled `978`/`979` ISBN-13 matches. Bare
     * 10-digit numbers without an ISBN label are intentionally ignored to avoid
     * false positives on phone numbers and IDs.
     */
    fun extractFromText(
        text: String?,
        maxChars: Int = DEFAULT_SCAN_CHAR_LIMIT,
    ): String? {
        if (text.isNullOrBlank() || maxChars <= 0) return null
        val window = if (text.length > maxChars) text.substring(0, maxChars) else text

        var labeledIsbn10: String? = null
        for (match in LABELED_ISBN_REGEX.findAll(window)) {
            val candidate = SEPARATOR_REGEX.replace(match.groupValues[1], "").uppercase()
            if (candidate.length == ISBN_13_LENGTH && isValidIsbn13(candidate)) {
                return candidate
            }
            if (labeledIsbn10 == null && candidate.length == ISBN_10_LENGTH) {
                labeledIsbn10 = isbn10ToIsbn13(candidate)
            }
        }

        for (match in BARE_ISBN_13_REGEX.findAll(window)) {
            val candidate = SEPARATOR_REGEX.replace(match.groupValues[1], "")
            if (isValidIsbn13(candidate)) {
                return candidate
            }
        }

        return labeledIsbn10
    }

    /** Returns true when [digits] is a 13-digit `978`/`979` ISBN with a valid check digit. */
    fun isValidIsbn13(digits: String): Boolean {
        if (digits.length != ISBN_13_LENGTH) return false
        if (!digits.startsWith("978") && !digits.startsWith("979")) return false
        if (!digits.all { it in '0'..'9' }) return false

        var sum = 0
        for (index in 0 until ISBN_13_DATA_DIGITS) {
            val digit = digits[index] - '0'
            val weight = if (index % 2 == 0) 1 else ISBN_13_ODD_WEIGHT
            sum += digit * weight
        }
        val expectedCheck = (ISBN_13_MODULUS - (sum % ISBN_13_MODULUS)) % ISBN_13_MODULUS
        return expectedCheck == (digits[ISBN_13_DATA_DIGITS] - '0')
    }

    /** Returns true when [digits] is a 10-character ISBN-10 with a valid modulo-11 check digit. */
    fun isValidIsbn10(digits: String): Boolean {
        if (digits.length != ISBN_10_LENGTH) return false
        var sum = 0
        for (index in 0 until ISBN_10_PREFIX_DIGITS) {
            val ch = digits[index]
            if (ch !in '0'..'9') return false
            sum += (ch - '0') * (ISBN_10_LENGTH - index)
        }
        val lastChar = digits[ISBN_10_PREFIX_DIGITS]
        val checkValue =
            when {
                lastChar in '0'..'9' -> lastChar - '0'
                lastChar == 'X' || lastChar == 'x' -> ISBN_10_CHECK_X_VALUE
                else -> return false
            }
        sum += checkValue
        return sum % ISBN_10_MODULUS == 0
    }

    /** Converts a valid 10-character ISBN-10 into its 13-digit `978` ISBN-13 equivalent. */
    fun isbn10ToIsbn13(isbn10: String): String? {
        val compact = SEPARATOR_REGEX.replace(isbn10.trim(), "").uppercase()
        if (!isValidIsbn10(compact)) return null
        val core = "978" + compact.substring(0, ISBN_10_PREFIX_DIGITS)
        var sum = 0
        for (index in 0 until ISBN_13_DATA_DIGITS) {
            val digit = core[index] - '0'
            val weight = if (index % 2 == 0) 1 else ISBN_13_ODD_WEIGHT
            sum += digit * weight
        }
        val checkDigit = (ISBN_13_MODULUS - (sum % ISBN_13_MODULUS)) % ISBN_13_MODULUS
        return core + checkDigit
    }
}
