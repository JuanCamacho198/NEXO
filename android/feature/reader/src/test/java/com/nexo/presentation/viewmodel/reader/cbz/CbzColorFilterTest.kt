package com.nexo.presentation.viewmodel.reader.cbz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CbzColorFilterTest {
    private fun applyMatrix(
        matrix: FloatArray,
        r: Float,
        g: Float,
        b: Float,
    ): Triple<Float, Float, Float> {
        val outR = (matrix[0] * r + matrix[1] * g + matrix[2] * b + matrix[4]).coerceIn(0f, 255f)
        val outG = (matrix[5] * r + matrix[6] * g + matrix[7] * b + matrix[9]).coerceIn(0f, 255f)
        val outB = (matrix[10] * r + matrix[11] * g + matrix[12] * b + matrix[14]).coerceIn(0f, 255f)
        return Triple(outR, outG, outB)
    }

    @Test
    fun `returns null for identity NONE preset at default contrast`() {
        assertNull(CbzColorFilter.buildColorMatrixValues(CbzColorFilterPreset.NONE, 1.0f))
        assertNull(CbzColorFilter.toComposeColorFilter(CbzColorFilterPreset.NONE, 1.0f))
    }

    @Test
    fun `contrast boost keeps midpoint stable and stretches highlights and shadows`() {
        val matrix = CbzColorFilter.buildColorMatrixValues(CbzColorFilterPreset.NONE, 1.4f)
        assertNotNull(matrix)
        assertEquals(20, matrix!!.size)

        val mid = applyMatrix(matrix, 128f, 128f, 128f)
        assertEquals(128f, mid.first, 0.1f)

        val shadow = applyMatrix(matrix, 80f, 80f, 80f)
        assertTrue("Expected contrast to darken shadows", shadow.first < 80f)

        val highlight = applyMatrix(matrix, 180f, 180f, 180f)
        assertTrue("Expected contrast to brighten highlights", highlight.first > 180f)
    }

    @Test
    fun `SOFT_INK applies warm tint reducing blue glare on white paper`() {
        val matrix = CbzColorFilter.buildColorMatrixValues(CbzColorFilterPreset.SOFT_INK, 1.0f)!!
        val (r, g, b) = applyMatrix(matrix, 255f, 255f, 255f)
        assertTrue(r > g && g > b)
        assertTrue(r < 255f)
    }

    @Test
    fun `NIGHT_DIM significantly lowers luminance of white background`() {
        val matrix = CbzColorFilter.buildColorMatrixValues(CbzColorFilterPreset.NIGHT_DIM, 1.0f)!!
        val (r, g, b) = applyMatrix(matrix, 255f, 255f, 255f)
        assertTrue(r < 200f && g < 190f && b < 175f)
    }

    @Test
    fun `INVERT_BW flips white paper to soft dark charcoal and black ink to bright off-white`() {
        val matrix = CbzColorFilter.buildColorMatrixValues(CbzColorFilterPreset.INVERT_BW, 1.0f)!!
        val (whiteR, whiteG, whiteB) = applyMatrix(matrix, 255f, 255f, 255f)
        val (blackR, blackG, blackB) = applyMatrix(matrix, 0f, 0f, 0f)

        assertTrue("White should become dark charcoal", whiteR < 40f && whiteG < 40f && whiteB < 40f)
        assertTrue("Black ink should become bright off-white", blackR > 210f && blackG > 210f && blackB > 210f)
        assertEquals(whiteR, whiteG, 0.5f)
        assertEquals(whiteG, whiteB, 0.5f)
    }

    @Test
    fun `clamps contrast to 1_0 to 1_5 range`() {
        assertEquals(1.0f, CbzColorFilter.clampContrast(0.2f), 0.0001f)
        assertEquals(1.5f, CbzColorFilter.clampContrast(3.0f), 0.0001f)
        assertEquals(1.25f, CbzColorFilter.clampContrast(1.25f), 0.0001f)
    }
}
