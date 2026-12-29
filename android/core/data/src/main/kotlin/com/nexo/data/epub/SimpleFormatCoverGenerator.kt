package com.nexo.data.epub

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs

/**
 * Generates a deterministic, tasteful portrait PNG cover for simple-format
 * books (`.txt`, `.md`, `.html`, and saved web articles) that do not carry
 * their own cover image.
 *
 * Uses Android's [Bitmap]/[Canvas]/[Paint] at runtime (600x900 PNG) and
 * transparently falls back to a pure-JVM PNG encoder when Android graphics
 * classes are unmocked in plain JVM unit tests.
 */
internal object SimpleFormatCoverGenerator {
    private const val COVER_WIDTH = 600
    private const val COVER_HEIGHT = 900
    private const val FALLBACK_WIDTH = 120
    private const val FALLBACK_HEIGHT = 180
    private const val PNG_QUALITY = 100

    private const val MARGIN_X = 56f
    private const val FRAME_INSET = 28f
    private const val FRAME_STROKE = 2f
    private const val ACCENT_BAR_HEIGHT = 12f
    private const val BADGE_TOP = 72f
    private const val BADGE_HEIGHT = 40f
    private const val BADGE_PADDING_X = 20f
    private const val BADGE_RADIUS = 8f
    private const val BADGE_TEXT_SIZE = 20f
    private const val TITLE_START_Y = 250f
    private const val TITLE_TEXT_SIZE = 54f
    private const val TITLE_LINE_HEIGHT = 68f
    private const val MAX_TITLE_LINES = 5
    private const val DIVIDER_WIDTH = 96f
    private const val DIVIDER_HEIGHT = 4f
    private const val DIVIDER_OFFSET_Y = 36f
    private const val AUTHOR_OFFSET_Y = 84f
    private const val AUTHOR_TEXT_SIZE = 28f
    private const val AUTHOR_LINE_HEIGHT = 38f
    private const val MAX_AUTHOR_LINES = 2
    private const val FOOTER_Y = 824f
    private const val FOOTER_TEXT_SIZE = 18f
    private const val LOWER_BAND_RATIO = 0.68f
    private const val FRAME_ALPHA = 90
    private const val FOOTER_ALPHA = 160
    private const val BADGE_LETTER_SPACING = 0.12f
    private const val FOOTER_LETTER_SPACING = 0.18f
    private const val FALLBACK_ACCENT_BAND_HEIGHT = 14
    private const val FALLBACK_BORDER_INSET = 8
    private const val PNG_BIT_DEPTH = 8
    private const val PNG_COLOR_TYPE_RGB = 2
    private const val BYTE_MASK = 0xFF
    private const val SHIFT_RED = 16
    private const val SHIFT_GREEN = 8
    private const val DEFLATE_BUFFER_SIZE = 4096

    private val PNG_SIGNATURE =
        byteArrayOf(
            0x89.toByte(),
            0x50,
            0x4E,
            0x47,
            0x0D,
            0x0A,
            0x1A,
            0x0A,
        )

    private data class CoverPalette(
        val background: Int,
        val surfaceAccent: Int,
        val accent: Int,
        val titleColor: Int,
        val mutedColor: Int,
    )

