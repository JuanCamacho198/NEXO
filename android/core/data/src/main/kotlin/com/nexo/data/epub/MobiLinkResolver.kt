package com.nexo.data.epub

import org.jsoup.parser.Parser
import java.nio.charset.Charset
import java.util.Locale

internal data class PreparedMobiLinks(
    val html: String,
    val aidAliases: Map<String, String>,
)

/**
 * Preserves internal TOC links and footnotes in MOBI6 (`filepos="..."`) and
 * KF8/AZW3 (`kindle:pos:fid:XXXX:off:YYYY`, `aid="..."`, `<a name="...">`)
 * across chapter splits when converting to canonical EPUB 3.
 */
internal object MobiLinkResolver {
    private const val INDX_MIN_LEN = 28
    private const val INDX_IDXT_START_OFFSET = 20
    private const val INDX_COUNT_OFFSET = 24
    private const val IDXT_HEADER_LEN = 4
    private const val BASE32_RADIX = 32
    private const val BYTE_MASK = 0xFF

    private val XML_DECL_REGEX = Regex("""(?is)<\?xml\b[^>]*\?>""")
    private val DOCTYPE_REGEX = Regex("""(?is)<!DOCTYPE\b[^>]*>""")
    private val HTML_OPEN_REGEX = Regex("""(?is)<html\b[^>]*>""")
    private val HTML_CLOSE_REGEX = Regex("""(?is)</html>""")
    private val BODY_OPEN_REGEX = Regex("""(?is)<body\b[^>]*>""")
    private val BODY_TAG_REGEX = Regex("""(?is)</?body\b[^>]*>""")
    private val HEAD_REGEX = Regex("""(?is)<head\b[^>]*>.*?</head>""")
    private val GUIDE_REGEX = Regex("""(?is)<guide\b[^>]*>.*?</guide>""")
    private val SCRIPT_REGEX = Regex("""(?is)<script\b[^>]*>.*?</script>""")
    private val STYLE_REGEX = Regex("""(?is)<style\b[^>]*>.*?</style>""")
    private val KPOS_MARKER_REGEX = Regex("""<span id="kpos-\d+"></span>""")
    private val MBP_WRAPPER_REGEX =
        Regex("""(?is)</?mbp:(?:nu|frameset|section|slave-frame|master-frame)\b[^>]*>""")

