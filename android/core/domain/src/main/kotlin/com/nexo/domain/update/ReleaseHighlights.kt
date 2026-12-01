package com.nexo.domain.update

/** Conventional-commit types that describe work on the project, not news for a reader. */
private val NOT_NEWS = setOf("chore", "ci", "docs", "test", "refactor", "build", "style")

private val LIST_ITEM = Regex("""^\s*[*-]\s+(.*)$""")
private val COMMIT_TYPE = Regex("""^([a-zA-Z]+)(\([^)]*\))?!?:\s*(.*)$""")
private val BY_AUTHOR = Regex("""\s+by\s+@\S+(\s+in\s+\S+)?\s*$""")
private val TRAILING_URL = Regex("""\s+https?://\S+\s*$""")
private val TRAILING_PR = Regex("""\s+\(#\d+\)\s*$""")

/**
 * The changes an update prompt should show, from a GitHub-generated release
 * body. Shared with desktop; the rule and its cases live in
 * `packages/release-notes-fixtures`.
 */
fun releaseHighlights(markdown: String): List<String> {
    val highlights = mutableListOf<String>()
    val seen = mutableSetOf<String>()
    var inContributors = false
    for (line in markdown.lines()) {
        val trimmed = line.trim()
        if (trimmed.startsWith("#")) {
            inContributors = trimmed.trimStart('#').trim().equals("New Contributors", ignoreCase = true)
            continue
        }
        if (inContributors) continue
        val item = LIST_ITEM.find(line)?.groupValues?.get(1) ?: continue
        val highlight = highlightOf(item) ?: continue
        if (seen.add(highlight.lowercase())) highlights += highlight
    }
    return highlights
}

private fun highlightOf(item: String): String? {
    var text =
        item
            .replace(BY_AUTHOR, "")
            .replace(TRAILING_URL, "")
            .replace(TRAILING_PR, "")
            .trim()
    COMMIT_TYPE.find(text)?.let { match ->
        if (match.groupValues[1].lowercase() in NOT_NEWS) return null
        text = match.groupValues[3].trim()
    }
    if (text.isEmpty()) return null
    return text.replaceFirstChar { it.uppercaseChar() }
}
