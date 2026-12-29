package com.nexo.data.cbz

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Thrown when a comic archive entry exceeds the safety size cap (anti zip-bomb protection). */
class CbzEntryTooLargeException(
    entryName: String,
    limitBytes: Long,
) : IOException("Comic entry '$entryName' exceeds maximum allowed size of $limitBytes bytes")

/**
 * Thrown when a `.cbr` (or renamed archive) uses the proprietary RAR format, which is not
 * supported natively without native codecs. ZIP-renamed `.cbr` files open normally.
 */
class UnsupportedRarArchiveException(
    val fileName: String,
) : IOException("Proprietary RAR comic archives (.cbr) are not supported: $fileName")

/** Metadata for a single image page inside a `.cbz`, `.cb7`, or ZIP-backed `.cbr` archive. */
data class CbzPageEntry(
    val index: Int,
    val entryName: String,
    val uncompressedSize: Long,
    val mimeType: String,
)

private enum class ComicContainerKind {
    ZIP,
    SEVEN_Z,
    RAR,
}

private interface ComicArchiveBackend : Closeable {
    fun readEntryBytes(
        entryName: String,
        maxBytes: Long,
    ): ByteArray

    fun openEntryStream(
        entryName: String,
        maxBytes: Long,
    ): InputStream
}

private class ZipComicBackend(
    private val zipFile: ZipFile,
) : ComicArchiveBackend {
    override fun readEntryBytes(
        entryName: String,
        maxBytes: Long,
    ): ByteArray {
        val entry = zipFile.getEntry(entryName) ?: throw IOException("Missing CBZ entry: $entryName")
        return readZipEntryBounded(zipFile, entry, maxBytes)
    }

    override fun openEntryStream(
        entryName: String,
        maxBytes: Long,
    ): InputStream {
        val entry = zipFile.getEntry(entryName) ?: throw IOException("Missing CBZ entry: $entryName")
        if (entry.size > maxBytes) {
            throw CbzEntryTooLargeException(entry.name, maxBytes)
        }
        return BoundedEntryInputStream(zipFile.getInputStream(entry), entry.name, maxBytes)
    }

    override fun close() {
        runCatching { zipFile.close() }
    }
}

