package com.nexo.ui.components.molecules

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.nexo.domain.model.Book
import com.nexo.domain.model.ExportableBookHighlights
import com.nexo.domain.model.ExportableHighlightItem
import com.nexo.domain.model.Highlight
import com.nexo.domain.model.HighlightColor
import com.nexo.domain.model.HighlightExportFormat
import com.nexo.domain.model.webArticleSourceUrl
import java.io.File

/**
 * Android delivery helpers for highlight exports: Share (FileProvider or inline text),
 * Save to SAF Uri, Copy to clipboard, and domain-to-exportable mapping.
 */
object HighlightExportHelper {
    private const val EXPORTS_CACHE_DIR = "exports"
    private const val INLINE_TEXT_SHARE_MAX_BYTES = 80 * 1024

    fun shareExport(
        context: Context,
        content: String,
        fileName: String,
        format: HighlightExportFormat,
    ): Boolean {
        if (content.isBlank()) return false
        return runCatching {
            val bytes = content.toByteArray(Charsets.UTF_8)
            val sendIntent =
                if (format == HighlightExportFormat.PLAIN_TEXT && bytes.size < INLINE_TEXT_SHARE_MAX_BYTES) {
                    Intent(Intent.ACTION_SEND)
                        .setType(format.mimeType)
                        .putExtra(Intent.EXTRA_TEXT, content)
                } else {
                    val file = writeCacheFile(context, fileName, bytes)
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    Intent(Intent.ACTION_SEND)
                        .setType(format.mimeType)
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            val chooser =
                Intent
                    .createChooser(sendIntent, null)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun writeToUri(
        context: Context,
        uri: Uri,
        content: String,
    ): Boolean =
        runCatching {
            val stream = context.contentResolver.openOutputStream(uri) ?: return false
            stream.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            true
        }.getOrDefault(false)

    fun copyToClipboard(
        context: Context,
        label: String,
        content: String,
    ): Boolean {
        if (content.isBlank()) return false
        return runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
            clipboard.setPrimaryClip(ClipData.newPlainText(label, content))
            true
        }.getOrDefault(false)
    }

    fun toExportableBooks(
        highlights: List<Highlight>,
        booksById: Map<String, Book>,
        colorLabelProvider: (HighlightColor) -> String,
        pageLabelProvider: (Int) -> String,
        defaultBookTitle: String,
        locationOverrides: Map<String, String> = emptyMap(),
    ): List<ExportableBookHighlights> {
        val active = highlights.filter { it.deletedAtEpochMillis == null && it.textContent.isNotBlank() }
        if (active.isEmpty()) return emptyList()

        return active
            .groupBy { it.bookId }
            .map { (bookId, bookHighlights) ->
                val book = booksById[bookId]
                val items =
                    bookHighlights.mapIndexed { index, highlight ->
                        val color = HighlightColor.fromHex(highlight.color)
                        val location =
                            locationOverrides[highlight.id]
                                ?: highlight.page?.let { pageLabelProvider(it) }
                        ExportableHighlightItem(
                            text = highlight.textContent,
                            note = highlight.note,
                            colorLabel = color?.let(colorLabelProvider),
                            tag = highlight.tag,
                            locationLabel = location,
                            sortOrder = index,
                            updatedAtEpochMillis = highlight.updatedAtEpochMillis,
                        )
                    }
                ExportableBookHighlights(
                    bookTitle = book?.title?.takeIf { it.isNotBlank() } ?: defaultBookTitle,
                    author = book?.author?.takeIf { it.isNotBlank() },
                    highlights = items,
                    sourceUrl = book?.webArticleSourceUrl(),
                )
            }
    }

    private fun writeCacheFile(
        context: Context,
        fileName: String,
        bytes: ByteArray,
    ): File {
        val dir = File(context.cacheDir, EXPORTS_CACHE_DIR).apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeBytes(bytes)
        dir.listFiles()?.filter { it != file }?.forEach { it.delete() }
        return file
    }
}
