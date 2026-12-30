package com.nexo.domain.notification

/**
 * Pure error-hygiene classifiers shared by [NotificationStore] and toast sinks
 * so raw JVM/Android/JS exceptions and stack traces stay in developer logs
 * instead of polluting the user-facing notification bell or toasts.
 */
object NotificationErrorHygiene {
    private val RAW_TECHNICAL_ERROR_PATTERNS: List<Regex> =
        listOf(
            // JVM / Kotlin / Android exception prefixes (e.g. "Exception:", "IllegalStateException:", "java.io.IOException:")
            Regex("""\b(?:[A-Za-z0-9_$.]+)?(?:Exception|Error)\s*:"""),
            // Standalone common JVM / Android exception & error class names
            Regex(
                """\b(?:IllegalStateException|IllegalArgumentException|NullPointerException|RuntimeException|""" +
                    """IndexOutOfBoundsException|ClassCastException|ConcurrentModificationException|""" +
                    """CancellationException|NoSuchElementException|UnsupportedOperationException|""" +
                    """SecurityException|OutOfMemoryError|StackOverflowError|AssertionError)\b""",
            ),
            // Stack trace frames and chained cause headers
            Regex("""(?m)^\s*at\s+[A-Za-z0-9_$.]+\([^)]*:\d+\)"""),
            Regex("""(?m)^\s*at\s+[a-z][A-Za-z0-9_$.]+\.[A-Za-z0-9_$<>]+\("""),
            Regex("""\bCaused by:\s*[A-Za-z0-9_$.]+"""),
            // Benign / raw WebView & JS runtime errors (parity with Desktop errorHygiene)
            Regex("""\bResizeObserver\b""", RegexOption.IGNORE_CASE),
            Regex("""\bAbortError\b""", RegexOption.IGNORE_CASE),
            Regex("""\bUnhandled Promise\b""", RegexOption.IGNORE_CASE),
            Regex("""^Script error\.?$""", RegexOption.IGNORE_CASE),
            Regex("""\bChunkLoadError\b""", RegexOption.IGNORE_CASE),
            Regex("""\bCannot (?:read|set) propert(?:y|ies) of (?:null|undefined)\b""", RegexOption.IGNORE_CASE),
            Regex("""\bis not a function\b""", RegexOption.IGNORE_CASE),
            Regex("""\bis not defined\b""", RegexOption.IGNORE_CASE),
        )

    /**
     * Returns true when [text] looks like a raw technical exception or stack
     * trace that belongs in developer logs, never in user-facing UI surfaces.
     */
    fun isRawTechnicalErrorText(text: String?): Boolean {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return RAW_TECHNICAL_ERROR_PATTERNS.any { pattern -> pattern.containsMatchIn(trimmed) }
    }

    /** Returns true when any parameter value carries a raw technical error or stack trace. */
    fun containsRawTechnicalError(params: Map<String, String>?): Boolean {
        if (params.isNullOrEmpty()) return false
        return params.values.any { value -> isRawTechnicalErrorText(value) }
    }
}
