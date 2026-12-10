package com.nexo.domain.text

data class SynopsisSpan(
    val text: String,
    val em: Boolean = false,
    val strong: Boolean = false,
)

typealias SynopsisBlock = List<SynopsisSpan>

private val NAMED_ENTITIES: Map<String, String> =
    mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to " ",
        "mdash" to "—",
        "ndash" to "–",
        "hellip" to "…",
        "lsquo" to "‘",
        "rsquo" to "’",
        "sbquo" to "‚",
        "ldquo" to "“",
        "rdquo" to "”",
        "bdquo" to "„",
        "laquo" to "«",
        "raquo" to "»",
        "lsaquo" to "‹",
        "rsaquo" to "›",
        "copy" to "©",
        "reg" to "®",
        "trade" to "™",
        "deg" to "°",
        "middot" to "·",
        "bull" to "•",
        "shy" to "",
        "zwj" to "",
        "zwnj" to "",
        "thinsp" to " ",
        "ensp" to " ",
        "emsp" to " ",
        "iexcl" to "¡",
        "iquest" to "¿",
        "aacute" to "á",
        "eacute" to "é",
        "iacute" to "í",
        "oacute" to "ó",
        "uacute" to "ú",
        "Aacute" to "Á",
        "Eacute" to "É",
        "Iacute" to "Í",
        "Oacute" to "Ó",
        "Uacute" to "Ú",
        "ntilde" to "ñ",
        "Ntilde" to "Ñ",
        "uuml" to "ü",
        "Uuml" to "Ü",
        "auml" to "ä",
        "ouml" to "ö",
        "Auml" to "Ä",
        "Ouml" to "Ö",
        "euml" to "ë",
        "iuml" to "ï",
        "agrave" to "à",
        "egrave" to "è",
        "igrave" to "ì",
        "ograve" to "ò",
        "ugrave" to "ù",
        "acirc" to "â",
        "ecirc" to "ê",
        "icirc" to "î",
        "ocirc" to "ô",
        "ucirc" to "û",
        "ccedil" to "ç",
        "Ccedil" to "Ç",
        "szlig" to "ß",
        "aelig" to "æ",
        "oelig" to "œ",
        "oslash" to "ø",
        "aring" to "å",
    )

private val BLOCK_TAGS =
    setOf(
        "p",
        "br",
        "div",
        "li",
        "ul",
        "ol",
        "blockquote",
        "section",
        "article",
        "header",
        "footer",
        "h1",
        "h2",
        "h3",
        "h4",
        "h5",
        "h6",
        "hr",
        "tr",
        "table",
        "dd",
        "dt",
        "pre",
    )
private val EM_TAGS = setOf("em", "i")
private val STRONG_TAGS = setOf("strong", "b")

private val TAG_PATTERN = Regex("<(/?)([a-zA-Z][a-zA-Z0-9-]*)\\b[^>]*>")
private val PARAGRAPH_BREAK = Regex("\\n[^\\S\\n]*\\n")
private val ENTITY_PATTERN = Regex("&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]*);")
private val DOUBLE_AMP = Regex("&amp;(?=#?[a-zA-Z0-9]+;)")
private val ESCAPED_TAG = Regex("&lt;(/?[a-zA-Z][^<>]*?)&gt;")
private val COMMENT = Regex("<!--[\\s\\S]*?(-->|$)")
private val NON_CONTENT = Regex("<(script|style|template|noscript)\\b[\\s\\S]*?(</\\1\\s*>|$)", RegexOption.IGNORE_CASE)
private val DANGLING_TAG = Regex("<[a-zA-Z/][^>]*$")
private val WHITESPACE = Regex("\\s+")

private fun decodeEntities(text: String): String =
    ENTITY_PATTERN.replace(text) { match ->
        val body = match.groupValues[1]
        if (body.startsWith("#")) {
            val hex = body[1] == 'x' || body[1] == 'X'
            val code = body.substring(if (hex) 2 else 1).toIntOrNull(if (hex) 16 else 10)
            if (code == null || code <= 0 || code > 0x10FFFF) {
                match.value
            } else {
                String(Character.toChars(code))
            }
        } else {
            NAMED_ENTITIES[body] ?: match.value
        }
    }

private fun unescapeLayers(raw: String): String {
    var text = raw
    repeat(3) {
        val next = DOUBLE_AMP.replace(text, "&")
        if (next == text) return@repeat
        text = next
    }
    return ESCAPED_TAG.replace(text) { "<${it.groupValues[1]}>" }
}

private fun stripNonContent(text: String): String = DANGLING_TAG.replace(NON_CONTENT.replace(COMMENT.replace(text, " "), " "), " ")

private fun finishBlock(spans: List<SynopsisSpan>): SynopsisBlock? {
    val merged = mutableListOf<SynopsisSpan>()
    var endsWithSpace = true
    for (span in spans) {
        var text = WHITESPACE.replace(span.text, " ")
        if (endsWithSpace) text = text.trimStart()
        if (text.isEmpty()) continue
        endsWithSpace = text.endsWith(" ")
        val last = merged.lastOrNull()
        if (last != null && last.em == span.em && last.strong == span.strong) {
            merged[merged.lastIndex] = last.copy(text = last.text + text)
        } else {
            merged += span.copy(text = text)
        }
    }
    while (merged.isNotEmpty()) {
        val end = merged.last()
        val trimmed = end.text.trimEnd()
        if (trimmed.isNotEmpty()) {
            merged[merged.lastIndex] = end.copy(text = trimmed)
            break
        }
        merged.removeAt(merged.lastIndex)
    }
    return merged.takeIf { it.isNotEmpty() }
}

fun synopsisToBlocks(raw: String?): List<SynopsisBlock> {
    if (raw == null || raw.isBlank()) return emptyList()
    val source = stripNonContent(unescapeLayers(raw))

    val blocks = mutableListOf<SynopsisBlock>()
    var current = mutableListOf<SynopsisSpan>()
    var emDepth = 0
    var strongDepth = 0

    fun breakBlock() {
        finishBlock(current)?.let(blocks::add)
        current = mutableListOf()
    }

    fun pushText(chunk: String) {
        PARAGRAPH_BREAK.split(chunk.replace("\r\n", "\n")).forEachIndexed { index, piece ->
            if (index > 0) breakBlock()
            val text = decodeEntities(piece)
            if (text.isNotEmpty()) current.add(SynopsisSpan(text, emDepth > 0, strongDepth > 0))
        }
    }

    var cursor = 0
    for (match in TAG_PATTERN.findAll(source)) {
        pushText(source.substring(cursor, match.range.first))
        cursor = match.range.last + 1
        val closing = match.groupValues[1] == "/"
        val name = match.groupValues[2].lowercase()
        when {
            name in BLOCK_TAGS -> breakBlock()
            name in EM_TAGS -> emDepth = maxOf(0, emDepth + if (closing) -1 else 1)
            name in STRONG_TAGS -> strongDepth = maxOf(0, strongDepth + if (closing) -1 else 1)
        }
    }
    pushText(source.substring(cursor))
    breakBlock()
    return blocks
}