    private val PALETTES =
        listOf(
            // Deep Ink Navy + Warm Gold
            CoverPalette(
                background = 0xFF16213E.toInt(),
                surfaceAccent = 0xFF1F2F56.toInt(),
                accent = 0xFFD4A373.toInt(),
                titleColor = 0xFFF8F5F0.toInt(),
                mutedColor = 0xFFB8C4D8.toInt(),
            ),
            // Forest Slate + Soft Sage
            CoverPalette(
                background = 0xFF1B3022.toInt(),
                surfaceAccent = 0xFF264230.toInt(),
                accent = 0xFFC5B358.toInt(),
                titleColor = 0xFFF7F6F0.toInt(),
                mutedColor = 0xFFB7C9BC.toInt(),
            ),
            // Burgundy Plum + Champagne
            CoverPalette(
                background = 0xFF3A1C2A.toInt(),
                surfaceAccent = 0xFF4F273A.toInt(),
                accent = 0xFFE2B49A.toInt(),
                titleColor = 0xFFFAF5F2.toInt(),
                mutedColor = 0xFFD5B9C4.toInt(),
            ),
            // Warm Charcoal + Terracotta
            CoverPalette(
                background = 0xFF232528.toInt(),
                surfaceAccent = 0xFF32353A.toInt(),
                accent = 0xFFD97757.toInt(),
                titleColor = 0xFFF5F3EF.toInt(),
                mutedColor = 0xFFB8BCC2.toInt(),
            ),
            // Deep Petrol + Ochre
            CoverPalette(
                background = 0xFF14343B.toInt(),
                surfaceAccent = 0xFF1E4852.toInt(),
                accent = 0xFFE0A458.toInt(),
                titleColor = 0xFFF4F8F7.toInt(),
                mutedColor = 0xFFAEC7CC.toInt(),
            ),
            // Espresso Umber + Sand
            CoverPalette(
                background = 0xFF2E211B.toInt(),
                surfaceAccent = 0xFF413028.toInt(),
                accent = 0xFFD6A87C.toInt(),
                titleColor = 0xFFFAF6F1.toInt(),
                mutedColor = 0xFFCDBCB2.toInt(),
            ),
        )

    fun generatePngCover(
        title: String,
        author: String?,
        format: SimpleBookFormat,
    ): ByteArray {
        val safeTitle = title.trim().ifEmpty { "Untitled" }
        val palette = paletteFor(safeTitle)
        val androidPng =
            runCatching { renderWithAndroidCanvas(safeTitle, author, format, palette) }
                .getOrNull()
        if (androidPng != null && isValidPng(androidPng)) {
            return androidPng
        }
        return encodeFallbackPng(palette)
    }

    internal fun isValidPng(bytes: ByteArray): Boolean {
        if (bytes.size <= PNG_SIGNATURE.size) return false
        for (i in PNG_SIGNATURE.indices) {
            if (bytes[i] != PNG_SIGNATURE[i]) return false
        }
        return true
    }

    private fun paletteFor(title: String): CoverPalette {
        val hash = abs(title.hashCode())
        return PALETTES[hash % PALETTES.size]
    }

