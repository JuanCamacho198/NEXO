package com.nexo.presentation.viewmodel.reader.cbz

import android.graphics.Bitmap
import android.os.Build
import coil3.size.Size
import coil3.transform.Transformation
import kotlin.math.roundToInt

/** Pixel bounding rectangle returned by [CbzAutoCrop.computeCropRect]. */
data class CbzCropRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int
        get() = right - left

    val height: Int
        get() = bottom - top
}

/**
 * Pure pixel-buffer margin analyzer for scanned comic/manga pages.
 *
 * Samples a fast grid over the ARGB pixel buffer to detect non-white panel content
 * (`luma < lumaThreshold`), expands the bounding box by a ~2% safety margin so speech
 * bubbles and panel borders are never clipped, and returns `null` if the page is blank,
 * already fills the viewport, or would be over-cropped.
 */
object CbzAutoCrop {
    const val DEFAULT_LUMA_THRESHOLD = 245
    const val DEFAULT_MARGIN_FRACTION = 0.02f

    private const val MAX_SAMPLE_AXIS = 256
    private const val MIN_RETAINED_RATIO = 0.15f
    private const val MIN_ALPHA = 16
    private const val CHANNEL_MASK = 0xFF
    private const val SHIFT_ALPHA = 24
    private const val SHIFT_RED = 16
    private const val SHIFT_GREEN = 8
    private const val LUMA_R_WEIGHT = 299
    private const val LUMA_G_WEIGHT = 587
    private const val LUMA_B_WEIGHT = 114
    private const val LUMA_DIVISOR = 1000

    fun computeCropRect(
        pixels: IntArray,
        width: Int,
        height: Int,
        lumaThreshold: Int = DEFAULT_LUMA_THRESHOLD,
        marginFraction: Float = DEFAULT_MARGIN_FRACTION,
    ): CbzCropRect? {
        if (width <= 0 || height <= 0) return null
        if (pixels.size < width * height) return null

        val stepX = (width / MAX_SAMPLE_AXIS).coerceAtLeast(1)
        val stepY = (height / MAX_SAMPLE_AXIS).coerceAtLeast(1)

        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1

        var y = 0
        while (y < height) {
            val rowOffset = y * width
            var x = 0
            while (x < width) {
                if (isContentPixel(pixels[rowOffset + x], lumaThreshold)) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                x = nextCoord(x, stepX, width)
            }
            y = nextCoord(y, stepY, height)
        }

        if (maxX < minX || maxY < minY) return null

        val safeMargin = marginFraction.coerceIn(0f, 0.25f)
        val padX = (width * safeMargin).roundToInt()
        val padY = (height * safeMargin).roundToInt()

        val left = (minX - padX).coerceAtLeast(0)
        val top = (minY - padY).coerceAtLeast(0)
        val right = (maxX + 1 + padX).coerceAtMost(width)
        val bottom = (maxY + 1 + padY).coerceAtMost(height)

        val croppedW = right - left
        val croppedH = bottom - top
        if (croppedW <= 0 || croppedH <= 0) return null
        if (croppedW < width * MIN_RETAINED_RATIO || croppedH < height * MIN_RETAINED_RATIO) return null
        if (left == 0 && top == 0 && right == width && bottom == height) return null

        return CbzCropRect(left = left, top = top, right = right, bottom = bottom)
    }

    private fun nextCoord(
        current: Int,
        step: Int,
        limit: Int,
    ): Int {
        val next = current + step
        return if (next >= limit && current < limit - 1) limit - 1 else next
    }

    private fun isContentPixel(
        argb: Int,
        lumaThreshold: Int,
    ): Boolean {
        val alpha = (argb ushr SHIFT_ALPHA) and CHANNEL_MASK
        if (alpha < MIN_ALPHA) return false
        val r = (argb ushr SHIFT_RED) and CHANNEL_MASK
        val g = (argb ushr SHIFT_GREEN) and CHANNEL_MASK
        val b = argb and CHANNEL_MASK
        val luma = (LUMA_R_WEIGHT * r + LUMA_G_WEIGHT * g + LUMA_B_WEIGHT * b) / LUMA_DIVISOR
        return luma < lumaThreshold
    }
}

/**
 * Coil 3 [Transformation] that trims uniform white borders from comic/manga scans using [CbzAutoCrop].
 */
class CbzAutoCropTransformation(
    private val lumaThreshold: Int = CbzAutoCrop.DEFAULT_LUMA_THRESHOLD,
    private val marginFraction: Float = CbzAutoCrop.DEFAULT_MARGIN_FRACTION,
) : Transformation() {
    override val cacheKey: String =
        "cbz_auto_crop_v1_t${lumaThreshold}_m${(marginFraction * 1000).roundToInt()}"

    override suspend fun transform(
        input: Bitmap,
        size: Size,
    ): Bitmap {
        val width = input.width
        val height = input.height
        if (width <= 2 || height <= 2) return input

        val softwareBitmap = toSoftwareBitmap(input)
        return try {
            val pixels = IntArray(width * height)
            softwareBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val rect =
                CbzAutoCrop.computeCropRect(pixels, width, height, lumaThreshold, marginFraction)
                    ?: return input
            Bitmap.createBitmap(softwareBitmap, rect.left, rect.top, rect.width, rect.height)
        } finally {
            if (softwareBitmap !== input) {
                softwareBitmap.recycle()
            }
        }
    }
}

/**
 * Coil 3 [Transformation] that crops a wide double-page spread into its left or right half
 * for comfortable portrait single-page reading.
 */
class CbzPageHalfTransformation(
    val half: CbzPageHalf,
) : Transformation() {
    override val cacheKey: String = "cbz_page_half_${half.name}"

    override suspend fun transform(
        input: Bitmap,
        size: Size,
    ): Bitmap {
        if (half == CbzPageHalf.FULL || input.width < 2 || input.height < 1) return input
        val softwareBitmap = toSoftwareBitmap(input)
        return try {
            val halfWidth = softwareBitmap.width / 2
            when (half) {
                CbzPageHalf.LEFT ->
                    Bitmap.createBitmap(softwareBitmap, 0, 0, halfWidth, softwareBitmap.height)
                CbzPageHalf.RIGHT ->
                    Bitmap.createBitmap(
                        softwareBitmap,
                        halfWidth,
                        0,
                        softwareBitmap.width - halfWidth,
                        softwareBitmap.height,
                    )
                CbzPageHalf.FULL -> input
            }
        } finally {
            if (softwareBitmap !== input) {
                softwareBitmap.recycle()
            }
        }
    }
}

private fun toSoftwareBitmap(input: Bitmap): Bitmap {
    val isHardware = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && input.config == Bitmap.Config.HARDWARE
    return if (isHardware) {
        input.copy(Bitmap.Config.ARGB_8888, false) ?: input
    } else {
        input
    }
}
