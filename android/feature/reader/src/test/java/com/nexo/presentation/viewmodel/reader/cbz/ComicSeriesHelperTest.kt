package com.nexo.presentation.viewmodel.reader.cbz

import com.nexo.domain.model.Book
import com.nexo.domain.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComicSeriesHelperTest {
    private fun comic(
        id: String,
        title: String,
        series: String? = null,
        seriesIndex: Float? = null,
        format: String = BookFormat.CBZ.id,
    ) = Book(
        id = id,
        title = title,
        author = "Author",
        coverPath = null,
        filePath = "/comics/$id.cbz",
        format = format,
        updatedAtEpochMillis = 0L,
        series = series,
        seriesIndex = seriesIndex,
    )

    @Test
    fun `finds next comic volume using explicit series and seriesIndex`() {
        val vol1 = comic("1", "Saga Dawn", series = "One Piece", seriesIndex = 1f)
        val vol15 = comic("1.5", "Saga Special", series = "One Piece", seriesIndex = 1.5f)
        val vol2 = comic("2", "Saga Orange", series = "One Piece", seriesIndex = 2f)
        val other = comic("9", "Naruto #1", series = "Naruto", seriesIndex = 1f)

        val library = listOf(vol2, other, vol1, vol15)

        assertEquals(vol15, findNextComicVolume(vol1, library))
        assertEquals(vol2, findNextComicVolume(vol15, library))
        assertNull(findNextComicVolume(vol2, library))
    }

    @Test
    fun `finds next comic volume by parsing natural volume numbers from titles`() {
        val vol1 = comic("a", "Berserk Vol. 1")
        val vol2 = comic("b", "Berserk Vol. 2")
        val vol10 = comic("c", "Berserk Vol. 10")
        val epubSameTitle = comic("d", "Berserk Vol. 3", format = BookFormat.EPUB.id)

        val library = listOf(vol10, vol1, epubSameTitle, vol2)

        assertEquals(vol2, findNextComicVolume(vol1, library))
        assertEquals(vol10, findNextComicVolume(vol2, library))
        assertNull(findNextComicVolume(vol10, library))
    }

    @Test
    fun `supports ComicInfo displayTitle format and Spanish Tomo labels`() {
        val ch1 = comic("1", "Chainsaw Man #1 — Dog & Chainsaw")
        val ch2 = comic("2", "Chainsaw Man #2 — The Place Where Pochita Is")
        val tomo1 = comic("t1", "Dragon Ball Tomo 1")
        val tomo2 = comic("t2", "Dragon Ball Tomo 2")

        assertEquals(ch2, findNextComicVolume(ch1, listOf(ch2, ch1)))
        assertEquals(tomo2, findNextComicVolume(tomo1, listOf(tomo2, tomo1)))
    }

    @Test
    fun `returns null for standalone comics without a series`() {
        val standalone = comic("s1", "Watchmen")
        val other = comic("s2", "Maus")

        assertNull(findNextComicVolume(standalone, listOf(standalone, other)))
    }

    @Test
    fun `groups comics by series in sequential volume order`() {
        val op2 = comic("op2", "One Piece #2")
        val op1 = comic("op1", "One Piece #1")
        val ak1 = comic("ak1", "Akira #1")

        val groups = groupComicsBySeries(listOf(op2, ak1, op1))

        assertEquals(listOf("Akira", "One Piece"), groups.map { it.seriesName })
        assertEquals(listOf("op1", "op2"), groups[1].volumes.map { it.id })
    }
}
