package com.nexo.presentation.viewmodel.reader.cbz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CbzAutoCropTest {
    private val white = 0xFFFFFFFF.toInt()
    private val nearWhite = 0xFFFBFBFB.toInt() // luma = 251 >= 245
    private val black = 0xFF101010.toInt()

    @Test
    fun `crops uniform white margins while keeping 2 percent safety margin`() {
        val width = 100
        val height = 100
        val pixels = IntArray(width * height) { white }

        // Draw dark panel content in x=20..79, y=15..84
        for (y in 15..84) {
            for (x in 20..79) {
                pixels[y * width + x] = black
            }
        }

        val rect = CbzAutoCrop.computeCropRect(pixels, width, height)
        assertNotNull(rect)
        // 2% of 100 = 2px safety padding around [20..80, 15..85]
        assertEquals(CbzCropRect(left = 18, top = 13, right = 82, bottom = 87), rect)
    }

    @Test
    fun `treats near-white pixels above luma threshold as margin`() {
        val width = 100
        val height = 100
        val pixels = IntArray(width * height) { nearWhite }
        for (y in 25..74) {
            for (x in 25..74) {
                pixels[y * width + x] = black
            }
        }

        val rect = CbzAutoCrop.computeCropRect(pixels, width, height)
        assertEquals(CbzCropRect(left = 23, top = 23, right = 77, bottom = 77), rect)
    }

    @Test
    fun `returns null for blank white pages`() {
        val pixels = IntArray(100 * 100) { white }
        assertNull(CbzAutoCrop.computeCropRect(pixels, 100, 100))
    }

    @Test
    fun `returns null for full-bleed dark pages with no white margins`() {
        val pixels = IntArray(100 * 100) { black }
        assertNull(CbzAutoCrop.computeCropRect(pixels, 100, 100))
    }

    @Test
    fun `returns null when detected content is too tiny to crop safely`() {
        val width = 100
        val height = 100
        val pixels = IntArray(width * height) { white }
        // Single 3x3 dust speck in the center -> < 15% retained ratio
        for (y in 49..51) {
            for (x in 49..51) {
                pixels[y * width + x] = black
            }
        }

        assertNull(CbzAutoCrop.computeCropRect(pixels, width, height))
    }
}
