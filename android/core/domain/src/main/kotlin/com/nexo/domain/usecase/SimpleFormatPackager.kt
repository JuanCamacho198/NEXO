package com.nexo.domain.usecase

import java.io.File

/**
 * Pure-domain bridge for packaging simple text-based book formats (`txt`, `md`,
 * `html`) into a canonical EPUB 3 archive without `:core:domain` depending on
 * `:core:data`.
 */
fun interface SimpleFormatPackager {
    /**
     * Packages [sourceFile] (whose canonical format is `"txt"`, `"md"`, or
     * `"html"`) into an EPUB 3 archive written to [outputFile].
     */
    fun packageToEpub(
        sourceFile: File,
        format: String,
        fallbackTitle: String,
        outputFile: File,
    )
}
