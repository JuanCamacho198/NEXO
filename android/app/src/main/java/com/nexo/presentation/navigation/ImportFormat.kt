package com.nexo.presentation.navigation

import com.nexo.domain.model.BookFormat

/**
 * The format a picked file is imported as, from its display name and the
 * provider's mime type; `null` when neither names a supported format, so the
 * import is refused instead of guessed.
 *
 * PDF wins when either source says PDF, as the import always resolved it.
 */
internal fun importFormatOf(
    fileName: String,
    mimeType: String?,
): BookFormat? {
    val detected = listOfNotNull(BookFormat.fromExtension(fileName), BookFormat.fromMimeType(mimeType))
    return if (BookFormat.PDF in detected) BookFormat.PDF else detected.firstOrNull()
}

internal fun supportedImportFormatsLabel(): String = BookFormat.entries.joinToString(", ") { it.extension.uppercase() }
