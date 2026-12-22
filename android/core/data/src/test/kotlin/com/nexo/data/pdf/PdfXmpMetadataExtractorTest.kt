package com.nexo.data.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PdfXmpMetadataExtractorTest {
    @Test
    fun extract_parsesEmbeddedXmpPacketWithAllFields() {
        val xmpPacket =
            """
            %PDF-1.7
            1 0 obj
            << /Type /Metadata /Subtype /XML >>
            stream
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                       xmlns:dc="http://purl.org/dc/elements/1.1/"
                       xmlns:prism="http://prismstandard.org/namespaces/basic/2.0/">
                <rdf:Description rdf:about="">
                  <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Designing Data-Intensive Applications</rdf:li></rdf:Alt></dc:title>
                  <dc:creator><rdf:Seq><rdf:li>Kleppmann, Martin</rdf:li></rdf:Seq></dc:creator>
                  <dc:description><rdf:Alt><rdf:li>&lt;p&gt;Big ideas behind &amp;amp; reliable systems.&lt;/p&gt;</rdf:li></rdf:Alt></dc:description>
                  <dc:language><rdf:Bag><rdf:li>en</rdf:li></rdf:Bag></dc:language>
                  <dc:subject><rdf:Bag><rdf:li>Distributed Systems</rdf:li><rdf:li>Databases</rdf:li></rdf:Bag></dc:subject>
                  <prism:isbn>978-1-4493-7332-0</prism:isbn>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
            endstream
            endobj
            %%EOF
            """.trimIndent()

        val extracted = PdfXmpMetadataExtractor.extract(xmpPacket.toByteArray(Charsets.UTF_8))

        assertEquals("Designing Data-Intensive Applications", extracted.title)
        assertEquals("Martin Kleppmann", extracted.author)
        assertEquals("Big ideas behind & reliable systems.", extracted.description)
        assertEquals("en", extracted.language)
        assertEquals(listOf("Distributed Systems", "Databases"), extracted.tags)
        assertEquals("9781449373320", extracted.isbn13)
    }

    @Test
    fun extract_fallsBackToInfoDictionaryWhenXmpIsAbsent() {
        val pdfBytes =
            """
            %PDF-1.4
            2 0 obj
            <<
              /Title (Clean Architecture)
              /Author (Martin, Robert C.)
              /Subject (Software craftsmanship ISBN 0-14-143951-3)
              /Keywords (architecture, clean code; software)
            >>
            endobj
            %%EOF
            """.trimIndent().toByteArray(Charsets.ISO_8859_1)

        val extracted = PdfXmpMetadataExtractor.extract(pdfBytes)

        assertEquals("Clean Architecture", extracted.title)
        assertEquals("Robert C. Martin", extracted.author)
        assertEquals("Software craftsmanship ISBN 0-14-143951-3", extracted.description)
        assertEquals(listOf("architecture", "clean code", "software"), extracted.tags)
        assertEquals("9780141439518", extracted.isbn13)
    }

    @Test
    fun extract_rejectsJunkTitlesAndJunkAuthors() {
        val junkCases =
            listOf(
                "Microsoft Word - Chapter1.docx",
                "Untitled",
                "Document1",
                "PowerPoint Presentation",
                "thesis_final.indd",
                "paper.tex",
                "draft.doc",
            )

        for (junkTitle in junkCases) {
            val pdfBytes =
                """
                %PDF-1.7
                << /Title ($junkTitle) /Author (Admin) >>
                %%EOF
                """.trimIndent().toByteArray(Charsets.ISO_8859_1)

            val extracted = PdfXmpMetadataExtractor.extract(pdfBytes)
            assertNull("Expected junk title '$junkTitle' to be rejected", extracted.title)
            assertNull("Expected junk author 'Admin' to be rejected", extracted.author)
        }
    }

    @Test
    fun extract_fallsBackToValidInfoTitleWhenXmpTitleIsJunk() {
        val pdfBytes =
            """
            %PDF-1.7
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                       xmlns:dc="http://purl.org/dc/elements/1.1/">
                <rdf:Description rdf:about="">
                  <dc:title><rdf:Alt><rdf:li>Untitled</rdf:li></rdf:Alt></dc:title>
                  <dc:creator><rdf:Seq><rdf:li>User</rdf:li></rdf:Seq></dc:creator>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
            << /Title (Domain-Driven Design) /Author (Eric Evans) >>
            %%EOF
            """.trimIndent().toByteArray(Charsets.UTF_8)

        val extracted = PdfXmpMetadataExtractor.extract(pdfBytes)
        assertEquals("Domain-Driven Design", extracted.title)
        assertEquals("Eric Evans", extracted.author)
    }
}
