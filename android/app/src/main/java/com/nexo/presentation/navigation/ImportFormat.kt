package com.nexo.presentation.navigation

import com.nexo.data.epub.SimpleBookFormat
import com.nexo.domain.model.BookFormat

/**
 * Source file formats accepted by the Android book import picker.
 *
 * [EPUB], [PDF], and audiobook files are stored natively as their corresponding
 * [BookFormat]. [TXT], [MARKDOWN], [HTML], [FB2], [MOBI], and [AZW3] are
 * packaged into canonical EPUB 3 archives at import time.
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
    FB2(
        displayLabel = "FB2",
        extensions = setOf("fb2", "fb2.zip"),
        mimeTypes =
            setOf(
                "application/x-fictionbook+xml",
                "application/x-fictionbook",
                "application/fb2+zip",
                "application/x-zip-compressed-fb2",
            ),
    ),
    MOBI(
        displayLabel = "MOBI",
        extensions = setOf("mobi", "prc"),
        mimeTypes = setOf("application/x-mobipocket-ebook"),
    ),
    AZW3(
        displayLabel = "AZW3",
        extensions = setOf("azw3", "kf8"),
        mimeTypes = setOf("application/vnd.amazon.mobi8-ebook", "application/x-mobi8-ebook"),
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
            TXT, MARKDOWN, HTML, FB2, MOBI, AZW3 -> null
        }

    fun toSimpleBookFormat(fileName: String? = null): SimpleBookFormat? {
        val lowerName = fileName?.trim()?.lowercase()
        return when (this) {
            TXT -> SimpleBookFormat.TXT
            MARKDOWN -> SimpleBookFormat.MARKDOWN
            HTML -> SimpleBookFormat.HTML
            FB2 ->
                if (lowerName?.endsWith(FB2_ZIP_SUFFIX) == true) {
                    SimpleBookFormat.FB2_ZIP
                } else {
                    SimpleBookFormat.FB2
                }
            MOBI ->
                if (lowerName?.endsWith(PRC_SUFFIX) == true) {
                    SimpleBookFormat.PRC
                } else {
                    SimpleBookFormat.MOBI
                }
            AZW3 -> SimpleBookFormat.AZW3
            EPUB, PDF, CBZ, CB7, CBR, MP3, M4B -> null
        }
    }

    companion object {
        fun fromExtension(fileName: String?): ImportSourceFormat? {
            val lower = fileName?.trim()?.lowercase() ?: return null
            if (lower.endsWith(FB2_ZIP_SUFFIX)) return FB2
            val extension =
                lower
                    .substringAfterLast('.', missingDelimiterValue = "")
                    .takeIf { it.isNotEmpty() }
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
    val trimmed = fileName.trim()
    val lower = trimmed.lowercase()
    if (format == ImportSourceFormat.FB2 && lower.endsWith(FB2_ZIP_SUFFIX) && trimmed.length > FB2_ZIP_SUFFIX.length) {
        return trimmed.substring(0, trimmed.length - FB2_ZIP_SUFFIX.length).trim().ifEmpty { DEFAULT_IMPORT_TITLE }
    }
    val dotIndex = trimmed.lastIndexOf('.')
    if (dotIndex <= 0) return trimmed.ifEmpty { DEFAULT_IMPORT_TITLE }
    val ext = trimmed.substring(dotIndex + 1).lowercase()
    val stripped = if (ext in format.extensions) trimmed.substring(0, dotIndex) else trimmed
    return stripped.trim().ifEmpty { DEFAULT_IMPORT_TITLE }
}

internal fun supportedImportFormatsLabel(): String = ImportSourceFormat.entries.joinToString(", ") { it.displayLabel }

private const val DEFAULT_IMPORT_TITLE = "imported_book"
private const val FB2_ZIP_SUFFIX = ".fb2.zip"
private const val PRC_SUFFIX = ".prc"
