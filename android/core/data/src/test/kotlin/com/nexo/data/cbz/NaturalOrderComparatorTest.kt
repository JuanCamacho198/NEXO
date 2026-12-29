package com.nexo.data.cbz

import org.junit.Assert.assertEquals
import org.junit.Test

class NaturalOrderComparatorTest {
    @Test
    fun `sorts numeric filenames naturally instead of lexicographically`() {
        val input = listOf("page10.jpg", "page2.jpg", "page1.jpg", "page20.jpg", "page3.jpg")
        val sorted = input.sortedWith(NaturalOrderComparator)
        assertEquals(
            listOf("page1.jpg", "page2.jpg", "page3.jpg", "page10.jpg", "page20.jpg"),
            sorted,
        )
    }

    @Test
    fun `sorts nested chapter paths naturally`() {
        val input =
            listOf(
                "ch10/page1.png",
                "ch2/page10.png",
                "ch2/page2.png",
                "ch1/page1.png",
            )
        val sorted = input.sortedWith(NaturalOrderComparator)
        assertEquals(
            listOf(
                "ch1/page1.png",
                "ch2/page2.png",
                "ch2/page10.png",
                "ch10/page1.png",
            ),
            sorted,
        )
    }

    @Test
    fun `handles leading zeros and very large numbers without overflow`() {
        val input =
            listOf(
                "img_99999999999999999999999.jpg",
                "img_002.jpg",
                "img_10.jpg",
                "img_2.jpg",
                "img_100000000000000000000000.jpg",
            )
        val sorted = input.sortedWith(NaturalOrderComparator)
        assertEquals(
            listOf(
                "img_2.jpg",
                "img_002.jpg",
                "img_10.jpg",
                "img_99999999999999999999999.jpg",
                "img_100000000000000000000000.jpg",
            ),
            sorted,
        )
    }

    @Test
    fun `compares text case-insensitively with deterministic tie-breaking`() {
        val input = listOf("Page2.jpg", "page1.jpg", "page10.jpg", "page2.jpg")
        val sorted = input.sortedWith(NaturalOrderComparator)
        assertEquals(listOf("page1.jpg", "Page2.jpg", "page2.jpg", "page10.jpg"), sorted)
    }
}