private class SevenZComicBackend(
    private val sevenZFile: SevenZFile,
    private val entriesByName: Map<String, SevenZArchiveEntry>,
) : ComicArchiveBackend {
    private val lock = Any()

    override fun readEntryBytes(
        entryName: String,
        maxBytes: Long,
    ): ByteArray =
        synchronized(lock) {
            val entry = entriesByName[entryName] ?: throw IOException("Missing CB7 entry: $entryName")
            readSevenZEntryBounded(sevenZFile, entry, maxBytes)
        }

    override fun openEntryStream(
        entryName: String,
        maxBytes: Long,
    ): InputStream = ByteArrayInputStream(readEntryBytes(entryName, maxBytes))

    override fun close() {
        synchronized(lock) {
            runCatching { sevenZFile.close() }
        }
    }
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

/**
 * On-demand reader for comic/manga archives:
 * - `.cbz` (ZIP) backed by [ZipFile]
 * - `.cb7` (7-Zip) backed by Apache Commons Compress [SevenZFile] (LZMA/LZMA2 via `org.tukaani:xz`)
 * - `.cbr` that is actually a renamed ZIP or 7-Zip archive (common in practice); proprietary RAR
 *   archives fail fast with [UnsupportedRarArchiveException].
 *
 * Security & hygiene guarantees:
 * - Never extracts the archive to disk; pages are read directly from the archive on demand.
 * - Anti Zip-Slip: rejects entries with `..` segments or leading path separators.
 * - Filters out directories, `__MACOSX/`, AppleDouble `._*`, and hidden dot-files.
 * - Enforces a hard [MAX_IMAGE_BYTES] (50 MB) cap on both declared and streamed bytes.
 * - Sorts image entries with [NaturalOrderComparator].
 */
class CbzArchive private constructor(
    val file: File,
    private val backend: ComicArchiveBackend,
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
        return backend.readEntryBytes(pages[pageIndex].entryName, maxBytes)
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
        return backend.openEntryStream(pages[pageIndex].entryName, maxBytes)
    }

    /** Returns raw bytes of page 0 for use as the book cover, or `null` if unavailable/oversized. */
    fun extractCoverBytes(): ByteArray? {
        if (pages.isEmpty()) return null
        return runCatching { readPageBytes(0) }.getOrNull()
    }

    override fun close() {
        if (!closed) {
            closed = true
            backend.close()
        }
    }

    private fun checkNotClosed() {
        if (closed) throw IOException("CbzArchive is already closed")
    }

    companion object {
        /** Hard cap per decompressed comic image (50 MB). */
        const val MAX_IMAGE_BYTES: Long = 50L * 1024L * 1024L

        /** Hard cap for `ComicInfo.xml` metadata (1 MB). */
        const val MAX_COMIC_INFO_BYTES: Long = 1L * 1024L * 1024L

        private const val MAGIC_PROBE_BYTES = 8
        private val SEVEN_Z_MAGIC = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
        private val RAR_MAGIC = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07)
        private val ZIP_MAGIC_PREFIX = byteArrayOf(0x50, 0x4B)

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

        /**
         * Opens [file] as a [CbzArchive], automatically inspecting magic bytes to support
         * `.cbz` (ZIP), `.cb7` (7-Zip), and ZIP/7z-renamed `.cbr`. Throws
         * [UnsupportedRarArchiveException] for proprietary RAR files.
         */
        fun open(file: File): CbzArchive =
            when (detectContainerKind(file)) {
                ComicContainerKind.RAR -> throw UnsupportedRarArchiveException(file.name)
                ComicContainerKind.SEVEN_Z -> openSevenZ(file)
                ComicContainerKind.ZIP -> openZip(file)
            }

        /** True when [file] starts with the 7-Zip magic header (`37 7A BC AF 27 1C`). */
        fun isSevenZFile(file: File): Boolean = detectContainerKind(file) == ComicContainerKind.SEVEN_Z

        /** True when [file] starts with the proprietary RAR magic header (`Rar!\x1A\x07`). */
        fun isProprietaryRarFile(file: File): Boolean = detectContainerKind(file) == ComicContainerKind.RAR

        /** Rejects absolute paths, drive letters, NUL bytes, and `..` traversal segments (anti Zip-Slip). */
        fun isSafeEntryName(name: String): Boolean {
            if (name.isBlank()) return false
            if (name.indexOf('\u0000') >= 0) return false
            if (name.startsWith("/") || name.startsWith("\\")) return false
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

        private fun mimeTypeFor(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            return IMAGE_MIME_BY_EXT[ext] ?: "image/jpeg"
        }

        private fun detectContainerKind(file: File): ComicContainerKind {
            val header = ByteArray(MAGIC_PROBE_BYTES)
            val count =
                runCatching {
                    file.inputStream().use { it.read(header) }
                }.getOrDefault(0)

            return when {
                startsWithBytes(header, count, RAR_MAGIC) -> ComicContainerKind.RAR
                startsWithBytes(header, count, SEVEN_Z_MAGIC) -> ComicContainerKind.SEVEN_Z
                startsWithBytes(header, count, ZIP_MAGIC_PREFIX) -> ComicContainerKind.ZIP
                file.extension.equals("cb7", ignoreCase = true) -> ComicContainerKind.SEVEN_Z
                else -> ComicContainerKind.ZIP
            }
        }

        private fun startsWithBytes(
            buffer: ByteArray,
            length: Int,
            prefix: ByteArray,
        ): Boolean {
            if (length < prefix.size) return false
            for (i in prefix.indices) {
                if (buffer[i] != prefix[i]) return false
            }
            return true
        }

        private fun openZip(file: File): CbzArchive {
            val zipFile = ZipFile(file)
            try {
                val imageEntries = mutableListOf<ZipEntry>()
                var comicInfoEntry: ZipEntry? = null

                val entries = zipFile.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val name = entry.name
                    if (!isSafeEntryName(name) || isIgnoredSystemEntry(name)) continue

                    if (isComicInfoEntry(name)) {
                        if (comicInfoEntry == null || name.length < comicInfoEntry.name.length) {
                            comicInfoEntry = entry
                        }
                    } else if (isSupportedImageEntry(name)) {
                        imageEntries += entry
                    }
                }

                imageEntries.sortWith(compareBy(NaturalOrderComparator) { it.name })

                val pages =
                    imageEntries.mapIndexed { index, entry ->
                        CbzPageEntry(
                            index = index,
                            entryName = entry.name,
                            uncompressedSize = entry.size,
                            mimeType = mimeTypeFor(entry.name),
                        )
                    }

                val comicInfo =
                    comicInfoEntry?.let { entry ->
                        runCatching {
                            ComicInfoParser.parse(readZipEntryBounded(zipFile, entry, MAX_COMIC_INFO_BYTES))
                        }.getOrNull()
                    }

                return CbzArchive(
                    file = file,
                    backend = ZipComicBackend(zipFile),
                    pages = pages,
                    comicInfo = comicInfo,
                )
            } catch (err: Throwable) {
                runCatching { zipFile.close() }
                throw err
            }
        }

        private fun openSevenZ(file: File): CbzArchive {
            val sevenZFile = SevenZFile.builder().setFile(file).get()
            try {
                val imageEntries = mutableListOf<SevenZArchiveEntry>()
                val entriesByName = LinkedHashMap<String, SevenZArchiveEntry>()
                var comicInfoEntry: SevenZArchiveEntry? = null

                for (entry in sevenZFile.entries) {
                    if (entry.isDirectory) continue
                    val name = entry.name ?: continue
                    if (!isSafeEntryName(name) || isIgnoredSystemEntry(name)) continue

                    if (isComicInfoEntry(name)) {
                        if (comicInfoEntry == null || name.length < comicInfoEntry.name.length) {
                            comicInfoEntry = entry
                        }
                    } else if (isSupportedImageEntry(name)) {
                        imageEntries += entry
                        entriesByName[name] = entry
                    }
                }

                imageEntries.sortWith(compareBy(NaturalOrderComparator) { it.name })

                val pages =
                    imageEntries.mapIndexed { index, entry ->
                        CbzPageEntry(
                            index = index,
                            entryName = entry.name,
                            uncompressedSize = entry.size,
                            mimeType = mimeTypeFor(entry.name),
                        )
                    }

                val comicInfo =
                    comicInfoEntry?.let { entry ->
                        runCatching {
                            ComicInfoParser.parse(readSevenZEntryBounded(sevenZFile, entry, MAX_COMIC_INFO_BYTES))
                        }.getOrNull()
                    }

                return CbzArchive(
                    file = file,
                    backend = SevenZComicBackend(sevenZFile, entriesByName),
                    pages = pages,
                    comicInfo = comicInfo,
                )
            } catch (err: Throwable) {
                runCatching { sevenZFile.close() }
                throw err
            }
        }
    }
}