    private val A_TAG_REGEX = Regex("""(?is)<a\b[^>]*>""")
    private val ANY_OPEN_TAG_REGEX = Regex("""(?is)<[a-z][a-z0-9:-]*\b[^>]*>""")
    private val FILEPOS_ATTR_REGEX = Regex("""(?i)\bfilepos\s*=\s*(?:"(\d+)"|'(\d+)'|(\d+))""")
    private val KINDLE_POS_REGEX = Regex("""(?i)kindle:pos:fid:([0-9a-v]+)(?::off:([0-9a-v]+))?""")
    private val AID_ATTR_REGEX = Regex("""(?i)\baid\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))""")
    private val ID_ATTR_REGEX = Regex("""(?i)\bid\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))""")
    private val NAME_ATTR_REGEX = Regex("""(?i)\bname\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))""")
    private val HREF_ATTR_REGEX = Regex("""(?i)\bhref\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")

    private val XHTML_ID_REGEX = Regex("""\bid="([^"]+)"""")
    private val XHTML_FRAG_HREF_REGEX = Regex("""\bhref="#([^"]+)"""")

    /**
     * Parses the KF8 FRAG/DIV `INDX` table to obtain the 0-based byte offset in
     * flow 0 for each fragment (`fid`), used to resolve `kindle:pos:fid:XXXX:off:YYYY`.
     */
    fun parseKf8FragOffsets(
        pdb: PalmDbContainer,
        headerRecordIndex: Int,
        fragRel: Int,
    ): List<Int> {
        val primaryIdx = headerRecordIndex + fragRel
        if (primaryIdx !in 0 until pdb.recordCount) return emptyList()
        val primaryRec = pdb.record(primaryIdx)
        if (!isIndxRecord(primaryRec)) return emptyList()

        val indexCount = readUInt32BE(primaryRec, INDX_COUNT_OFFSET).toInt()
        if (indexCount <= 0) return emptyList()

        val offsets = mutableListOf<Int>()
        for (secI in 1..indexCount) {
            val secIdx = primaryIdx + secI
            if (secIdx >= pdb.recordCount) break
            parseSecondaryIndx(pdb.record(secIdx), offsets)
        }
        return offsets
    }

    /**
     * Pre-split pass on raw MOBI/KF8 HTML (before wrapper stripping and Jsoup
     * sanitization):
     * 1. Injects `<span id="kpos-N"></span>` at byte offsets referenced by
     *    `filepos="N"` and FRAG-resolved `kindle:pos:fid:XXXX:off:YYYY`.
     * 2. Promotes `aid="..."` and `<a name="...">` to `id="..."`, tracking
     *    `aid` -> canonical `id` aliases.
     * 3. Rewrites `<a filepos="N">` and `<a href="kindle:pos:fid:...">` to
     *    safe `#kpos-N` or `#kfid-xxxx` fragment hrefs so Jsoup keeps them.
     */
    fun prepareInternalLinks(
        rawHtml: String,
        fragOffsets: List<Int>,
        charset: Charset,
    ): PreparedMobiLinks {
        val targetOffsets = collectTargetOffsets(rawHtml, fragOffsets)
        val withMarkers = injectPositionMarkers(rawHtml, targetOffsets, charset)
        val aidAliases = linkedMapOf<String, String>()
        val withAnchors = promoteAnchors(withMarkers, aidAliases)
        val rewritten = rewriteLinkAttributes(withAnchors, fragOffsets)
        return PreparedMobiLinks(html = rewritten, aidAliases = aidAliases)
    }

    fun stripMobiWrapperTags(rawHtml: String): String {
        val withoutProlog = DOCTYPE_REGEX.replace(XML_DECL_REGEX.replace(rawHtml, ""), "")
        val withoutHead =
            HEAD_REGEX.replace(withoutProlog) { match ->
                extractKposMarkers(match.value)
            }
        val withoutGuide = GUIDE_REGEX.replace(withoutHead, "")
        val withoutScripts = SCRIPT_REGEX.replace(withoutGuide, "")
        val withoutStyles = STYLE_REGEX.replace(withoutScripts, "")
        val withoutHtmlOpen =
            HTML_OPEN_REGEX.replace(withoutStyles) { match ->
                extractIdAnchorSpan(match.value)
            }
        val withoutHtml = HTML_CLOSE_REGEX.replace(withoutHtmlOpen, "")
        val withoutBodies = stripBodyTagsPreservingChapterBreaks(withoutHtml)
        return MBP_WRAPPER_REGEX.replace(withoutBodies, "")
    }

    private fun extractKposMarkers(fragment: String): String = KPOS_MARKER_REGEX.findAll(fragment).joinToString("") { it.value }

    private fun extractIdAnchorSpan(tag: String): String {
        val idVal =
            ID_ATTR_REGEX
                .find(tag)
                ?.let(::firstGroup)
                ?.let { Parser.unescapeEntities(it, true).trim() }
                ?.takeIf { it.isNotEmpty() }
                ?: return ""
        return """<span id="${escapeXmlAttr(idVal)}"></span>"""
    }

    private fun stripBodyTagsPreservingChapterBreaks(html: String): String {
        val matches = BODY_TAG_REGEX.findAll(html).toList()
        if (matches.isEmpty()) return html

        val openIndices =
            matches.mapIndexedNotNull { index, match ->
                if (!match.value.startsWith("</")) index else null
            }
        val lastOpenMatchIndex = openIndices.lastOrNull() ?: -1

        val out = StringBuilder(html.length)
        var cursor = 0
        var seenBodyOpen = false
        var emittedBreakAfterClose = false

        matches.forEachIndexed { index, match ->
            out.append(html, cursor, match.range.first)
            val tag = match.value
            if (tag.startsWith("</")) {
                if (index < lastOpenMatchIndex) {
                    out.append("<mbp:pagebreak/>")
                    emittedBreakAfterClose = true
                }
            } else {
                if (seenBodyOpen && !emittedBreakAfterClose) {
                    out.append("<mbp:pagebreak/>")
                }
                out.append(extractIdAnchorSpan(tag))
                seenBodyOpen = true
                emittedBreakAfterClose = false
            }
            cursor = match.range.last + 1
        }
        out.append(html, cursor, html.length)
        return out.toString()
    }

    /**
     * Post-split pass: resolves `#anchor`, `#kpos-N`, and `#kfid-xxxx` hrefs
     * across split EPUB chapters toward `chNNN.xhtml#<id>` (or `#<id>` when
     * the target resides in the same chapter).
     */
    fun resolveCrossChapterLinks(
        chapters: MutableList<PackagedChapter>,
        aidAliases: Map<String, String>,
    ) {
        if (chapters.isEmpty()) return

        val exactOwners = linkedMapOf<String, String>()
        val lowerOwners = linkedMapOf<String, Pair<String, String>>()
        val chapterHrefs = chapters.map { it.fileName }

        for (chapter in chapters) {
            for (match in XHTML_ID_REGEX.findAll(chapter.bodyXhtml)) {
                val id = Parser.unescapeEntities(match.groupValues[1], true)
                if (id.isEmpty()) continue
                exactOwners.putIfAbsent(id, chapter.fileName)
                lowerOwners.putIfAbsent(id.lowercase(Locale.US), chapter.fileName to id)
            }
        }

        for (index in chapters.indices) {
            val chapter = chapters[index]
            val currentHref = chapter.fileName
            val updatedBody =
                XHTML_FRAG_HREF_REGEX.replace(chapter.bodyXhtml) { match ->
                    resolveFragmentHref(
                        fullMatch = match.value,
                        rawFrag = Parser.unescapeEntities(match.groupValues[1], true),
                        currentHref = currentHref,
                        aidAliases = aidAliases,
                        exactOwners = exactOwners,
                        lowerOwners = lowerOwners,
                        chapterHrefs = chapterHrefs,
                    )
                }
            if (updatedBody != chapter.bodyXhtml) {
                chapters[index] = chapter.copy(bodyXhtml = updatedBody)
            }
        }
    }

    private fun isIndxRecord(rec: ByteArray): Boolean =
        rec.size >= INDX_MIN_LEN &&
            String(rec, 0, IDXT_HEADER_LEN, Charsets.ISO_8859_1) == "INDX"

    private fun parseSecondaryIndx(
        secRec: ByteArray,
        outOffsets: MutableList<Int>,
    ) {
        if (!isIndxRecord(secRec)) return
        val idxtStart = readUInt32BE(secRec, INDX_IDXT_START_OFFSET).toInt()
        val entryCount = readUInt32BE(secRec, INDX_COUNT_OFFSET).toInt()
        if (idxtStart < 0 || entryCount <= 0) return
        val tableEnd = idxtStart.toLong() + IDXT_HEADER_LEN + entryCount.toLong() * 2L
        if (tableEnd > secRec.size.toLong()) return
        if (String(secRec, idxtStart, IDXT_HEADER_LEN, Charsets.ISO_8859_1) != "IDXT") return

        for (i in 0 until entryCount) {
            val entryPos = readUInt16BE(secRec, idxtStart + IDXT_HEADER_LEN + i * 2)
            if (entryPos >= secRec.size) continue
            val keyLen = secRec[entryPos].toInt() and BYTE_MASK
            val keyEnd = entryPos + 1 + keyLen
            if (keyEnd > secRec.size) continue
            val keyStr = String(secRec, entryPos + 1, keyLen, Charsets.UTF_8).trim()
            keyStr.toIntOrNull()?.let(outOffsets::add)
        }
    }

    private fun collectTargetOffsets(
        rawHtml: String,
        fragOffsets: List<Int>,
    ): List<Int> {
        val offsets = mutableListOf<Int>()
        for (match in A_TAG_REGEX.findAll(rawHtml)) {
            val tag = match.value
            val kMatch = KINDLE_POS_REGEX.find(tag)
            if (kMatch != null) {
                val fid = kMatch.groupValues[1].toIntOrNull(BASE32_RADIX)
                val off = kMatch.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull(BASE32_RADIX) ?: 0
                if (fid != null && fid in fragOffsets.indices) {
                    offsets.add(fragOffsets[fid] + off)
                }
                continue
            }
            val fMatch = FILEPOS_ATTR_REGEX.find(tag)
            if (fMatch != null) {
                firstGroup(fMatch)?.toIntOrNull()?.let(offsets::add)
            }
        }
        return offsets.distinct().sorted()
    }

    private fun injectPositionMarkers(
        rawHtml: String,
        targetOffsets: List<Int>,
        charset: Charset,
    ): String {
        if (targetOffsets.isEmpty()) return rawHtml
        val bodyMin = findBodyInnerStart(rawHtml)
        val insertions =
            targetOffsets
                .map { rawPos ->
                    val charIndex = byteOffsetToCharIndex(rawHtml, rawPos, charset)
                    val safePos = snapToSafeHtmlOffset(rawHtml, charIndex, bodyMin)
                    safePos to """<span id="kpos-$rawPos"></span>"""
                }.sortedByDescending { it.first }

        val buf = StringBuilder(rawHtml)
        for ((pos, marker) in insertions) {
            buf.insert(pos, marker)
        }
        return buf.toString()
    }

    private fun byteOffsetToCharIndex(
        text: String,
        byteOffset: Int,
        charset: Charset,
    ): Int {
        if (byteOffset <= 0) return 0
        if (charset != Charsets.UTF_8) {
            return byteOffset.coerceAtMost(text.length)
        }
        var bytesSeen = 0
        var i = 0
        while (i < text.length && bytesSeen < byteOffset) {
            val cp = text.codePointAt(i)
            bytesSeen += utf8ByteLength(cp)
            i += Character.charCount(cp)
        }
        return i.coerceAtMost(text.length)
    }

    private fun utf8ByteLength(codePoint: Int): Int =
        when {
            codePoint <= UTF8_1_BYTE_MAX -> 1
            codePoint <= UTF8_2_BYTE_MAX -> 2
            codePoint <= UTF8_3_BYTE_MAX -> 3
            else -> 4
        }

    private fun findBodyInnerStart(html: String): Int = BODY_OPEN_REGEX.find(html)?.let { it.range.last + 1 } ?: 0

    private fun snapToSafeHtmlOffset(
        html: String,
        charOffset: Int,
        minOffset: Int,
    ): Int {
        var pos = charOffset.coerceIn(minOffset, html.length)
        val lastLt = html.lastIndexOf('<', startIndex = (pos - 1).coerceAtLeast(0))
        val lastGt = html.lastIndexOf('>', startIndex = (pos - 1).coerceAtLeast(0))
        if (pos > 0 && lastLt >= 0 && (lastGt < 0 || lastLt > lastGt)) {
            val nextGt = html.indexOf('>', startIndex = pos)
            pos = if (nextGt >= 0) nextGt + 1 else lastLt
        }
        return pos.coerceIn(0, html.length)
    }

    private fun promoteAnchors(
        html: String,
        aidAliases: MutableMap<String, String>,
    ): String =
        ANY_OPEN_TAG_REGEX.replace(html) { match ->
            val tag = match.value
            val aidMatch = AID_ATTR_REGEX.find(tag)
            val isAnchorTag =
                tag.length >= 3 &&
                    (tag[1] == 'a' || tag[1] == 'A') &&
                    tag[2].isWhitespace()

            if (aidMatch == null && !isAnchorTag) return@replace tag

            val existingId =
                ID_ATTR_REGEX
                    .find(tag)
                    ?.let(::firstGroup)
                    ?.let { Parser.unescapeEntities(it, true).trim() }
                    ?.takeIf { it.isNotEmpty() }

            if (aidMatch != null) {
                val rawAid =
                    firstGroup(aidMatch)
                        ?.let { Parser.unescapeEntities(it, true).trim() }
                        .orEmpty()
                if (rawAid.isNotEmpty()) {
                    val canonicalId = existingId ?: "aid-${sanitizeAnchorToken(rawAid)}"
                    aidAliases.putIfAbsent(rawAid.lowercase(Locale.US), canonicalId)
                    rawAid.toIntOrNull(BASE32_RADIX)?.let { b32 ->
                        aidAliases.putIfAbsent("b32:$b32", canonicalId)
                    }
                    if (existingId == null) {
                        return@replace injectIdIntoTag(tag, canonicalId)
                    }
                }
                return@replace tag
            }

            if (isAnchorTag && existingId == null) {
                val nameVal =
                    NAME_ATTR_REGEX
                        .find(tag)
                        ?.let(::firstGroup)
                        ?.let { Parser.unescapeEntities(it, true).trim() }
                        ?.takeIf { it.isNotEmpty() }
                if (nameVal != null) {
                    return@replace injectIdIntoTag(tag, nameVal)
                }
            }
            tag
        }

    private fun rewriteLinkAttributes(
        html: String,
        fragOffsets: List<Int>,
    ): String =
        A_TAG_REGEX.replace(html) { match ->
            val tag = match.value
            val kMatch = KINDLE_POS_REGEX.find(tag)
            if (kMatch != null) {
                val rawFid = kMatch.groupValues[1]
                val fid = rawFid.toIntOrNull(BASE32_RADIX)
                val off = kMatch.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull(BASE32_RADIX) ?: 0
                val replacementHref =
                    if (fid != null && fid in fragOffsets.indices) {
                        "#kpos-${fragOffsets[fid] + off}"
                    } else {
                        "#kfid-${rawFid.lowercase(Locale.US)}"
                    }
                return@replace setOrReplaceHref(tag, replacementHref)
            }
            val fMatch = FILEPOS_ATTR_REGEX.find(tag)
            if (fMatch != null) {
                val pos = firstGroup(fMatch)?.toIntOrNull()
                if (pos != null) {
                    return@replace setOrReplaceHref(tag, "#kpos-$pos")
                }
            }
            tag
        }

    private fun injectIdIntoTag(
        tag: String,
        idVal: String,
    ): String {
        val escaped = escapeXmlAttr(idVal)
        return when {
            tag.endsWith("/>") -> "${tag.dropLast(2)} id=\"$escaped\"/>"
            tag.endsWith(">") -> "${tag.dropLast(1)} id=\"$escaped\">"
            else -> tag
        }
    }

    private fun setOrReplaceHref(
        tag: String,
        newHref: String,
    ): String {
        val withoutFilepos = FILEPOS_ATTR_REGEX.replace(tag, "")
        val escaped = escapeXmlAttr(newHref)
        return when {
            HREF_ATTR_REGEX.containsMatchIn(withoutFilepos) ->
                HREF_ATTR_REGEX.replaceFirst(withoutFilepos, Regex.escapeReplacement("""href="$escaped""""))
            withoutFilepos.endsWith("/>") -> "${withoutFilepos.dropLast(2)} href=\"$escaped\"/>"
            withoutFilepos.endsWith(">") -> "${withoutFilepos.dropLast(1)} href=\"$escaped\">"
            else -> withoutFilepos
        }
    }

    @Suppress("LongParameterList", "ReturnCount")
    private fun resolveFragmentHref(
        fullMatch: String,
        rawFrag: String,
        currentHref: String,
        aidAliases: Map<String, String>,
        exactOwners: Map<String, String>,
        lowerOwners: Map<String, Pair<String, String>>,
        chapterHrefs: List<String>,
    ): String {
        if (rawFrag.startsWith("kfid-")) {
            val fidToken = rawFrag.removePrefix("kfid-")
            val fidLower = fidToken.lowercase(Locale.US)
            val b32Num = fidToken.toIntOrNull(BASE32_RADIX)

            val aliasedId =
                aidAliases[fidLower]
                    ?: b32Num?.let { aidAliases["b32:$it"] }
            if (aliasedId != null) {
                exactOwners[aliasedId]?.let { owner ->
                    return formatResolvedHref(currentHref, owner, aliasedId)
                }
            }

            (lowerOwners[fidLower] ?: lowerOwners["aid-$fidLower"])?.let { (owner, canonicalId) ->
                return formatResolvedHref(currentHref, owner, canonicalId)
            }

            if (b32Num != null) {
                val targetHref = chapterHrefs.getOrNull(b32Num) ?: chapterHrefs.getOrNull(b32Num - 1)
                if (targetHref != null) {
                    return """href="${escapeXmlAttr(targetHref)}""""
                }
            }
            return fullMatch
        }

        exactOwners[rawFrag]?.let { owner ->
            return formatResolvedHref(currentHref, owner, rawFrag)
        }
        lowerOwners[rawFrag.lowercase(Locale.US)]?.let { (owner, canonicalId) ->
            return formatResolvedHref(currentHref, owner, canonicalId)
        }
        return fullMatch
    }

    private fun formatResolvedHref(
        currentHref: String,
        targetHref: String,
        anchorId: String,
    ): String =
        if (currentHref == targetHref) {
            """href="#${escapeXmlAttr(anchorId)}""""
        } else {
            """href="${escapeXmlAttr(targetHref)}#${escapeXmlAttr(anchorId)}""""
        }

    private fun sanitizeAnchorToken(raw: String): String =
        buildString(raw.length) {
            for (ch in raw) {
                val isSafe = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.'
                append(if (isSafe) ch else '_')
            }
        }.ifEmpty { "anchor" }

    private fun firstGroup(match: MatchResult): String? =
        (1 until match.groupValues.size)
            .firstNotNullOfOrNull { idx -> match.groupValues[idx].takeIf { it.isNotEmpty() } }

    private const val UTF8_1_BYTE_MAX = 0x7F
    private const val UTF8_2_BYTE_MAX = 0x7FF
    private const val UTF8_3_BYTE_MAX = 0xFFFF
}
