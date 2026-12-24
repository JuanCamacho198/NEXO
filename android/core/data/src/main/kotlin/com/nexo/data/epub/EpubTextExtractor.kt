package com.nexo.data.epub

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipInputStream

/** One readable chapter of an EPUB after tags have been stripped. */
data class EpubTextChapter(
    val title: String,
    val paragraphs: List<String>,
) {
    val text: String get() = paragraphs.joinToString("\n\n")
}

/**
 * Lightweight, dependency-free EPUB text extraction for the Whispersync
 * companion: reads the OPF spine in order and cleans each XHTML content
 * document into paragraphs. Returns an empty list on malformed archives so the
 * UI can fail closed with a "no readable text" message instead of crashing.
 */
object EpubTextExtractor {
    private val ROOTFILE_REGEX = Regex("""<rootfile\b[^>]*full-path\s*=\s*["']([^"']+)["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val ITEM_REGEX = Regex("""<item\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ITEMREF_REGEX = Regex("""<itemref\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ATTR_REGEX = Regex("""([A-Za-z_:][\w:.-]*)\s*=\s*["']([^"']*)["']""")
    private val SCRIPT_STYLE_REGEX = Regex("""<(script|style|head)\b[^>]*>.*?</\1\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val BLOCK_BREAK_REGEX = Regex("""</(?:p|div|section|article|li|h[1-6]|blockquote|tr)\s*>|<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val TAG_REGEX = Regex("""<[^>]+>""")
    private val TITLE_REGEX = Regex("""<title\b[^>]*>(.*?)</title\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HEADING_REGEX = Regex("""<h[1-3]\b[^>]*>(.*?)</h[1-3]\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val NUMERIC_ENTITY_REGEX = Regex("""&#(?:x([0-9a-fA-F]+)|(\d+));""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun extract(file: File): List<EpubTextChapter> {
        if (!file.exists() || !file.isFile) return emptyList()
        return runCatching { extract(file.readBytes()) }.getOrDefault(emptyList())
    }

    fun extract(bytes: ByteArray): List<EpubTextChapter> {
        val entries = readZipEntries(bytes)
        if (entries.isEmpty()) return emptyList()
        val opfPath =
            entries["META-INF/container.xml"]
                ?.let { String(it, Charsets.UTF_8) }
                ?.let { ROOTFILE_REGEX.find(it)?.groupValues?.getOrNull(1) }
                ?.let(::normalizeEntryPath)
                ?: entries.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
                ?: return emptyList()
        val opfBytes = entries[opfPath] ?: return emptyList()
        val opf = String(opfBytes, Charsets.UTF_8)
        val manifest = mutableMapOf<String, String>()
        for (match in ITEM_REGEX.findAll(opf)) {
            val attrs = attrsOf(match.value)
            val id = attrs["id"]?.takeIf { it.isNotBlank() } ?: continue
            val href = attrs["href"]?.takeIf { it.isNotBlank() } ?: continue
            manifest[id] = resolveHref(opfPath, href)
        }
        val spineIds = ITEMREF_REGEX.findAll(opf).mapNotNull { attrsOf(it.value)["idref"] }.toList()
        if (spineIds.isEmpty()) return emptyList()
        val baseDir = opfPath.substringBeforeLast('/', "")
        val chapters = mutableListOf<EpubTextChapter>()
        spineIds.forEachIndexed { spineIndex, id ->
            val entryPath = manifest[id] ?: return@forEachIndexed
            val data = entries[entryPath] ?: entries[entryPath.replace("$baseDir/", "", ignoreCase = true)] ?: return@forEachIndexed
            val chapter = parseChapter(String(data, Charsets.UTF_8), spineIndex)
            if (chapter != null) chapters += chapter
        }
        return chapters
    }

    private fun readZipEntries(bytes: ByteArray): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = normalizeEntryPath(entry.name)
                    val out = ByteArrayOutputStream()
                    zip.copyTo(out)
                    result[name] = out.toByteArray()
                }
                entry = zip.nextEntry
            }
        }
        return result
    }

    private fun parseChapter(
        html: String,
        spineIndex: Int,
    ): EpubTextChapter? {
        val body =
            html
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .replace(SCRIPT_STYLE_REGEX, "")
                .replace(BLOCK_BREAK_REGEX, "\n")
                .replace(TAG_REGEX, "")
                .let(::decodeEntities)
                .replace('\u00a0', ' ')
        val paragraphs =
            body
                .split('\n')
                .map { it.replace(WHITESPACE_REGEX, " ").trim() }
                .filter { it.isNotEmpty() }
        if (paragraphs.isEmpty()) return null
        val rawTitle =
            TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
                ?: HEADING_REGEX
                    .find(html)
                    ?.groupValues
                    ?.getOrNull(1)
                    .orEmpty()
        val title =
            rawTitle
                .replace(TAG_REGEX, "")
                .let(::decodeEntities)
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .ifBlank { "Chapter ${spineIndex + 1}" }
        return EpubTextChapter(title = title, paragraphs = paragraphs)
    }

    private fun decodeEntities(raw: String): String {
        val numeric =
            NUMERIC_ENTITY_REGEX.replace(raw) { match ->
                val value =
                    match.groupValues[1].takeIf { it.isNotEmpty() }?.let { it.toIntOrNull(16) }
                        ?: match.groupValues[2].toIntOrNull(10)
                value?.let { String(Character.toChars(it)) } ?: match.value
            }
        return numeric
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
    }

    private fun attrsOf(tag: String): Map<String, String> = ATTR_REGEX.findAll(tag).associate { it.groupValues[1].lowercase() to it.groupValues[2] }

    private fun normalizeEntryPath(raw: String): String =
        raw
            .replace('\\', '/')
            .removePrefix("/")
            .let(::collapseSegments)

    private fun resolveHref(
        opfPath: String,
        href: String,
    ): String {
        val cleanHref = href.substringBefore('#').substringBefore('?')
        val decoded = runCatching { URLDecoder.decode(cleanHref, Charsets.UTF_8.name()) }.getOrDefault(cleanHref)
        val base = opfPath.substringBeforeLast('/', "")
        val combined = if (base.isEmpty()) decoded else "$base/$decoded"
        return normalizeEntryPath(combined)
    }

    private fun collapseSegments(path: String): String {
        val out = ArrayDeque<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeLast()
                else -> out.addLast(segment)
            }
        }
        return out.joinToString("/")
    }
}