/** Alias highlighting multi-format comic archive support (`.cbz`, `.cb7`, ZIP-backed `.cbr`). */
typealias ComicArchive = CbzArchive

private const val STREAM_INITIAL_CAPACITY_CAP = 65_536L

private fun readZipEntryBounded(
    zipFile: ZipFile,
    entry: ZipEntry,
    maxBytes: Long,
): ByteArray {
    if (entry.size > maxBytes) {
        throw CbzEntryTooLargeException(entry.name, maxBytes)
    }
    return readStreamBounded(zipFile.getInputStream(entry), entry.name, entry.size, maxBytes)
}

private fun readSevenZEntryBounded(
    sevenZFile: SevenZFile,
    entry: SevenZArchiveEntry,
    maxBytes: Long,
): ByteArray {
    if (entry.size > maxBytes) {
        throw CbzEntryTooLargeException(entry.name, maxBytes)
    }
    return readStreamBounded(sevenZFile.getInputStream(entry), entry.name, entry.size, maxBytes)
}

private fun readStreamBounded(
    inputStream: InputStream,
    entryName: String,
    declaredSize: Long,
    maxBytes: Long,
): ByteArray {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    val initialCapacity =
        declaredSize
            .takeIf { it in 1..STREAM_INITIAL_CAPACITY_CAP }
            ?.toInt()
            ?: DEFAULT_BUFFER_SIZE
    val output = ByteArrayOutputStream(initialCapacity)
    var total = 0L
    inputStream.use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw CbzEntryTooLargeException(entryName, maxBytes)
            }
            output.write(buffer, 0, read)
        }
    }
    return output.toByteArray()
}
