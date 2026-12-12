package com.nexo.presentation.screen.reader.quote

import kotlin.math.roundToInt

const val QUOTE_MAX_CHARS = 600

enum class QuoteFormat(
    val width: Int,
    val height: Int,
    val maxCardRatio: Float,
    val upwardBias: Float,
) {
    POST(width = 1080, height = 1350, maxCardRatio = 0.8f, upwardBias = 0.04f),
    STORY(width = 1080, height = 1920, maxCardRatio = 0.7f, upwardBias = 0f),
}

enum class QuotePaper(
    val base: Int,
    val ink: Int,
) {
    IVORY(0xFFF6F0E1.toInt(), 0xFF2B2620.toInt()),
    WHITE(0xFFFFFFFF.toInt(), 0xFF1B1B1F.toInt()),
    KRAFT(0xFFC9A87C.toInt(), 0xFF3A2A18.toInt()),
    PARCHMENT(0xFFEADBB8.toInt(), 0xFF3B2F1E.toInt()),
    LINED(0xFFFFFDF7.toInt(), 0xFF22252B.toInt()),
    NIGHT(0xFF16181D.toInt(), 0xFFEDE6D6.toInt()),
}

val DEFAULT_QUOTE_PAPER = QuotePaper.IVORY
val DEFAULT_QUOTE_FORMAT = QuoteFormat.POST

const val CARD_WIDTH_RATIO = 0.84f
const val CARD_PADDING = 72
const val CARD_RADIUS = 28f
const val QUOTE_START_SIZE = 60
const val QUOTE_MIN_SIZE = 34
const val QUOTE_SIZE_STEP = 2
const val QUOTE_LINE_HEIGHT = 1.4f
const val DIVIDER_GAP = 40
const val DIVIDER_HEIGHT = 2
const val THUMB_WIDTH = 56
const val THUMB_HEIGHT = 84
const val ATTRIBUTION_TEXT_HEIGHT = 76
const val FOOTER_BOTTOM_OFFSET = 48

private const val ELLIPSIS = "…"

fun normalizeQuote(raw: String): String = raw.replace(Regex("\\s+"), " ").trim()

fun isQuoteTooLong(raw: String): Boolean = normalizeQuote(raw).length > QUOTE_MAX_CHARS

private const val FNV_OFFSET = 2166136261L
private const val FNV_PRIME = 16777619L
private const val UINT_MASK = 0xFFFFFFFFL

fun seedFor(id: String): Long {
    var hash = FNV_OFFSET
    for (ch in id) {
        hash = ((hash xor ch.code.toLong()) * FNV_PRIME) and UINT_MASK
    }
    return hash
}

typealias Measure = (text: String, size: Float) -> Float

fun wrapText(
    text: String,
    maxWidth: Float,
    size: Float,
    measure: Measure,
): List<String> {
    val lines = mutableListOf<String>()
    var current = ""
    for (word in text.split(' ').filter { it.isNotEmpty() }) {
        val candidate = if (current.isEmpty()) word else "$current $word"
        if (current.isNotEmpty() && measure(candidate, size) > maxWidth) {
            lines += current
            current = word
        } else {
            current = candidate
        }
    }
    if (current.isNotEmpty()) lines += current
    return lines
}

data class QuoteFit(
    val size: Float,
    val lineHeight: Float,
    val lines: List<String>,
    val truncated: Boolean,
) {
    val height: Float get() = lines.size * lineHeight
}

private fun fits(
    lineCount: Int,
    size: Float,
    maxHeight: Float,
): Boolean = lineCount * size * QUOTE_LINE_HEIGHT <= maxHeight

private fun fitOf(
    lines: List<String>,
    size: Float,
    truncated: Boolean,
) = QuoteFit(size, size * QUOTE_LINE_HEIGHT, lines, truncated)

fun fitQuote(
    text: String,
    maxWidth: Float,
    maxHeight: Float,
    measure: Measure,
): QuoteFit {
    var size = QUOTE_START_SIZE
    while (size >= QUOTE_MIN_SIZE) {
        val lines = wrapText(text, maxWidth, size.toFloat(), measure)
        if (fits(lines.size, size.toFloat(), maxHeight)) return fitOf(lines, size.toFloat(), false)
        size -= QUOTE_SIZE_STEP
    }
    val minSize = QUOTE_MIN_SIZE.toFloat()
    val words = text.split(' ').filter { it.isNotEmpty() }
    var count = words.size
    while (count > 1) {
        count -= 1
        val lines = wrapText(words.take(count).joinToString(" ") + ELLIPSIS, maxWidth, minSize, measure)
        if (fits(lines.size, minSize, maxHeight)) return fitOf(lines, minSize, true)
    }
    return fitOf(listOf((words.firstOrNull() ?: "") + ELLIPSIS), minSize, true)
}

data class QuoteRect(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
)

data class QuoteCardLayout(
    val width: Int,
    val height: Int,
    val card: QuoteRect,
    val textX: Float,
    val textWidth: Float,
    val quoteTop: Float,
    val dividerY: Float,
    val attributionTop: Float,
    val attributionHeight: Int,
    val footerBaseline: Float,
)

fun attributionHeight(hasCover: Boolean): Int = if (hasCover) THUMB_HEIGHT else ATTRIBUTION_TEXT_HEIGHT

private fun cardOverhead(hasCover: Boolean): Int = CARD_PADDING * 2 + DIVIDER_GAP * 2 + DIVIDER_HEIGHT + attributionHeight(hasCover)

fun cardTextWidth(format: QuoteFormat): Float = (format.width * CARD_WIDTH_RATIO).roundToInt() - CARD_PADDING * 2f

fun maxQuoteHeight(
    format: QuoteFormat,
    hasCover: Boolean,
): Float = format.height * format.maxCardRatio - cardOverhead(hasCover)

fun computeLayout(
    format: QuoteFormat,
    hasCover: Boolean,
    quoteHeight: Float,
): QuoteCardLayout {
    val cardW = (format.width * CARD_WIDTH_RATIO).roundToInt()
    val cardH = (quoteHeight + cardOverhead(hasCover)).roundToInt()
    val cardX = ((format.width - cardW) / 2f).roundToInt()
    val cardY = ((format.height - cardH) / 2f - format.height * format.upwardBias).roundToInt()
    val quoteTop = (cardY + CARD_PADDING).toFloat()
    val dividerY = quoteTop + quoteHeight + DIVIDER_GAP
    return QuoteCardLayout(
        width = format.width,
        height = format.height,
        card = QuoteRect(cardX.toFloat(), cardY.toFloat(), cardW.toFloat(), cardH.toFloat()),
        textX = (cardX + CARD_PADDING).toFloat(),
        textWidth = (cardW - CARD_PADDING * 2).toFloat(),
        quoteTop = quoteTop,
        dividerY = dividerY,
        attributionTop = dividerY + DIVIDER_HEIGHT + DIVIDER_GAP,
        attributionHeight = attributionHeight(hasCover),
        footerBaseline = (format.height - FOOTER_BOTTOM_OFFSET).toFloat(),
    )
}

data class QuotePrefs(
    val paper: QuotePaper = DEFAULT_QUOTE_PAPER,
    val format: QuoteFormat = DEFAULT_QUOTE_FORMAT,
)
