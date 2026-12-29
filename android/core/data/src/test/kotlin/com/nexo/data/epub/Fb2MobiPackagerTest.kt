package com.nexo.data.epub

import com.nexo.domain.model.DrmProtectedBookException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

class Fb2MobiPackagerTest {
    private val parser = ZipEpubParserService()

    @Test
    fun `fb2 utf8 with binary cover inline image multiple sections and notes produces valid epub3`() =
        runBlocking {
            val coverPng = samplePng("FB2 Cover")
            val inlinePng = samplePng("FB2 Diagram")
            val coverB64 = Base64.getEncoder().encodeToString(coverPng)
            val inlineB64 = Base64.getEncoder().encodeToString(inlinePng)

            val fb2Xml =
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
                  <description>
                    <title-info>
                      <author>
                        <first-name>Leo</first-name>
                        <last-name>Tolstoy</last-name>
                      </author>
                      <book-title>The Cossacks</book-title>
                      <annotation><p>A classic novel of the Caucasus.</p></annotation>
                      <lang>en</lang>
                      <coverpage>
                        <image l:href="#cover.png"/>
                      </coverpage>
                    </title-info>
                    <publish-info>
                      <isbn>978-0-14-044959-4</isbn>
                    </publish-info>
                  </description>
                  <body>
                    <section id="sec-1">
                      <title><p>Chapter One</p></title>
                      <epigraph><p>All is quiet in Moscow.</p><text-author>Proverb</text-author></epigraph>
                      <p>Olenin departed with <emphasis>great</emphasis> hope<a l:href="#n1" type="note">[1]</a>.</p>
                      <image l:href="#diagram.png" alt="Map of Caucasus"/>
                    </section>
                    <section id="sec-2">
                      <title><p>Chapter Two</p></title>
                      <p>The mountains appeared on the <strong>horizon</strong>.</p>
                    </section>
                  </body>
                  <body name="notes">
                    <title><p>Footnotes</p></title>
                    <section id="n1">
                      <title><p>1</p></title>
                      <p>Historical note about the 1850s.</p>
                    </section>
                  </body>
                  <binary id="cover.png" content-type="image/png">$coverB64</binary>
                  <binary id="diagram.png" content-type="image/png">$inlineB64</binary>
                </FictionBook>
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = fb2Xml.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.FB2,
                    fallbackTitle = "fallback",
                )

            assertValidEpub3(epubBytes)
            val entries = readEntries(epubBytes)
            val rawEntries = readRawEntries(epubBytes)

            assertArrayEquals(coverPng, rawEntries.getValue("OEBPS/images/cover.png"))
            assertArrayEquals(inlinePng, rawEntries.getValue("OEBPS/images/img-001.png"))

