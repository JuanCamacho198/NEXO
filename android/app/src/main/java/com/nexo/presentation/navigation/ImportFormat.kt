package com.nexo.presentation.navigation

import com.nexo.data.epub.SimpleBookFormat
import com.nexo.domain.model.BookFormat

/**
 * Source file formats accepted by the Android book import picker.
 *
 * [EPUB], [PDF], and audiobook files are stored natively as their corresponding
 * [BookFormat]. [TXT], [MARKDOWN], and [HTML] are packaged into canonical EPUB 3
 * archives at import time.
 */
internal enum class ImportSourceFormat(
    val displayLabel: String,
    val extensions: Set<String>,
    val mimeTypes: Set<String>,
) {
    EPUB(
        displayLabel = "EPUB",
        extensions = setOf("epub"),
        mimeTypes = setOf("application/epub+zip"),
    ),
    PDF(
        displayLabel = "PDF",
        extensions = setOf("pdf"),
        mimeTypes = setOf("application/pdf"),
    ),
    CBZ(
        displayLabel = "CBZ",
        extensions = setOf("cbz"),
        mimeTypes = setOf("application/vnd.comicbook+zip", "application/x-cbz"),
    ),
    CB7(
        displayLabel = "CB7",
        extensions = setOf("cb7"),
        mimeTypes = setOf("application/x-cb7", "application/vnd.comicbook+7z", "application/x-7z-compressed"),
    ),
    CBR(
        displayLabel = "CBR",
        extensions = setOf("cbr"),
        mimeTypes = setOf("application/vnd.comicbook-rar", "application/x-cbr"),
    ),
    TXT(
        displayLabel = "TXT",
        extensions = setOf("txt"),
        mimeTypes = setOf("text/plain"),
    ),
    MARKDOWN(
        displayLabel = "MD",
        extensions = setOf("md", "markdown"),
        mimeTypes = setOf("text/markdown", "text/x-markdown"),
    ),
    HTML(
        displayLabel = "HTML",
        extensions = setOf("html", "htm"),
        mimeTypes = setOf("text/html", "application/xhtml+xml"),
    ),
    MP3(
        displayLabel = "MP3",
        extensions = setOf("mp3"),
        mimeTypes = setOf("audio/mpeg", "audio/mp3", "audio/x-mpeg"),
    ),
    M4B(
        displayLabel = "M4B",
        extensions = setOf("m4b"),
        mimeTypes = setOf("audio/mp4", "audio/m4b", "audio/x-m4b"),
    ),
    ;

    fun toNativeBookFormat(): BookFormat? =
        when (this) {
            EPUB -> BookFormat.EPUB
            PDF -> BookFormat.PDF
            CBZ, CB7, CBR -> BookFormat.CBZ
            MP3, M4B -> BookFormat.AUDIOBOOK
            TXT, MARKDOWN, HTML -> null
        }

    fun toSimpleBookFormat(): SimpleBookFormat? =
        when (this) {
            TXT -> SimpleBookFormat.TXT
            MARKDOWN -> SimpleBookFormat.MARKDOWN
            HTML -> SimpleBookFormat.HTML
            EPUB, PDF, CBZ, CB7, CBR, MP3, M4B -> null
        }

    companion object {
        fun fromExtension(fileName: String?): ImportSourceFormat? {
            val extension =
                fileName
                    ?.substringAfterLast('.', missingDelimiterValue = "")
                    ?.lowercase()
                    ?.takeIf { it.isNotEmpty() }
                    ?: return null
            return entries.firstOrNull { extension in it.extensions }
        }

        fun fromMimeType(mimeType: String?): ImportSourceFormat? {
            val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { normalized in it.mimeTypes }
        }
    }
}

/**
 * The source format a picked file is imported as, from its display name and the
 * provider's mime type; `null` when neither names a supported format, so the
 * import is refused instead of guessed.
 *
 * PDF wins when either source says PDF, as the import always resolved it.
 * Otherwise, extension matching takes priority over MIME type because Android
 * SAF providers frequently report `.md` files as `application/octet-stream` or
 * `text/plain`.
 */
internal fun importFormatOf(
    fileName: String,
    mimeType: String?,
): ImportSourceFormat? {
    val byExtension = ImportSourceFormat.fromExtension(fileName)
    val byMime = ImportSourceFormat.fromMimeType(mimeType)
    return when {
        byExtension == ImportSourceFormat.PDF || byMime == ImportSourceFormat.PDF -> ImportSourceFormat.PDF
        byExtension != null -> byExtension
        else -> byMime
    }
}

internal fun stripKnownExtension(
    fileName: String,
    format: ImportSourceFormat,
): String {
    val dotIndex = fileName.lastIndexOf('.')
    if (dotIndex <= 0) return fileName.trim().ifEmpty { DEFAULT_IMPORT_TITLE }
    val ext = fileName.substring(dotIndex + 1).lowercase()
    val stripped = if (ext in format.extensions) fileName.substring(0, dotIndex) else fileName
    return stripped.trim().ifEmpty { DEFAULT_IMPORT_TITLE }
}

internal fun supportedImportFormatsLabel(): String = ImportSourceFormat.entries.joinToString(", ") { it.displayLabel }

private const val DEFAULT_IMPORT_TITLE = "imported_book"
