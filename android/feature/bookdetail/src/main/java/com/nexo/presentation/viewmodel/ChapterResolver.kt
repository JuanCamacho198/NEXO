package com.nexo.presentation.viewmodel

import com.nexo.data.epub.ZipEpubParserService
import com.nexo.domain.model.Book
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val HrefPair = Regex(""""href"\s*:\s*"((?:[^"\\]|\\.)*)"""")

/** 1-based spine position of the locator's href (fragment and query ignored); null when it matches nothing. */
fun chapterNumberFor(
    spineHrefs: List<String>,
    locatorJson: String?,
): Int? {
    val href = locatorJson?.let { HrefPair.find(it)?.groupValues?.get(1) }?.let(::normalizeHref) ?: return null
    if (href.isEmpty()) return null
    val index = spineHrefs.map(::normalizeHref).indexOfFirst { it == href || it.endsWith("/$href") || href.endsWith("/$it") }
    return if (index >= 0) index + 1 else null
}

private fun normalizeHref(raw: String): String =
    raw
        .replace("\\/", "/")
        .replace('\\', '/')
        .substringBefore('#')
        .substringBefore('?')
        .trimStart('/')

internal suspend fun readEpubSpineHrefs(book: Book): List<String> =
    withContext(Dispatchers.IO) {
        runCatching { ZipEpubParserService().readSpineHrefs(File(book.filePath).readBytes()) }.getOrDefault(emptyList())
    }