    private fun renderWithAndroidCanvas(
        title: String,
        author: String?,
        format: SimpleBookFormat,
        palette: CoverPalette,
    ): ByteArray? {
        val bitmap = Bitmap.createBitmap(COVER_WIDTH, COVER_HEIGHT, Bitmap.Config.ARGB_8888) ?: return null
        try {
            val canvas = Canvas(bitmap)
            drawBackgroundAndAccents(canvas, palette)
            drawFormatBadge(canvas, format.badgeLabel, palette)
            val titleBottomY = drawWrappedTitle(canvas, title, palette)
            drawAuthorAndFooter(canvas, author, titleBottomY, palette)

            val out = ByteArrayOutputStream()
            val compressed = bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)
            return if (compressed) out.toByteArray() else null
        } finally {
            bitmap.recycle()
        }
    }

    private fun drawBackgroundAndAccents(
        canvas: Canvas,
        palette: CoverPalette,
    ) {
        canvas.drawColor(palette.background)

        val surfacePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.surfaceAccent
                style = Paint.Style.FILL
            }
        canvas.drawRect(
            0f,
            COVER_HEIGHT * LOWER_BAND_RATIO,
            COVER_WIDTH.toFloat(),
            COVER_HEIGHT.toFloat(),
            surfacePaint,
        )

        val accentPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.accent
                style = Paint.Style.FILL
            }
        canvas.drawRect(0f, 0f, COVER_WIDTH.toFloat(), ACCENT_BAR_HEIGHT, accentPaint)

        val framePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.accent
                alpha = FRAME_ALPHA
                style = Paint.Style.STROKE
                strokeWidth = FRAME_STROKE
            }
        canvas.drawRect(
            FRAME_INSET,
            FRAME_INSET,
            COVER_WIDTH - FRAME_INSET,
            COVER_HEIGHT - FRAME_INSET,
            framePaint,
        )
    }

    private fun drawFormatBadge(
        canvas: Canvas,
        label: String,
        palette: CoverPalette,
    ) {
        val textPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.background
                textSize = BADGE_TEXT_SIZE
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                letterSpacing = BADGE_LETTER_SPACING
            }
        val textWidth = textPaint.measureText(label)
        val rect =
            RectF(
                MARGIN_X,
                BADGE_TOP,
                MARGIN_X + textWidth + BADGE_PADDING_X * 2,
                BADGE_TOP + BADGE_HEIGHT,
            )
        val badgePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.accent
                style = Paint.Style.FILL
            }
        canvas.drawRoundRect(rect, BADGE_RADIUS, BADGE_RADIUS, badgePaint)
        val textY = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(label, MARGIN_X + BADGE_PADDING_X, textY, textPaint)
    }

    private fun drawWrappedTitle(
        canvas: Canvas,
        title: String,
        palette: CoverPalette,
    ): Float {
        val titlePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.titleColor
                textSize = TITLE_TEXT_SIZE
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            }
        val maxWidth = COVER_WIDTH - MARGIN_X * 2
        val lines = wrapText(title, titlePaint, maxWidth, MAX_TITLE_LINES)
        var y = TITLE_START_Y
        for (line in lines) {
            canvas.drawText(line, MARGIN_X, y, titlePaint)
            y += TITLE_LINE_HEIGHT
        }
        return y
    }

    private fun drawAuthorAndFooter(
        canvas: Canvas,
        author: String?,
        titleBottomY: Float,
        palette: CoverPalette,
    ) {
        val dividerPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.accent
                style = Paint.Style.FILL
            }
        val dividerY = titleBottomY + DIVIDER_OFFSET_Y
        canvas.drawRect(MARGIN_X, dividerY, MARGIN_X + DIVIDER_WIDTH, dividerY + DIVIDER_HEIGHT, dividerPaint)

        val cleanAuthor = author?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanAuthor != null) {
            val authorPaint =
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = palette.mutedColor
                    textSize = AUTHOR_TEXT_SIZE
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                }
            val maxWidth = COVER_WIDTH - MARGIN_X * 2
            val authorLines = wrapText(cleanAuthor, authorPaint, maxWidth, MAX_AUTHOR_LINES)
            var y = dividerY + AUTHOR_OFFSET_Y
            for (line in authorLines) {
                canvas.drawText(line, MARGIN_X, y, authorPaint)
                y += AUTHOR_LINE_HEIGHT
            }
        }

        val footerPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.mutedColor
                alpha = FOOTER_ALPHA
                textSize = FOOTER_TEXT_SIZE
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                letterSpacing = FOOTER_LETTER_SPACING
            }
        canvas.drawText("NEXO", MARGIN_X, FOOTER_Y, footerPaint)
    }

    private fun wrapText(
        text: String,
        paint: Paint,
        maxWidth: Float,
        maxLines: Int,
    ): List<String> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val lines = mutableListOf<String>()
        var current = StringBuilder()

        for (word in words) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = StringBuilder(candidate)
            } else {
                if (current.isNotEmpty()) {
                    lines.add(current.toString())
                    if (lines.size == maxLines) {
                        lines[lines.lastIndex] = truncateWithEllipsis(lines.last(), paint, maxWidth)
                        return lines
                    }
                    current = StringBuilder(word)
                } else {
                    lines.add(truncateWithEllipsis(word, paint, maxWidth))
                    if (lines.size == maxLines) return lines
                }
            }
        }
        if (current.isNotEmpty() && lines.size < maxLines) {
            lines.add(current.toString())
        }
        return lines
    }

    private fun truncateWithEllipsis(
        text: String,
        paint: Paint,
        maxWidth: Float,
    ): String {
        val ellipsis = "…"
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + ellipsis) > maxWidth) {
            end--
        }
        return text.substring(0, end).trimEnd() + ellipsis
    }

    /**
     * Pure-JVM fallback PNG generator used when Android's [Bitmap] / [Canvas]
     * are unavailable (e.g., plain JVM unit tests). Produces a valid RGB PNG
     * with the book's deterministic palette colors and accent stripe.
     */
    private fun encodeFallbackPng(palette: CoverPalette): ByteArray {
        val rawScanlines = buildFallbackScanlines(palette)
        val compressed = deflateZlib(rawScanlines)
        val ihdr =
            ByteArrayOutputStream()
                .apply {
                    DataOutputStream(this).use { dos ->
                        dos.writeInt(FALLBACK_WIDTH)
                        dos.writeInt(FALLBACK_HEIGHT)
                        dos.writeByte(PNG_BIT_DEPTH)
                        dos.writeByte(PNG_COLOR_TYPE_RGB)
                        dos.writeByte(0)
                        dos.writeByte(0)
                        dos.writeByte(0)
                    }
                }.toByteArray()

        return ByteArrayOutputStream()
            .apply {
                write(PNG_SIGNATURE)
                writePngChunk(this, "IHDR", ihdr)
                writePngChunk(this, "IDAT", compressed)
                writePngChunk(this, "IEND", ByteArray(0))
            }.toByteArray()
    }

    private fun buildFallbackScanlines(palette: CoverPalette): ByteArray {
        val rowStride = 1 + FALLBACK_WIDTH * 3
        val data = ByteArray(rowStride * FALLBACK_HEIGHT)
        val bgR = (palette.background ushr SHIFT_RED) and BYTE_MASK
        val bgG = (palette.background ushr SHIFT_GREEN) and BYTE_MASK
        val bgB = palette.background and BYTE_MASK
        val accR = (palette.accent ushr SHIFT_RED) and BYTE_MASK
        val accG = (palette.accent ushr SHIFT_GREEN) and BYTE_MASK
        val accB = palette.accent and BYTE_MASK

        for (y in 0 until FALLBACK_HEIGHT) {
            val rowOffset = y * rowStride
            data[rowOffset] = 0 // Filter type: None
            val isTopBand = y < FALLBACK_ACCENT_BAND_HEIGHT
            val isBorderRow = y == FALLBACK_BORDER_INSET || y == FALLBACK_HEIGHT - 1 - FALLBACK_BORDER_INSET
            for (x in 0 until FALLBACK_WIDTH) {
                val isBorderCol = x == FALLBACK_BORDER_INSET || x == FALLBACK_WIDTH - 1 - FALLBACK_BORDER_INSET
                val useAccent = isTopBand || (isBorderRow && x in FALLBACK_BORDER_INSET until (FALLBACK_WIDTH - FALLBACK_BORDER_INSET)) || (isBorderCol && y in FALLBACK_BORDER_INSET until (FALLBACK_HEIGHT - FALLBACK_BORDER_INSET))
                val pixelOffset = rowOffset + 1 + x * 3
                if (useAccent) {
                    data[pixelOffset] = accR.toByte()
                    data[pixelOffset + 1] = accG.toByte()
                    data[pixelOffset + 2] = accB.toByte()
                } else {
                    data[pixelOffset] = bgR.toByte()
                    data[pixelOffset + 1] = bgG.toByte()
                    data[pixelOffset + 2] = bgB.toByte()
                }
            }
        }
        return data
    }

    private fun deflateZlib(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFLATE_BUFFER_SIZE)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            if (count > 0) output.write(buffer, 0, count)
        }
        deflater.end()
        return output.toByteArray()
    }

    private fun writePngChunk(
        out: ByteArrayOutputStream,
        type: String,
        data: ByteArray,
    ) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc =
            CRC32()
                .apply {
                    update(typeBytes)
                    update(data)
                }.value
        val dos = DataOutputStream(out)
        dos.writeInt(data.size)
        dos.write(typeBytes)
        dos.write(data)
        dos.writeInt(crc.toInt())
    }
}
