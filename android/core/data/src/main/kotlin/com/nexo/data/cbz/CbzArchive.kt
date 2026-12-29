package com.nexo.data.cbz

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Thrown when a CBZ entry exceeds the safety size cap (anti zip-bomb protection). */
class CbzEntryTooLargeException(
    entryName: String,
    limitBytes: Long,
) : IOException("CBZ entry '$entryName' exceeds maximum allowed size of $limitBytes bytes")

/** Metadata for a single image page inside a `.cbz` archive. */
data class CbzPageEntry(
    val index: Int,
    val entryName: String,
    val uncompressedSize: Long,
    val mimeType: String,
)

/**
 * On-demand reader for `.cbz` (ZIP-packaged comic/manga) archives backed by [ZipFile].
 *
 * Security & hygiene guarantees:
 * - Never extracts the archive to disk; pages are read directly from the ZIP on demand.
 * - Anti Zip-Slip: rejects entries with `..` segments or leading path separators.
 * - Filters out directories, `__MACOSX/`, AppleDouble `._*`, and hidden dot-files.
 * - Enforces a hard [MAX_IMAGE_BYTES] (50 MB) cap on both declared and streamed bytes.
 * - Sorts image entries with [NaturalOrderComparator].
 */
class CbzArchive private constructor(
    val file: File,
    private val zipFile: ZipFile,
    val pages: List<CbzPageEntry>,
    val comicInfo: ComicInfo?,
) : Closeable {
    @Volatile
    private var closed = false

    val pageCount: Int
        get() = pages.size

    /**
     * Reads the raw bytes of the page at [pageIndex], enforcing [MAX_IMAGE_BYTES].
     *
     * @throws IndexOutOfBoundsException when [pageIndex] is outside `0 until pageCount`.
     * @throws CbzEntryTooLargeException when the decompressed entry exceeds [MAX_IMAGE_BYTES].
     */
    fun readPageBytes(
        pageIndex: Int,
        maxBytes: Long = MAX_IMAGE_BYTES,
    ): ByteArray {
        checkNotClosed()
        val page = pages[pageIndex]
        val entry =
            zipFile.getEntry(page.entryName)
                ?: throw IOException("Missing CBZ entry: ${page.entryName}")
        return readEntryBounded(zipFile, entry, maxBytes)
    }

    /**
     * Opens a bounded [InputStream] over the page at [pageIndex] that throws
     * [CbzEntryTooLargeException] if more than [maxBytes] are read.
     */
    fun openPageStream(
        pageIndex: Int,
        maxBytes: Long = MAX_IMAGE_BYTES,
    ): InputStream {
        checkNotClosed()
        val page = pages[pageIndex]
        val entry =
            zipFile.getEntry(page.entryName)
                ?: throw IOException("Missing CBZ entry: ${page.entryName}")
        if (entry.size > maxBytes) {
            throw CbzEntryTooLargeException(entry.name, maxBytes)
        }
        return BoundedEntryInputStream(zipFile.getInputStream(entry), entry.name, maxBytes)
    }

    /** Returns raw bytes of page 0 for use as the book cover, or `null` if unavailable/oversized. */
    fun extractCoverBytes(): ByteArray? {
        if (pages.isEmpty()) return null
        return runCatching { readPageBytes(0) }.getOrNull()
    }

    override fun close() {
        if (!closed) {
            closed = true
            runCatching { zipFile.close() }
        }
    }

    private fun checkNotClosed() {
        if (closed) throw IOException("CbzArchive is already closed")
    }

    private class BoundedEntryInputStream(
        delegate: InputStream,
        private val entryName: String,
        private val maxBytes: Long,
    ) : FilterInputStream(delegate) {
        private var bytesRead = 0L

        override fun read(): Int {
            val value = super.read()
            if (value != -1) {
                bytesRead++
                if (bytesRead > maxBytes) throw CbzEntryTooLargeException(entryName, maxBytes)
            }
            return value
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                bytesRead += count
                if (bytesRead > maxBytes) throw CbzEntryTooLargeException(entryName, maxBytes)
            }
            return count
        }
    }

    companion object {
        /** Hard cap per decompressed comic image (50 MB). */
        const val MAX_IMAGE_BYTES: Long = 50L * 1024L * 1024L

        /** Hard cap for `ComicInfo.xml` metadata (1 MB). */
        const val MAX_COMIC_INFO_BYTES: Long = 1L * 1024L * 1024L

        private val IMAGE_MIME_BY_EXT =
            mapOf(
                "jpg" to "image/jpeg",
                "jpeg" to "image/jpeg",
                "png" to "image/png",
                "webp" to "image/webp",
                "gif" to "image/gif",
                "bmp" to "image/bmp",
                "avif" to "image/avif",
            )

        /** Opens [file] as a [CbzArchive], indexing valid images in natural order and parsing `ComicInfo.xml` if present. */
        fun open(file: File): CbzArchive {
            val zipFile = ZipFile(file)
            try {
                val imageEntries = mutableListOf<ZipEntry>()
                var comicInfoEntry: ZipEntry? = null

                val entries = zipFile.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (!isSafeEntryName(name)) continue
                    if (isIgnoredSystemEntry(name)) continue

                    if (isComicInfoEntry(name)) {
                        if (comicInfoEntry == null || name.length < comicInfoEntry.name.length) {
                            comicInfoEntry = entry
                        }
                        continue
                    }

                    if (isSupportedImageEntry(name)) {
                        imageEntries += entry
                    }
                }

                imageEntries.sortWith(compareBy(NaturalOrderComparator) { it.name })

                val pages =
                    imageEntries.mapIndexed { index, entry ->
                        val ext = entry.name.substringAfterLast('.', "").lowercase()
                        CbzPageEntry(
                            index = index,
                            entryName = entry.name,
                            uncompressedSize = entry.size,
                            mimeType = IMAGE_MIME_BY_EXT[ext] ?: "image/jpeg",
                        )
                    }

                val comicInfo =
                    comicInfoEntry?.let { entry ->
                        runCatching {
                            val xmlBytes = readEntryBounded(zipFile, entry, MAX_COMIC_INFO_BYTES)
                            ComicInfoParser.parse(xmlBytes)
                        }.getOrNull()
                    }

                return CbzArchive(
                    file = file,
                    zipFile = zipFile,
                    pages = pages,
                    comicInfo = comicInfo,
                )
            } catch (err: Throwable) {
                runCatching { zipFile.close() }
                throw err
            }
        }

        /** Rejects absolute paths, drive letters, NUL bytes, and `..` traversal segments (anti Zip-Slip). */
        fun isSafeEntryName(name: String): Boolean {
            if (name.isBlank()) return false
            if (name.indexOf('\u0000') >= 0) return false
            if (name.startsWith("/") || name.startsWith("\\")) return false
            // Windows drive prefix (e.g. C:\...)
            if (name.length >= 2 && name[1] == ':' && name[0].isLetter()) return false
            val segments = name.split('/', '\\')
            return segments.none { it == ".." }
        }

        /** True for macOS metadata directories/files (`__MACOSX/`, `._*`, `.DS_Store`, `Thumbs.db`). */
        fun isIgnoredSystemEntry(name: String): Boolean {
            val segments = name.split('/', '\\')
            if (segments.any { it.equals("__MACOSX", ignoreCase = true) }) return true
            val fileName = segments.lastOrNull().orEmpty()
            if (fileName.startsWith("._") || fileName.startsWith(".")) return true
            if (fileName.equals("thumbs.db", ignoreCase = true)) return true
            return false
        }

        /** True when [name] is a safe, non-ignored entry ending with a supported raster image extension. */
        fun isSupportedImageEntry(name: String): Boolean {
            if (!isSafeEntryName(name) || isIgnoredSystemEntry(name)) return false
            val fileName = name.substringAfterLast('/').substringAfterLast('\\')
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return ext in IMAGE_MIME_BY_EXT
        }

        private fun isComicInfoEntry(name: String): Boolean {
            val fileName = name.substringAfterLast('/').substringAfterLast('\\')
            return fileName.equals("ComicInfo.xml", ignoreCase = true)
        }

        private fun readEntryBounded(
            zipFile: ZipFile,
            entry: ZipEntry,
            maxBytes: Long,
        ): ByteArray {
            if (entry.size > maxBytes) {
                throw CbzEntryTooLargeException(entry.name, maxBytes)
            }
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            val output = ByteArrayOutputStream(entry.size.takeIf { it in 1..65_536 }?.toInt() ?: DEFAULT_BUFFER_SIZE)
            var total = 0L
            zipFile.getInputStream(entry).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        throw CbzEntryTooLargeException(entry.name, maxBytes)
                    }
                    output.write(buffer, 0, read)
                }
            }
            return output.toByteArray()
        }
    }
}
