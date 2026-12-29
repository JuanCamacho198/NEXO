package com.nexo.presentation.viewmodel.reader.cbz

import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix

/**
 * Night & monochrome visual presets tailored for black-and-white manga and late-night comic reading.
 */
enum class CbzColorFilterPreset {
    /** Original unmodified artwork colors. */
    NONE,

    /** Warm paper tone that softens harsh pure-white manga backgrounds. */
    SOFT_INK,

    /** Low-glare darkened warm tone for reading in a dark room. */
    NIGHT_DIM,

    /** Grayscale luminance inversion (white paper -> soft dark charcoal, black ink -> off-white). */
    INVERT_BW,
}

/**
 * Pure color-matrix builder for [CbzColorFilterPreset] combined with a contrast boost (`1.0f..1.5f`).
 */
object CbzColorFilter {
    const val MIN_CONTRAST = 1.0f
    const val MAX_CONTRAST = 1.5f
    const val DEFAULT_CONTRAST = 1.0f

    private const val MATRIX_SIZE = 20
    private const val MATRIX_ROWS = 4
    private const val MATRIX_COLS = 5
    private const val CONTRAST_EPSILON = 0.001f
    private const val MIDPOINT = 128f

    // Soft warm paper multipliers
    private const val SOFT_INK_R = 0.96f
    private const val SOFT_INK_G = 0.91f
    private const val SOFT_INK_B = 0.82f

    // Dark-room dim multipliers
    private const val NIGHT_DIM_R = 0.72f
    private const val NIGHT_DIM_G = 0.69f
    private const val NIGHT_DIM_B = 0.63f

    // Grayscale luminance weights (Rec. 601) + soft inversion range (#171717 .. #E8E8E8)
    private const val LUMA_R = 0.299f
    private const val LUMA_G = 0.587f
    private const val LUMA_B = 0.114f
    private const val INVERT_SCALE = -0.82f
    private const val INVERT_OFFSET = 232f

    fun clampContrast(contrast: Float): Float = contrast.coerceIn(MIN_CONTRAST, MAX_CONTRAST)

    /**
     * Returns the 20-float row-major 4x5 Compose color matrix for [preset] and [contrast],
     * or `null` when both are at their identity defaults (zero rendering overhead).
     */
    fun buildColorMatrixValues(
        preset: CbzColorFilterPreset,
        contrast: Float = DEFAULT_CONTRAST,
    ): FloatArray? {
        val clampedContrast = clampContrast(contrast)
        val hasContrast = clampedContrast > MIN_CONTRAST + CONTRAST_EPSILON
        if (preset == CbzColorFilterPreset.NONE && !hasContrast) return null

        val contrastMatrix = contrastMatrix(clampedContrast)
        val presetMatrix = presetMatrix(preset) ?: return contrastMatrix
        return if (hasContrast) {
            multiplyColorMatrices(presetMatrix, contrastMatrix)
        } else {
            presetMatrix
        }
    }

    /** Builds a Compose [ColorFilter], or `null` when no filter/contrast adjustment is active. */
    fun toComposeColorFilter(
        preset: CbzColorFilterPreset,
        contrast: Float = DEFAULT_CONTRAST,
    ): ColorFilter? =
        buildColorMatrixValues(preset, contrast)?.let { values ->
            ColorFilter.colorMatrix(ColorMatrix(values))
        }

    private fun contrastMatrix(contrast: Float): FloatArray {
        val translate = MIDPOINT * (1f - contrast)
        return floatArrayOf(
            contrast,
            0f,
            0f,
            0f,
            translate,
            0f,
            contrast,
            0f,
            0f,
            translate,
            0f,
            0f,
            contrast,
            0f,
            translate,
            0f,
            0f,
            0f,
            1f,
            0f,
        )
    }

    private fun presetMatrix(preset: CbzColorFilterPreset): FloatArray? =
        when (preset) {
            CbzColorFilterPreset.NONE -> null
            CbzColorFilterPreset.SOFT_INK ->
                floatArrayOf(
                    SOFT_INK_R,
                    0f,
                    0f,
                    0f,
                    0f,
                    0f,
                    SOFT_INK_G,
                    0f,
                    0f,
                    0f,
                    0f,
                    0f,
                    SOFT_INK_B,
                    0f,
                    0f,
                    0f,
                    0f,
                    0f,
                    1f,
                    0f,
                )
            CbzColorFilterPreset.NIGHT_DIM ->
                floatArrayOf(
                    NIGHT_DIM_R,
                    0f,
                    0f,
                    0f,
                    0f,
                    0f,
                    NIGHT_DIM_G,
                    0f,
                    0f,
                    0f,
                    0f,
                    0f,
                    NIGHT_DIM_B,
                    0f,
                    0f,
                    0f,
                    0f,
                    0f,
                    1f,
                    0f,
                )
            CbzColorFilterPreset.INVERT_BW -> {
                val r = LUMA_R * INVERT_SCALE
                val g = LUMA_G * INVERT_SCALE
                val b = LUMA_B * INVERT_SCALE
                floatArrayOf(
                    r,
                    g,
                    b,
                    0f,
                    INVERT_OFFSET,
                    r,
                    g,
                    b,
                    0f,
                    INVERT_OFFSET,
                    r,
                    g,
                    b,
                    0f,
                    INVERT_OFFSET,
                    0f,
                    0f,
                    0f,
                    1f,
                    0f,
                )
            }
        }

    /** Composes two 4x5 color matrices (`first` applied after `second`: `out = first * second`). */
    private fun multiplyColorMatrices(
        first: FloatArray,
        second: FloatArray,
    ): FloatArray {
        val result = FloatArray(MATRIX_SIZE)
        for (row in 0 until MATRIX_ROWS) {
            val rowOffset = row * MATRIX_COLS
            for (col in 0 until MATRIX_ROWS) {
                var sum = 0f
                for (k in 0 until MATRIX_ROWS) {
                    sum += first[rowOffset + k] * second[k * MATRIX_COLS + col]
                }
                result[rowOffset + col] = sum
            }
            var translateSum = first[rowOffset + MATRIX_ROWS]
            for (k in 0 until MATRIX_ROWS) {
                translateSum += first[rowOffset + k] * second[k * MATRIX_COLS + MATRIX_ROWS]
            }
            result[rowOffset + MATRIX_ROWS] = translateSum
        }
        return result
    }
}
