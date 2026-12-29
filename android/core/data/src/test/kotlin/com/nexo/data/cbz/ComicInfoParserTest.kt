package com.nexo.data.cbz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ComicInfoParserTest {
    @Test
    fun `parses full ComicInfo xml including Manga Yes auto-RTL flag`() {
        val xml =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <ComicInfo xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
                <Title>Romance Dawn</Title>
                <Series>One Piece</Series>
                <Number>1</Number>
                <Writer>Eiichiro Oda</Writer>
                <Penciller>Eiichiro Oda</Penciller>
                <Summary>Luffy sets out to become King of the Pirates.</Summary>
                <Publisher>Shueisha</Publisher>
                <LanguageISO>ja</LanguageISO>
                <Year>1997</Year>
                <Genre>Adventure</Genre>
                <PageCount>192</PageCount>
                <Manga>Yes</Manga>
                <Pages>
                    <Page Image="0" Type="FrontCover" />
                </Pages>
            </ComicInfo>
            """.trimIndent()

        val info = ComicInfoParser.parse(xml.toByteArray(Charsets.UTF_8))

        assertNotNull(info)
        requireNotNull(info)
        assertEquals("Romance Dawn", info.title)
        assertEquals("One Piece", info.series)
        assertEquals("1", info.number)
        assertEquals("One Piece #1 — Romance Dawn", info.displayTitle)
        assertEquals("Eiichiro Oda", info.displayAuthor)
        assertEquals("Luffy sets out to become King of the Pirates.", info.summary)
        assertEquals("Shueisha", info.publisher)
        assertEquals("ja", info.languageIso)
        assertEquals(1997, info.year)
        assertEquals("Adventure", info.genre)
        assertEquals(192, info.pageCount)
        assertEquals(MangaMode.YES, info.manga)
        assertTrue(info.isManga)
    }

    @Test
    fun `recognizes YesAndRightToLeft as manga and No as LTR`() {
        val rtlXml = "<ComicInfo><Series>Berserk</Series><Number>1</Number><Manga>YesAndRightToLeft</Manga></ComicInfo>"
        val ltrXml = "<ComicInfo><Title>Watchmen</Title><Writer>Alan Moore</Writer><Penciller>Dave Gibbons</Penciller><Manga>No</Manga></ComicInfo>"

        val rtl = ComicInfoParser.parse(rtlXml.toByteArray())
        val ltr = ComicInfoParser.parse(ltrXml.toByteArray())

        assertNotNull(rtl)
        assertTrue(rtl!!.isManga)
        assertEquals(MangaMode.YES_AND_RIGHT_TO_LEFT, rtl.manga)
        assertEquals("Berserk #1", rtl.displayTitle)

        assertNotNull(ltr)
        assertFalse(ltr!!.isManga)
        assertEquals(MangaMode.NO, ltr.manga)
        assertEquals("Alan Moore, Dave Gibbons", ltr.displayAuthor)
    }

    @Test
    fun `returns null for empty, non-ComicInfo, or malformed xml`() {
        assertNull(ComicInfoParser.parse(ByteArray(0)))
        assertNull(ComicInfoParser.parse("<package><metadata/></package>".toByteArray()))
        assertNull(ComicInfoParser.parse("<ComicInfo><Title>unclosed".toByteArray()))
    }
}