            val ch1 = entries.getValue("OEBPS/ch001.xhtml")
            assertTrue(ch1.contains("Chapter One"))
            assertTrue(ch1.contains("<em>great</em>"))
            assertTrue(ch1.contains("""epub:type="noteref""""))
            assertTrue(ch1.contains("""href="notes.xhtml#n1""""))
            assertTrue(ch1.contains("""src="images/img-001.png""""))

            val ch2 = entries.getValue("OEBPS/ch002.xhtml")
            assertTrue(ch2.contains("<strong>horizon</strong>"))

            val notes = entries.getValue("OEBPS/notes.xhtml")
            assertTrue(notes.contains("""<aside epub:type="footnote" id="n1">"""))
            assertTrue(notes.contains("Historical note about the 1850s."))

            val nav = entries.getValue("OEBPS/nav.xhtml")
            assertTrue(nav.contains("Chapter One"))
            assertTrue(nav.contains("Chapter Two"))
            assertTrue(nav.contains("notes.xhtml"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("The Cossacks", metadata.title)
            assertEquals("Leo Tolstoy", metadata.author)
            assertEquals("en", metadata.language)
            assertEquals("A classic novel of the Caucasus.", metadata.description)
            assertEquals("9780140449594", metadata.isbn13)
            assertEquals(3, metadata.chapterCount)
            assertFalse(metadata.isGeneratedCover)
            assertArrayEquals(coverPng, metadata.coverImageBytes)
        }

    @Test
    fun `fb2 windows-1251 inside fb2 zip decodes cyrillic charset and packages cleanly`() =
        runBlocking {
            val win1251 = Charset.forName("windows-1251")
            val fb2Xml =
                """
                <?xml version="1.0" encoding="windows-1251"?>
                <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
                  <description>
                    <title-info>
                      <author>
                        <first-name>Фёдор</first-name>
                        <last-name>Достоевский</last-name>
                      </author>
                      <book-title>Преступление и наказание</book-title>
                      <lang>ru</lang>
                    </title-info>
                  </description>
                  <body>
                    <section>
                      <title><p>Часть первая</p></title>
                      <p>В начале июля, в чрезвычайно жаркое время, под вечер, один молодой человек вышел из своей каморки.</p>
                    </section>
                  </body>
                </FictionBook>
                """.trimIndent()

            val zipBytes =
                ByteArrayOutputStream()
                    .apply {
                        ZipOutputStream(this).use { zos ->
                            zos.putNextEntry(ZipEntry("crime.fb2"))
                            zos.write(fb2Xml.toByteArray(win1251))
                            zos.closeEntry()
                        }
                    }.toByteArray()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = zipBytes,
                    format = SimpleBookFormat.FB2_ZIP,
                    fallbackTitle = "fallback",
                )

            assertValidEpub3(epubBytes)
            val entries = readEntries(epubBytes)
            assertTrue(entries.getValue("OEBPS/ch001.xhtml").contains("В начале июля"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("Преступление и наказание", metadata.title)
            assertEquals("Фёдор Достоевский", metadata.author)
            assertEquals("ru", metadata.language)
            assertEquals(1, metadata.chapterCount)
            assertTrue(metadata.isGeneratedCover)
            assertTrue(entries.getValue("OEBPS/content.opf").contains("""<meta name="nexo:generated-cover" content="true"/>"""))
        }

    @Test
    fun `mobi6 with palmdoc lz77 exth metadata cover inline image and pagebreak converts to epub3`() =
        runBlocking {
            val coverPng = samplePng("MOBI Cover")
            val figurePng = samplePng("MOBI Figure")
            val html =
                "<html><body>" +
                    "<h1>First Chapter</h1>" +
                    "<p>Hello repeated repeated world from MOBI6.</p>" +
                    "<img recindex=\"00002\" alt=\"fig\"/>" +
                    "<mbp:pagebreak/>" +
                    "<h1>Second Chapter</h1>" +
                    "<p>Second chapter body text.</p>" +
                    "</body></html>"
            val htmlBytes = html.toByteArray(Charsets.UTF_8)
            val compressedText = compressPalmDocLz77(htmlBytes)

            val mobiBytes =
                buildSyntheticMobi(
                    dbName = "Fallback_Name",
                    compression = 2,
                    encryptionType = 0,
                    textRecords = listOf(compressedText),
                    uncompressedTextLen = htmlBytes.size,
                    fullName = "Header Title",
                    exthRecords =
                        listOf(
                            100 to "Jules Verne".toByteArray(Charsets.UTF_8),
                            103 to "Journey beneath the sea.".toByteArray(Charsets.UTF_8),
                            104 to "9780140449136".toByteArray(Charsets.UTF_8),
                            201 to uint32Bytes(0),
                            503 to "Twenty Thousand Leagues".toByteArray(Charsets.UTF_8),
                            524 to "en".toByteArray(Charsets.UTF_8),
                        ),
                    imageRecords = listOf(coverPng, figurePng),
                )

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = mobiBytes,
                    format = SimpleBookFormat.MOBI,
                    fallbackTitle = "fallback",
                )

            assertValidEpub3(epubBytes)
            val entries = readEntries(epubBytes)
            val rawEntries = readRawEntries(epubBytes)

            val ch1 = entries.getValue("OEBPS/ch001.xhtml")
            assertTrue(ch1.contains("First Chapter"))
            assertTrue(ch1.contains("Hello repeated repeated world from MOBI6."))
            assertTrue(ch1.contains("""src="images/img-001.png""""))
            assertFalse(ch1.contains("recindex"))

            val ch2 = entries.getValue("OEBPS/ch002.xhtml")
            assertTrue(ch2.contains("Second Chapter"))
            assertTrue(ch2.contains("Second chapter body text."))

            assertArrayEquals(coverPng, rawEntries.getValue("OEBPS/images/cover.png"))
            assertArrayEquals(figurePng, rawEntries.getValue("OEBPS/images/img-001.png"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("Twenty Thousand Leagues", metadata.title)
            assertEquals("Jules Verne", metadata.author)
            assertEquals("Journey beneath the sea.", metadata.description)
            assertEquals("9780140449136", metadata.isbn13)
            assertEquals("en", metadata.language)
            assertEquals(2, metadata.chapterCount)
            assertArrayEquals(coverPng, metadata.coverImageBytes)
        }

    @Test
    fun `mobi with huffcdic compression decompresses terminal recursive and dict2 phrases`() =
        runBlocking {
            // Phrases:
            // 0 (8-bit code 0xFF): "<h1>Huff"
            // 1 (8-bit code 0xFE): "CDIC</h1>"
            // 2 (8-bit code 0xFD): "<p>Decoded "
            // 3 (8-bit code 0xFC, non-terminal): encodes [0xFF, 0xFE] -> "<h1>HuffCDIC</h1>"
            // 4 (9-bit code 0x0FB -> bytes 0x7D 0x80): "successfully!</p>"
            val huffRecord = buildSyntheticHuffRecord()
            val cdicRecord =
                buildSyntheticCdicRecord(
                    codeBits = 4,
                    phrases =
                        listOf(
                            true to "<h1>Huff".toByteArray(Charsets.UTF_8),
                            true to "CDIC</h1>".toByteArray(Charsets.UTF_8),
                            true to "<p>Decoded ".toByteArray(Charsets.UTF_8),
                            false to byteArrayOf(0xFF.toByte(), 0xFE.toByte()),
                            true to "successfully!</p>".toByteArray(Charsets.UTF_8),
                        ),
                )
            // Stream: phrase 3 (0xFC) + phrase 2 (0xFD) + phrase 4 (9-bit 0x0FB = 0b01111101_1 -> 0x7D, 0x80)
            val compressedText = byteArrayOf(0xFC.toByte(), 0xFD.toByte(), 0x7D.toByte(), 0x80.toByte())
            val expectedText = "<h1>HuffCDIC</h1><p>Decoded successfully!</p>"

            val mobiBytes =
                buildSyntheticMobi(
                    dbName = "HuffBook",
                    compression = 17480,
                    encryptionType = 0,
                    textRecords = listOf(compressedText),
                    uncompressedTextLen = expectedText.toByteArray(Charsets.UTF_8).size,
                    fullName = "HuffCDIC Sample",
                    exthRecords = listOf(100 to "Ada Lovelace".toByteArray(Charsets.UTF_8)),
                    extraRecords = listOf(huffRecord, cdicRecord),
                    huffRecordOffset = 2,
                    huffRecordCount = 2,
                )

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = mobiBytes,
                    format = SimpleBookFormat.MOBI,
                    fallbackTitle = "fallback",
                )

            assertValidEpub3(epubBytes)
            val entries = readEntries(epubBytes)
            val ch1 = entries.getValue("OEBPS/ch001.xhtml")
            assertTrue(ch1.contains("HuffCDIC"))
            assertTrue(ch1.contains("Decoded successfully!"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("HuffCDIC Sample", metadata.title)
            assertEquals("Ada Lovelace", metadata.author)
            assertEquals(1, metadata.chapterCount)
        }

    @Test
    fun `azw3 kf8 standalone with kindle embed images converts cleanly to epub3`() =
        runBlocking {
            val coverPng = samplePng("AZW3 Cover")
            val inlinePng = samplePng("AZW3 Illustration")
            val kf8Html =
                "<html><body>" +
                    "<h1>KF8 Prologue</h1>" +
                    "<p>Rendered from AZW3 container.</p>" +
                    "<img src=\"kindle:embed:0002?mime=image/png\" alt=\"scene\"/>" +
                    "<mbp:pagebreak/>" +
                    "<h1>KF8 Chapter One</h1>" +
                    "<p>Continuation in KF8.</p>" +
                    "</body></html>"
            val kf8Bytes = kf8Html.toByteArray(Charsets.UTF_8)

            val azw3Bytes =
                buildSyntheticMobi(
                    dbName = "KF8_Novel",
                    compression = 1,
                    encryptionType = 0,
                    textRecords = listOf(kf8Bytes),
                    uncompressedTextLen = kf8Bytes.size,
                    fileVersion = 8,
                    fullName = "Kindle Format Eight",
                    exthRecords =
                        listOf(
                            100 to "Ursula K. Le Guin".toByteArray(Charsets.UTF_8),
                            201 to uint32Bytes(0),
                            503 to "Kindle Format Eight".toByteArray(Charsets.UTF_8),
                            524 to "en".toByteArray(Charsets.UTF_8),
                        ),
                    imageRecords = listOf(coverPng, inlinePng),
                )

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = azw3Bytes,
                    format = SimpleBookFormat.AZW3,
                    fallbackTitle = "fallback",
                )

            assertValidEpub3(epubBytes)
            val entries = readEntries(epubBytes)
            val rawEntries = readRawEntries(epubBytes)
            assertTrue(entries.getValue("OEBPS/ch001.xhtml").contains("Rendered from AZW3 container."))
            assertTrue(entries.getValue("OEBPS/ch001.xhtml").contains("""src="images/img-001.png""""))
            assertTrue(entries.getValue("OEBPS/ch002.xhtml").contains("Continuation in KF8."))
            assertArrayEquals(coverPng, rawEntries.getValue("OEBPS/images/cover.png"))
            assertArrayEquals(inlinePng, rawEntries.getValue("OEBPS/images/img-001.png"))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("Kindle Format Eight", metadata.title)
            assertEquals("Ursula K. Le Guin", metadata.author)
            assertEquals(2, metadata.chapterCount)
        }

    @Test
    fun `fb2 sequence extracts series and emits epub3 collection metadata`() =
        runBlocking {
            val fb2Xml =
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
                  <description>
                    <title-info>
                      <author>
                        <first-name>J. R. R.</first-name>
                        <last-name>Tolkien</last-name>
                      </author>
                      <book-title>The Fellowship of the Ring</book-title>
                      <lang>en</lang>
                      <sequence name="The Lord of the Rings" number="01"/>
                    </title-info>
                  </description>
                  <body>
                    <section>
                      <title><p>A Long-expected Party</p></title>
                      <p>When Mr. Bilbo Baggins of Bag End announced his birthday.</p>
                    </section>
                  </body>
                </FictionBook>
                """.trimIndent()

            val epubBytes =
                SimpleFormatEpubPackager.packageToBytes(
                    input = fb2Xml.toByteArray(Charsets.UTF_8),
                    format = SimpleBookFormat.FB2,
                    fallbackTitle = "fallback",
                )

            assertValidEpub3(epubBytes)
            val opf = readEntries(epubBytes).getValue("OEBPS/content.opf")
            assertTrue(
                opf.contains("""<meta property="belongs-to-collection" id="collection-1">The Lord of the Rings</meta>"""),
            )
            assertTrue(
                opf.contains("""<meta refines="#collection-1" property="collection-type">series</meta>"""),
            )
            assertTrue(
                opf.contains("""<meta refines="#collection-1" property="group-position">1</meta>"""),
            )

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals("The Lord of the Rings", metadata.series)
            assertEquals("1", metadata.seriesIndex)
            assertTrue(metadata.tags.contains("The Lord of the Rings #1"))
        }

    @Test
    fun `mobi extracts series from exth 105 html head meta and title patterns`() =
        runBlocking {
            // 1. EXTH 105 explicit series tag
            val html = "<html><body><h1>Chapter 1</h1><p>Psychohistory begins.</p></body></html>"
            val htmlBytes = html.toByteArray(Charsets.UTF_8)
            val mobiExth =
                buildSyntheticMobi(
                    dbName = "Foundation",
                    compression = 1,
                    encryptionType = 0,
                    textRecords = listOf(htmlBytes),
                    uncompressedTextLen = htmlBytes.size,
                    fullName = "Foundation",
                    exthRecords =
                        listOf(
                            100 to "Isaac Asimov".toByteArray(Charsets.UTF_8),
                            105 to "series: Foundation #01".toByteArray(Charsets.UTF_8),
                        ),
                )
            val epubExth = SimpleFormatEpubPackager.packageToBytes(mobiExth, SimpleBookFormat.MOBI, "fallback")
            assertValidEpub3(epubExth)
            val metaExth = parser.extractMetadata(ByteArrayInputStream(epubExth)).getOrThrow()
            assertEquals("Foundation", metaExth.series)
            assertEquals("1", metaExth.seriesIndex)
            assertTrue(metaExth.tags.contains("Foundation #1"))

            // 2. HTML <head> calibre:series + calibre:series_index
            val headHtml =
                """
                <html>
                  <head>
                    <meta name="calibre:series" content="Dune Chronicles"/>
                    <meta name="calibre:series_index" content="2.0"/>
                  </head>
                  <body><h1>Prologue</h1><p>Arrakis awaits.</p></body>
                </html>
                """.trimIndent()
            val headBytes = headHtml.toByteArray(Charsets.UTF_8)
            val mobiHead =
                buildSyntheticMobi(
                    dbName = "Dune_Messiah",
                    compression = 1,
                    encryptionType = 0,
                    textRecords = listOf(headBytes),
                    uncompressedTextLen = headBytes.size,
                    fullName = "Dune Messiah",
                )
            val epubHead = SimpleFormatEpubPackager.packageToBytes(mobiHead, SimpleBookFormat.MOBI, "fallback")
            val metaHead = parser.extractMetadata(ByteArrayInputStream(epubHead)).getOrThrow()
            assertEquals("Dune Chronicles", metaHead.series)
            assertEquals("2", metaHead.seriesIndex)

            // 3. Title / subtitle patterns
            assertEquals("Dune Chronicles" to "2", MobiSeriesExtractor.extractFromTitle("Dune Messiah (Dune Chronicles, Book 2)"))
            assertEquals("Foundation" to "1", MobiSeriesExtractor.extractFromTitle("Foundation (Foundation #1)"))
            assertEquals("Foundation" to "1", MobiSeriesExtractor.extractFromTitle("[Foundation 01] Foundation"))
            assertEquals(
                "The Wheel of Time" to "1",
                MobiSeriesExtractor.extractFromTitle("The Eye of the World: Book 1 of The Wheel of Time"),
            )
        }

    @Test
    fun `mobi6 resolves filepos toc and footnote links across split chapters`() =
        runBlocking {
            val prefix = """<html><body><h1>Contents</h1><p><a filepos=""""
            val mid = """">Go to Chapter 2</a> and <a filepos=""""
            val afterLinks = """">[1]</a></p><mbp:pagebreak/>"""
            val ch2 = """<h1>Chapter Two</h1><p>Body text.</p><mbp:pagebreak/>"""
            val ch3 = """<h1>Notes</h1><p>Footnote one explanation.</p></body></html>"""

            val ch2Offset = prefix.length + 10 + mid.length + 10 + afterLinks.length
            val ch3Offset = ch2Offset + ch2.length
            val html =
                prefix +
                    String.format(java.util.Locale.US, "%010d", ch2Offset) +
                    mid +
                    String.format(java.util.Locale.US, "%010d", ch3Offset) +
                    afterLinks +
                    ch2 +
                    ch3
            val htmlBytes = html.toByteArray(Charsets.UTF_8)

            val mobiBytes =
                buildSyntheticMobi(
                    dbName = "LinkedMOBI",
                    compression = 1,
                    encryptionType = 0,
                    textRecords = listOf(htmlBytes),
                    uncompressedTextLen = htmlBytes.size,
                    fullName = "Linked MOBI",
                )
            val epubBytes = SimpleFormatEpubPackager.packageToBytes(mobiBytes, SimpleBookFormat.MOBI, "fallback")
            assertValidEpub3(epubBytes)

            val entries = readEntries(epubBytes)
            val ch1Out = entries.getValue("OEBPS/ch001.xhtml")
            val ch2Out = entries.getValue("OEBPS/ch002.xhtml")
            val ch3Out = entries.getValue("OEBPS/ch003.xhtml")

            assertTrue("expected ch2 link in ch1, got: $ch1Out", ch1Out.contains("""href="ch002.xhtml#kpos-$ch2Offset""""))
            assertTrue("expected ch3 footnote link in ch1, got: $ch1Out", ch1Out.contains("""href="ch003.xhtml#kpos-$ch3Offset""""))
            assertTrue(ch2Out.contains("""id="kpos-$ch2Offset""""))
            assertTrue(ch3Out.contains("""id="kpos-$ch3Offset""""))
        }

    @Test
    fun `kf8 resolves kindle pos fid links via aid promotion and via frag indx table`() =
        runBlocking {
            // Case A: Direct aid + id + <a name> resolution across chapters without FRAG table
            val htmlAid =
                "<html><body>" +
                    "<h1>TOC</h1>" +
                    """<p><a href="kindle:pos:fid:0002:off:0000000000">Chapter 2</a></p>""" +
                    """<p><a href="kindle:pos:fid:000A:off:0000000000">Note A</a></p>""" +
                    """<p><a href="#legacy-note">Legacy</a></p>""" +
                    "<mbp:pagebreak/>" +
                    """<h1 aid="0002">Second Chapter</h1><p>Content here.</p>""" +
                    "<mbp:pagebreak/>" +
                    """<h1>Endnotes</h1><p id="fn-alpha" aid="000A">Detailed footnote.</p><p><a name="legacy-note"></a>Old note.</p>""" +
                    "</body></html>"
            val htmlAidBytes = htmlAid.toByteArray(Charsets.UTF_8)
            val azw3Aid =
                buildSyntheticMobi(
                    dbName = "KF8Aid",
                    compression = 1,
                    encryptionType = 0,
                    textRecords = listOf(htmlAidBytes),
                    uncompressedTextLen = htmlAidBytes.size,
                    fileVersion = 8,
                    fullName = "KF8 Aid Book",
                )
            val epubAid = SimpleFormatEpubPackager.packageToBytes(azw3Aid, SimpleBookFormat.AZW3, "fallback")
            assertValidEpub3(epubAid)
            val aidEntries = readEntries(epubAid)
            val aidCh1 = aidEntries.getValue("OEBPS/ch001.xhtml")
            val aidCh2 = aidEntries.getValue("OEBPS/ch002.xhtml")
            val aidCh3 = aidEntries.getValue("OEBPS/ch003.xhtml")

            assertTrue("expected aid-0002 link in ch1, got: $aidCh1", aidCh1.contains("""href="ch002.xhtml#aid-0002""""))
            assertTrue("expected fn-alpha link in ch1, got: $aidCh1", aidCh1.contains("""href="ch003.xhtml#fn-alpha""""))
            assertTrue("expected legacy-note link in ch1, got: $aidCh1", aidCh1.contains("""href="ch003.xhtml#legacy-note""""))
            assertTrue(aidCh2.contains("""id="aid-0002""""))
            assertTrue(aidCh3.contains("""id="fn-alpha""""))
            assertTrue(aidCh3.contains("""id="legacy-note""""))

            // Case B: Binary KF8 FRAG/DIV INDX table at record 0 offset 248
            val fragPart1 =
                "<html><body>" +
                    "<h1>Index</h1>" +
                    """<p><a href="kindle:pos:fid:0001:off:0000000000">Jump to Frag 1</a></p>""" +
                    "<mbp:pagebreak/>"
            val fragPart2 = "<h1>Frag Target</h1><p>Resolved via binary INDX.</p></body></html>"
            val fragHtml = fragPart1 + fragPart2
            val fragHtmlBytes = fragHtml.toByteArray(Charsets.UTF_8)
            val frag1ByteOffset = fragPart1.toByteArray(Charsets.UTF_8).size
            val (fragPrimary, fragSecondary) = buildKf8FragIndx(listOf(0, frag1ByteOffset))

            val azw3Frag =
                buildSyntheticMobi(
                    dbName = "KF8Frag",
                    compression = 1,
                    encryptionType = 0,
                    textRecords = listOf(fragHtmlBytes),
                    uncompressedTextLen = fragHtmlBytes.size,
                    fileVersion = 8,
                    fullName = "KF8 Frag Book",
                    extraRecords = listOf(fragPrimary, fragSecondary),
                    fragIndex = 2,
                )
            val epubFrag = SimpleFormatEpubPackager.packageToBytes(azw3Frag, SimpleBookFormat.AZW3, "fallback")
            assertValidEpub3(epubFrag)
            val fragEntries = readEntries(epubFrag)
            val fragCh1 = fragEntries.getValue("OEBPS/ch001.xhtml")
            val fragCh2 = fragEntries.getValue("OEBPS/ch002.xhtml")

            assertTrue(
                "expected FRAG-resolved kpos link in ch1, got: $fragCh1",
                fragCh1.contains("""href="ch002.xhtml#kpos-$frag1ByteOffset""""),
            )
            assertTrue(fragCh2.contains("""id="kpos-$frag1ByteOffset""""))
        }

    @Test
    fun `kf8 multi-body with empty leading cover body preserves all chapters and resolves links`() =
        runBlocking {
            val part0 =
                """<?xml version="1.0" encoding="utf-8"?><!DOCTYPE html>""" +
                    """<html><head><title>Cover</title><style>.hidden { display:none; }</style></head><body></body></html>"""
            val part1 =
                """<html><head><title>TOC</title></head><body>""" +
                    """<h1>Contents</h1>""" +
                    """<p><a href="kindle:pos:fid:0001:off:0000000000">Chapter 1</a></p>""" +
                    """<p><a href="kindle:pos:fid:0002:off:0000000000">Chapter 2</a></p>""" +
                    """</body></html>"""
            val part2 =
                """<html><head><title>Chapter 1</title></head><body aid="0001">""" +
                    """<h1>Chapter One</h1><p>It is a truth universally acknowledged.</p>""" +
                    """</body></html>"""
            val part3 =
                """<html><head><title>Chapter 2</title></head><body aid="0002">""" +
                    """<h1>Chapter Two</h1><p>Mr. Bennet was among the earliest.</p>""" +
                    """</body></html>"""
            val flow0 = part0 + part1 + part2 + part3
            val flow0Bytes = flow0.toByteArray(Charsets.UTF_8)

            val ch1ByteOffset = (part0 + part1).toByteArray(Charsets.UTF_8).size
            val ch2ByteOffset = (part0 + part1 + part2).toByteArray(Charsets.UTF_8).size
            val (fragPrimary, fragSecondary) = buildKf8FragIndx(listOf(0, ch1ByteOffset, ch2ByteOffset))

            val azw3 =
                buildSyntheticMobi(
                    dbName = "MultiBodyKF8",
                    compression = 1,
                    encryptionType = 0,
                    textRecords = listOf(flow0Bytes),
                    uncompressedTextLen = flow0Bytes.size,
                    fileVersion = 8,
                    fullName = "Multi-Body KF8 Novel",
                    extraRecords = listOf(fragPrimary, fragSecondary),
                    fragIndex = 2,
                )

            val epubBytes = SimpleFormatEpubPackager.packageToBytes(azw3, SimpleBookFormat.AZW3, "fallback")
            assertValidEpub3(epubBytes)

            val entries = readEntries(epubBytes)
            val ch1 = entries.getValue("OEBPS/ch001.xhtml")
            val ch2 = entries.getValue("OEBPS/ch002.xhtml")
            val ch3 = entries.getValue("OEBPS/ch003.xhtml")

            assertTrue(ch1.contains("Contents"))
            assertTrue("expected ch2 link in TOC, got: $ch1", ch1.contains("""href="ch002.xhtml#kpos-$ch1ByteOffset""""))
            assertTrue("expected ch3 link in TOC, got: $ch1", ch1.contains("""href="ch003.xhtml#kpos-$ch2ByteOffset""""))
            assertFalse("residual kindle:pos link found in $ch1", ch1.contains("kindle:pos"))
            assertTrue(ch2.contains("It is a truth universally acknowledged."))
            assertTrue(ch2.contains("""id="kpos-$ch1ByteOffset""""))
            assertTrue(ch2.contains("""id="aid-0001""""))
            assertTrue(ch3.contains("Mr. Bennet was among the earliest."))
            assertTrue(ch3.contains("""id="kpos-$ch2ByteOffset""""))
            assertTrue(ch3.contains("""id="aid-0002""""))

            val metadata = parser.extractMetadata(ByteArrayInputStream(epubBytes)).getOrThrow()
            assertEquals(3, metadata.chapterCount)
        }

    @Test
    fun `kf8 fdst flow table slices flow 0 and excludes trailing css and metadata flows`() =
        runBlocking {
            val flow0Html =
                "<html><head><title>Book</title></head><body><h1>Chapter One</h1><p>Clean KF8 narrative text.</p></body></html>"
            val flow1Css = "body { font-family: serif; } .secret-css-leak { color: magenta; }"
            val flow2Meta = """{"generator":"kindlegen-flow2-metadata"}"""
            val combined = flow0Html + flow1Css + flow2Meta
            val flow0Bytes = flow0Html.toByteArray(Charsets.UTF_8)
            val flow1Bytes = flow1Css.toByteArray(Charsets.UTF_8)
            val combinedBytes = combined.toByteArray(Charsets.UTF_8)

            val fdstRecord =
                buildKf8FdstRecord(
                    listOf(
                        0 to flow0Bytes.size,
                        flow0Bytes.size to (flow0Bytes.size + flow1Bytes.size),
                        (flow0Bytes.size + flow1Bytes.size) to combinedBytes.size,
                    ),
                )

            val azw3 =
                buildSyntheticMobi(
                    dbName = "FdstKF8",
                    compression = 1,
                    encryptionType = 0,
                    textRecords = listOf(combinedBytes),
                    uncompressedTextLen = combinedBytes.size,
                    fileVersion = 8,
                    fullName = "FDST Sliced Book",
                    extraRecords = listOf(fdstRecord),
                    fdstIndex = 2,
                )

            val epubBytes = SimpleFormatEpubPackager.packageToBytes(azw3, SimpleBookFormat.AZW3, "fallback")
            assertValidEpub3(epubBytes)

            val entries = readEntries(epubBytes)
            val ch1 = entries.getValue("OEBPS/ch001.xhtml")
            assertTrue(ch1.contains("Clean KF8 narrative text."))
            assertFalse("CSS from flow[1] leaked into chapter XHTML: $ch1", ch1.contains("secret-css-leak"))
            assertFalse("Metadata from flow[2] leaked into chapter XHTML: $ch1", ch1.contains("kindlegen-flow2-metadata"))
        }

    @Test
    fun `drm encrypted mobi and azw3 throw DrmProtectedBookException`() {
        val drmPrimary =
            buildSyntheticMobi(
                dbName = "Locked_Book",
                compression = 2,
                encryptionType = 2,
                textRecords = listOf("encrypted".toByteArray()),
                uncompressedTextLen = 9,
                fullName = "Locked Book",
            )
        try {
            SimpleFormatEpubPackager.packageToBytes(drmPrimary, SimpleBookFormat.MOBI, "Locked")
            fail("Expected DrmProtectedBookException for encrypted MOBI")
        } catch (expected: DrmProtectedBookException) {
            assertNotNull(expected.message)
        }

        // Combo file: primary MOBI6 unencrypted, secondary KF8 header encrypted -> MUST still throw!
        val kf8EncryptedHeader =
            buildRecord0(
                compression = 1,
                encryptionType = 2,
                textRecordCount = 1,
                uncompressedTextLen = 10,
                fileVersion = 8,
                fullName = "Locked KF8",
                exthRecords = emptyList(),
                firstImageIndex = 0xFFFFFFFFL,
                huffRecordOffset = 0xFFFFFFFFL,
                huffRecordCount = 0L,
            )
        val comboBytes =
            buildSyntheticMobi(
                dbName = "Combo_Locked",
                compression = 1,
                encryptionType = 0,
                textRecords = listOf("<p>preview</p>".toByteArray(Charsets.UTF_8)),
                uncompressedTextLen = 14,
                fullName = "Combo Book",
                exthRecords = listOf(121 to uint32Bytes(2)),
                extraRecords = listOf(kf8EncryptedHeader, "<p>secret</p>".toByteArray(Charsets.UTF_8)),
            )
        try {
            SimpleFormatEpubPackager.packageToBytes(comboBytes, SimpleBookFormat.AZW3, "Combo")
            fail("Expected DrmProtectedBookException for encrypted KF8 section")
        } catch (expected: DrmProtectedBookException) {
            assertNotNull(expected.message)
        }
    }

    // ── Verification helpers ────────────────────────────────────────────

    private fun assertValidEpub3(epubBytes: ByteArray) {
        ZipInputStream(ByteArrayInputStream(epubBytes)).use { zis ->
            val first = zis.nextEntry
            assertNotNull("EPUB must not be empty", first)
            assertEquals("mimetype", first!!.name)
            assertEquals(ZipEntry.STORED, first.method)
            assertEquals("application/epub+zip", String(zis.readBytes(), Charsets.US_ASCII))
        }

        val entries = readEntries(epubBytes)
        assertTrue(entries.containsKey("META-INF/container.xml"))
        assertTrue(entries.containsKey("OEBPS/content.opf"))
        assertTrue(entries.containsKey("OEBPS/nav.xhtml"))
        assertTrue(entries.containsKey("OEBPS/toc.ncx"))

        val dbf = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        entries
            .filterKeys { it.endsWith(".xml") || it.endsWith(".opf") || it.endsWith(".ncx") || it.endsWith(".xhtml") }
            .forEach { (name, xml) ->
                try {
                    dbf.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
                } catch (e: Exception) {
                    throw AssertionError("Invalid XML in $name: ${e.message}\n$xml", e)
                }
            }
    }

    private fun readEntries(epubBytes: ByteArray): Map<String, String> = readRawEntries(epubBytes).mapValues { (_, bytes) -> String(bytes, Charsets.UTF_8) }

    private fun readRawEntries(epubBytes: ByteArray): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(epubBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                result[entry.name] = zis.readBytes()
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }

    private fun samplePng(seed: String): ByteArray = SimpleFormatCoverGenerator.generatePngCover(seed, null, SimpleBookFormat.FB2)

    // ── Synthetic MOBI / HuffCDIC / LZ77 builders ───────────────────────

    private fun compressPalmDocLz77(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < input.size) {
            // Look for a simple back-reference match (length 3..10, distance 1..2047)
            var bestDist = 0
            var bestLen = 0
            val windowStart = maxOf(0, i - 2047)
            for (j in windowStart until i) {
                var len = 0
                while (len < 10 && i + len < input.size && input[j + len] == input[i + len]) {
                    len++
                }
                if (len >= 3 && len > bestLen) {
                    bestLen = len
                    bestDist = i - j
                }
            }
            if (bestLen >= 3) {
                val pair = 0x8000 or (bestDist shl 3) or (bestLen - 3)
                out.write((pair ushr 8) and 0xFF)
                out.write(pair and 0xFF)
                i += bestLen
            } else {
                val b = input[i].toInt() and 0xFF
                if (b == 0x20 && i + 1 < input.size) {
                    val next = input[i + 1].toInt() and 0xFF
                    if (next in 0x40..0x7F) {
                        out.write(next xor 0x80)
                        i += 2
                        continue
                    }
                }
                if (b in 0x09..0x7F) {
                    out.write(b)
                } else {
                    out.write(1)
                    out.write(b)
                }
                i++
            }
        }
        return out.toByteArray()
    }

    private fun buildSyntheticHuffRecord(): ByteArray {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        dos.write("HUFF".toByteArray(Charsets.US_ASCII))
        dos.writeInt(24) // headerLength
        dos.writeInt(24) // offset1 (dict1 starts at 24, 256 * 4 = 1024 bytes)
        dos.writeInt(24 + 256 * 4) // offset2 (dict2 starts at 1048, 32 * 8 = 256 bytes)
        dos.writeInt(0)
        dos.writeInt(0)

        // dict1: 0x00..0x7F -> non-terminal codelen=9; 0x80..0xFF -> terminal codelen=8, maxcode=0xFF
        for (i in 0 until 256) {
            if (i < 128) {
                // term = 0, codelen = 9
                dos.writeInt(9)
            } else {
                // term = 0x80, codelen = 8, maxcode = 0xFF
                dos.writeInt((0xFF shl 8) or 0x80 or 8)
            }
        }

        // dict2: 32 pairs of (mincode, maxcode)
        for (len in 1..32) {
            if (len == 9) {
                dos.writeInt(0x000) // mincode
                dos.writeInt(0x0FF) // maxcode
            } else {
                dos.writeInt(0)
                dos.writeInt(0)
            }
        }
        return out.toByteArray()
    }

    private fun buildSyntheticCdicRecord(
        codeBits: Int,
        phrases: List<Pair<Boolean, ByteArray>>,
    ): ByteArray {
        val headerLen = 16
        val tableSize = phrases.size * 2
        val phraseBlob = ByteArrayOutputStream()
        val offsets = IntArray(phrases.size)
        phrases.forEachIndexed { idx, (isTerminal, bytes) ->
            offsets[idx] = tableSize + phraseBlob.size()
            val blen = (if (isTerminal) 0x8000 else 0) or (bytes.size and 0x7FFF)
            phraseBlob.write((blen ushr 8) and 0xFF)
            phraseBlob.write(blen and 0xFF)
            phraseBlob.write(bytes)
        }

        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        dos.write("CDIC".toByteArray(Charsets.US_ASCII))
        dos.writeInt(headerLen)
        dos.writeInt(phrases.size)
        dos.writeInt(codeBits)
        for (off in offsets) {
            dos.writeShort(off)
        }
        dos.write(phraseBlob.toByteArray())
        return out.toByteArray()
    }

    private fun buildKf8FragIndx(offsets: List<Int>): Pair<ByteArray, ByteArray> {
        val primary = ByteArray(64)
        "INDX".toByteArray(Charsets.US_ASCII).copyInto(primary, 0)
        writeU32BE(primary, 4, 64L)
        writeU32BE(primary, 24, 1L)
        writeU32BE(primary, 36, offsets.size.toLong())

        val secOut = ByteArrayOutputStream()
        val secHeader = ByteArray(64)
        "INDX".toByteArray(Charsets.US_ASCII).copyInto(secHeader, 0)
        writeU32BE(secHeader, 4, 64L)
        writeU32BE(secHeader, 24, offsets.size.toLong())
        secOut.write(secHeader)

        val entryPositions = mutableListOf<Int>()
        for (off in offsets) {
            entryPositions.add(secOut.size())
            val label = String.format(java.util.Locale.US, "%010d", off).toByteArray(Charsets.US_ASCII)
            secOut.write(label.size)
            secOut.write(label)
        }
        val idxtStart = secOut.size()
        secOut.write("IDXT".toByteArray(Charsets.US_ASCII))
        for (pos in entryPositions) {
            secOut.write((pos ushr 8) and 0xFF)
            secOut.write(pos and 0xFF)
        }
        val sec = secOut.toByteArray()
        writeU32BE(sec, 20, idxtStart.toLong())
        return primary to sec
    }

    private fun buildKf8FdstRecord(flows: List<Pair<Int, Int>>): ByteArray {
        val headerSize = 12
        val buf = ByteArray(headerSize + flows.size * 8)
        "FDST".toByteArray(Charsets.US_ASCII).copyInto(buf, 0)
        writeU32BE(buf, 4, headerSize.toLong())
        writeU32BE(buf, 8, flows.size.toLong())
        flows.forEachIndexed { idx, (start, end) ->
            val off = headerSize + idx * 8
            writeU32BE(buf, off, start.toLong())
            writeU32BE(buf, off + 4, end.toLong())
        }
        return buf
    }

    @Suppress("LongParameterList")
    private fun buildSyntheticMobi(
        dbName: String,
        compression: Int,
        encryptionType: Int,
        textRecords: List<ByteArray>,
        uncompressedTextLen: Int,
        fileVersion: Int = 6,
        fullName: String,
        exthRecords: List<Pair<Int, ByteArray>> = emptyList(),
        imageRecords: List<ByteArray> = emptyList(),
        extraRecords: List<ByteArray> = emptyList(),
        huffRecordOffset: Long = 0xFFFFFFFFL,
        huffRecordCount: Long = 0L,
        fdstIndex: Long = 0xFFFFFFFFL,
        fragIndex: Long = 0xFFFFFFFFL,
    ): ByteArray {
        val firstImageIndex =
            if (imageRecords.isNotEmpty()) {
                (1 + textRecords.size + extraRecords.size).toLong()
            } else {
                0xFFFFFFFFL
            }
        val rec0 =
            buildRecord0(
                compression = compression,
                encryptionType = encryptionType,
                textRecordCount = textRecords.size,
                uncompressedTextLen = uncompressedTextLen,
                fileVersion = fileVersion,
                fullName = fullName,
                exthRecords = exthRecords,
                firstImageIndex = firstImageIndex,
                huffRecordOffset = huffRecordOffset,
                huffRecordCount = huffRecordCount,
                fdstIndex = fdstIndex,
                fragIndex = fragIndex,
            )
        val allRecords = listOf(rec0) + textRecords + extraRecords + imageRecords
        return assemblePalmDb(dbName, allRecords)
    }

    @Suppress("LongParameterList")
    private fun buildRecord0(
        compression: Int,
        encryptionType: Int,
        textRecordCount: Int,
        uncompressedTextLen: Int,
        fileVersion: Int,
        fullName: String,
        exthRecords: List<Pair<Int, ByteArray>>,
        firstImageIndex: Long,
        huffRecordOffset: Long,
        huffRecordCount: Long,
        fdstIndex: Long = 0xFFFFFFFFL,
        fragIndex: Long = 0xFFFFFFFFL,
    ): ByteArray {
        val mobiHeaderLen = if (fragIndex != 0xFFFFFFFFL) 248 else 232
        val exthBytes =
            if (exthRecords.isNotEmpty()) {
                val body = ByteArrayOutputStream()
                val dos = DataOutputStream(body)
                for ((type, data) in exthRecords) {
                    dos.writeInt(type)
                    dos.writeInt(8 + data.size)
                    dos.write(data)
                }
                val rawLen = 12 + body.size()
                val paddedLen = (rawLen + 3) and 3.inv()
                ByteArrayOutputStream()
                    .apply {
                        val h = DataOutputStream(this)
                        h.write("EXTH".toByteArray(Charsets.US_ASCII))
                        h.writeInt(paddedLen)
                        h.writeInt(exthRecords.size)
                        h.write(body.toByteArray())
                        repeat(paddedLen - rawLen) { h.writeByte(0) }
                    }.toByteArray()
            } else {
                ByteArray(0)
            }

        val fullNameBytes = fullName.toByteArray(Charsets.UTF_8)
        val fullNameOffset = 16 + mobiHeaderLen + exthBytes.size
        val rec0 = ByteArray(fullNameOffset + fullNameBytes.size)

        // PalmDOC header (16 bytes)
        writeU16BE(rec0, 0, compression)
        writeU32BE(rec0, 4, uncompressedTextLen.toLong())
        writeU16BE(rec0, 8, textRecordCount)
        writeU16BE(rec0, 10, 4096)
        writeU16BE(rec0, 12, encryptionType)

        // MOBI header (starts at 16)
        "MOBI".toByteArray(Charsets.US_ASCII).copyInto(rec0, 16)
        writeU32BE(rec0, 20, mobiHeaderLen.toLong())
        writeU32BE(rec0, 24, 2L) // mobiType = Mobipocket Book
        writeU32BE(rec0, 28, 65001L) // UTF-8
        writeU32BE(rec0, 36, fileVersion.toLong())
        writeU32BE(rec0, 84, fullNameOffset.toLong())
        writeU32BE(rec0, 88, fullNameBytes.size.toLong())
        writeU32BE(rec0, 92, 0x09L) // en
        writeU32BE(rec0, 108, firstImageIndex)
        writeU32BE(rec0, 112, huffRecordOffset)
        writeU32BE(rec0, 116, huffRecordCount)
        writeU32BE(rec0, 128, if (exthBytes.isNotEmpty()) 0x40L else 0L)
        if (fdstIndex != 0xFFFFFFFFL) {
            writeU32BE(rec0, 192, fdstIndex)
        }
        if (fragIndex != 0xFFFFFFFFL) {
            writeU32BE(rec0, 248, fragIndex)
        }

        exthBytes.copyInto(rec0, 16 + mobiHeaderLen)
        fullNameBytes.copyInto(rec0, fullNameOffset)
        return rec0
    }

    private fun assemblePalmDb(
        dbName: String,
        records: List<ByteArray>,
    ): ByteArray {
        val headerSize = 78 + records.size * 8 + 2
        val totalSize = headerSize + records.sumOf { it.size }
        val buf = ByteArray(totalSize)
        val nameBytes = dbName.toByteArray(Charsets.ISO_8859_1)
        nameBytes.copyInto(buf, 0, 0, minOf(nameBytes.size, 31))
        "BOOK".toByteArray(Charsets.US_ASCII).copyInto(buf, 60)
        "MOBI".toByteArray(Charsets.US_ASCII).copyInto(buf, 64)
        writeU16BE(buf, 76, records.size)

        var offset = headerSize
        records.forEachIndexed { idx, rec ->
            writeU32BE(buf, 78 + idx * 8, offset.toLong())
            rec.copyInto(buf, offset)
            offset += rec.size
        }
        return buf
    }

    private fun uint32Bytes(value: Int): ByteArray =
        byteArrayOf(
            ((value ushr 24) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            (value and 0xFF).toByte(),
        )

    private fun writeU16BE(
        buf: ByteArray,
        offset: Int,
        value: Int,
    ) {
        buf[offset] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 1] = (value and 0xFF).toByte()
    }

    private fun writeU32BE(
        buf: ByteArray,
        offset: Int,
        value: Long,
    ) {
        buf[offset] = ((value ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }
}
