package com.nexo.data.cbz

import com.nexo.domain.model.BookFormat
import java.io.File
import java.util.zip.ZipFile

/**
 * Disambiguates ZIP-based formats (`PK` magic header) by inspecting archive contents.
 *
 * Rules:
 * - `%PDF-` header → [BookFormat.PDF]
 * - Valid ZIP containing `META-INF/container.xml` or a `mimetype` entry declaring
 *   `application/epub+zip` → [BookFormat.EPUB] (checked first, since EPUBs also hold images)
 * - Valid ZIP without EPUB structure containing at least one valid comic image → [BookFormat.CBZ]
 * - Generic ZIP (no EPUB structure and no valid images) or corrupt/unreadable file → `null`
 */
object ZipBookFormatDetector {
    private const val EPUB_CONTAINER_PATH = "meta-inf/container.xml"
    private const val EPUB_MIME = "application/epub+zip"
    private const val MAX_MIMETYPE_BYTES = 128

    fun detect(file: File): BookFormat? {
        if (!file.isFile || file.length() == 0L) return null
        val header = ByteArray(BookFormat.HEADER_BYTES)
        val read =
            runCatching {
                file.inputStream().use { it.read(header) }
            }.getOrDefault(-1)
        if (read <= 0) return null

        val headerFormat = BookFormat.fromHeader(header.copyOf(read))
        if (headerFormat == BookFormat.PDF) return BookFormat.PDF
        if (CbzArchive.isSevenZFile(file)) return detectSevenZContent(file)
        if (headerFormat != BookFormat.EPUB) return null

        return detectZipContent(file)
    }

    private fun detectSevenZContent(file: File): BookFormat? =
        runCatching {
            CbzArchive.open(file).use { archive ->
                if (archive.pageCount > 0) BookFormat.CBZ else null
            }
        }.getOrNull()

    private fun detectZipContent(file: File): BookFormat? =
        runCatching {
            ZipFile(file).use { zip ->
                var hasImage = false
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val rawName = entry.name
                    if (!CbzArchive.isSafeEntryName(rawName)) continue

                    val normalized = rawName.replace('\\', '/').trimStart('/').lowercase()
                    if (normalized == EPUB_CONTAINER_PATH) {
                        return@use BookFormat.EPUB
                    }
                    if (normalized == "mimetype") {
                        val content = readMimetypeEntry(zip, entry)
                        if (content.contains(EPUB_MIME, ignoreCase = true)) {
                            return@use BookFormat.EPUB
                        }
                    }
                    if (!hasImage && CbzArchive.isSupportedImageEntry(rawName)) {
                        hasImage = true
                    }
                }
                if (hasImage) BookFormat.CBZ else null
            }
        }.getOrNull()

    private fun readMimetypeEntry(
        zip: ZipFile,
        entry: java.util.zip.ZipEntry,
    ): String {
        val buf = ByteArray(MAX_MIMETYPE_BYTES)
        val count = zip.getInputStream(entry).use { it.read(buf) }.coerceAtLeast(0)
        return String(buf, 0, count, Charsets.US_ASCII)
    }
}
