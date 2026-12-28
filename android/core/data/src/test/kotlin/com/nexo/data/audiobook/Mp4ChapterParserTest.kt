package com.nexo.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class Mp4ChapterParserTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `parses ordered Nero chapters with mvhd duration from bytes and file`() {
        val bytes =
            syntheticM4b(
                entries =
                    listOf(
                        0L to "Prologue",
                        60_000L to "Chapter 1: Arrakis",
                        180_000L to "Chapter 2: Caladan",
                    ),
                totalDurationMs = 300_000L,
            )

        val expected =
            listOf(
                Mp4Chapter(title = "Prologue", startMs = 0L, endMs = 60_000L),
                Mp4Chapter(title = "Chapter 1: Arrakis", startMs = 60_000L, endMs = 180_000L),
                Mp4Chapter(title = "Chapter 2: Caladan", startMs = 180_000L, endMs = 300_000L),
            )

        assertEquals(expected, Mp4ChapterParser.parse(bytes))

        val file = File(tempFolder.root, "dune.m4b").apply { writeBytes(bytes) }
        val fromFile = Mp4ChapterParser.parse(file)
        assertEquals(expected, fromFile)
        assertEquals(listOf(60_000L, 120_000L, 120_000L), fromFile.map { it.durationMs })
    }

    @Test
    fun `sorts out-of-order chapters and fills blank titles`() {
        val bytes =
            syntheticM4b(
                entries = listOf(90_000L to "Second", 0L to "   "),
                totalDurationMs = 150_000L,
            )

        val chapters = Mp4ChapterParser.parse(bytes)
        assertEquals(2, chapters.size)
        assertEquals(Mp4Chapter(title = "Chapter 1", startMs = 0L, endMs = 90_000L), chapters[0])
        assertEquals(Mp4Chapter(title = "Second", startMs = 90_000L, endMs = 150_000L), chapters[1])
    }

    @Test
    fun `supports 64-bit extended mdat box before moov and fallback total duration`() {
        val out = ByteArrayOutputStream()
        // 64-bit extended mdat box: size32 = 1, type = mdat, size64 = 24 (16 header + 8 payload)
        out.write(int32Be(1))
        out.write("mdat".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(int64Be(24L))
        out.write(ByteArray(8))
        out.write(mp4Box("moov", mp4Box("udta", chplV1(listOf(0L to "Intro", 5_000L to "Body")))))

        val chapters = Mp4ChapterParser.parse(out.toByteArray(), fallbackTotalDurationMs = 20_000L)
        assertEquals(
            listOf(
                Mp4Chapter(title = "Intro", startMs = 0L, endMs = 5_000L),
                Mp4Chapter(title = "Body", startMs = 5_000L, endMs = 20_000L),
            ),
            chapters,
        )
    }

    @Test
    fun `returns empty list safely for chapterless, corrupted, or truncated inputs`() {
        val noChpl = syntheticM4b(entries = emptyList(), totalDurationMs = 120_000L)
        assertTrue(Mp4ChapterParser.parse(noChpl).isEmpty())
        assertTrue(Mp4ChapterParser.parse(ByteArray(0)).isEmpty())
        assertTrue(Mp4ChapterParser.parse("not an mp4 file".toByteArray()).isEmpty())
        assertTrue(Mp4ChapterParser.parse(byteArrayOf(0, 0, 0, 4, 'm'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte())).isEmpty())
        assertTrue(Mp4ChapterParser.parse(File(tempFolder.root, "missing.m4b")).isEmpty())

        val valid = syntheticM4b(entries = listOf(0L to "One", 10_000L to "Two"), totalDurationMs = 20_000L)
        val truncated = valid.copyOf(valid.size - 6)
        assertTrue(Mp4ChapterParser.parse(truncated).size <= 1)
    }

    @Test
    fun `parses QuickTime tref chap chapters without chpl from bytes and file`() {
        val bytes =
            syntheticQuickTimeChapterM4b(
                chapters =
                    listOf(
                        60_000L to "Prologue",
                        120_000L to "Chapter 1: Arrakis",
                        120_000L to "Chapter 2: Caladan",
                    ),
                timescale = 1_000,
                useCo64 = false,
            )

        val expected =
            listOf(
                Mp4Chapter(title = "Prologue", startMs = 0L, endMs = 60_000L),
                Mp4Chapter(title = "Chapter 1: Arrakis", startMs = 60_000L, endMs = 180_000L),
                Mp4Chapter(title = "Chapter 2: Caladan", startMs = 180_000L, endMs = 300_000L),
            )

        assertEquals(expected, Mp4ChapterParser.parse(bytes))

        val file = File(tempFolder.root, "quicktime_chapters.m4b").apply { writeBytes(bytes) }
        val fromFile = Mp4ChapterParser.parse(file)
        assertEquals(expected, fromFile)
        assertEquals(listOf(60_000L, 120_000L, 120_000L), fromFile.map { it.durationMs })
    }

    @Test
    fun `parses QuickTime tref chap chapters with co64 offsets and prefers chpl when both exist`() {
        val qtCo64 =
            syntheticQuickTimeChapterM4b(
                chapters = listOf(45_000L to "Part I", 55_000L to "Part II"),
                timescale = 1_000,
                useCo64 = true,
            )
        assertEquals(
            listOf(
                Mp4Chapter(title = "Part I", startMs = 0L, endMs = 45_000L),
                Mp4Chapter(title = "Part II", startMs = 45_000L, endMs = 100_000L),
            ),
            Mp4ChapterParser.parse(qtCo64),
        )

        val both =
            syntheticQuickTimeChapterM4b(
                chapters = listOf(45_000L to "QT Chapter 1", 55_000L to "QT Chapter 2"),
                timescale = 1_000,
                useCo64 = false,
                neroChplEntries = listOf(0L to "Nero First", 30_000L to "Nero Second"),
            )
        assertEquals(
            listOf(
                Mp4Chapter(title = "Nero First", startMs = 0L, endMs = 30_000L),
                Mp4Chapter(title = "Nero Second", startMs = 30_000L, endMs = 100_000L),
            ),
            Mp4ChapterParser.parse(both),
        )

        // Truncated QuickTime chapter file degrades safely to empty list
        val truncatedQt = qtCo64.copyOf(qtCo64.size / 2)
        assertTrue(Mp4ChapterParser.parse(truncatedQt).isEmpty())
    }

    companion object {
        fun syntheticM4b(
            entries: List<Pair<Long, String>>,
            totalDurationMs: Long?,
        ): ByteArray {
            val ftyp = mp4Box("ftyp", "M4B \u0000\u0000\u0000\u0000M4B mp42isom".toByteArray(StandardCharsets.ISO_8859_1))
            val mdat = mp4Box("mdat", ByteArray(32) { 0xAA.toByte() })
            val moovPayload = ByteArrayOutputStream()
            if (totalDurationMs != null) {
                moovPayload.write(mvhdV0(timescale = 1_000, duration = totalDurationMs.toInt()))
            }
            if (entries.isNotEmpty()) {
                moovPayload.write(mp4Box("udta", chplV1(entries)))
            }
            val moov = mp4Box("moov", moovPayload.toByteArray())

            return ByteArrayOutputStream()
                .apply {
                    write(ftyp)
                    write(mdat)
                    write(moov)
                }.toByteArray()
        }

        private fun mp4Box(
            fourcc: String,
            payload: ByteArray,
        ): ByteArray =
            ByteArrayOutputStream()
                .apply {
                    write(int32Be(8 + payload.size))
                    write(fourcc.toByteArray(StandardCharsets.ISO_8859_1))
                    write(payload)
                }.toByteArray()

        private fun mvhdV0(
            timescale: Int,
            duration: Int,
        ): ByteArray {
            val payload = ByteArray(20)
            payload[0] = 0
            System.arraycopy(int32Be(timescale), 0, payload, 12, 4)
            System.arraycopy(int32Be(duration), 0, payload, 16, 4)
            return mp4Box("mvhd", payload)
        }

        private fun chplV1(entries: List<Pair<Long, String>>): ByteArray {
            val payload = ByteArrayOutputStream()
            payload.write(1) // version 1
            payload.write(ByteArray(3)) // flags
            payload.write(int32Be(0)) // reserved
            payload.write(entries.size)
            for ((startMs, title) in entries) {
                payload.write(int64Be(startMs * 10_000L))
                val titleBytes = title.toByteArray(StandardCharsets.UTF_8)
                payload.write(titleBytes.size)
                payload.write(titleBytes)
            }
            return mp4Box("chpl", payload.toByteArray())
        }

        private fun int32Be(value: Int): ByteArray =
            ByteBuffer
                .allocate(4)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(value)
                .array()

        private fun int64Be(value: Long): ByteArray =
            ByteBuffer
                .allocate(8)
                .order(ByteOrder.BIG_ENDIAN)
                .putLong(value)
                .array()

        private fun int16Be(value: Int): ByteArray = byteArrayOf(((value ushr 8) and 0xFF).toByte(), (value and 0xFF).toByte())

        fun syntheticQuickTimeChapterM4b(
            chapters: List<Pair<Long, String>>,
            timescale: Int = 1_000,
            useCo64: Boolean = false,
            neroChplEntries: List<Pair<Long, String>> = emptyList(),
        ): ByteArray {
            val ftyp = mp4Box("ftyp", "M4B \u0000\u0000\u0000\u0000M4B mp42isom".toByteArray(StandardCharsets.ISO_8859_1))

            // Build text samples in mdat: each sample is 2-byte BE length + UTF-8 title bytes
            val samplePayloads =
                chapters.map { (_, title) ->
                    val utf8 = title.toByteArray(StandardCharsets.UTF_8)
                    ByteArrayOutputStream()
                        .apply {
                            write(int16Be(utf8.size))
                            write(utf8)
                        }.toByteArray()
                }
            val mdatBody = ByteArrayOutputStream()
            // Leading audio filler bytes to verify offset calculation into mdat
            val audioFiller = ByteArray(16) { 0x55.toByte() }
            mdatBody.write(audioFiller)

            val mdatPayloadStartOffset = ftyp.size.toLong() + 8L
            val chunkOffsets = mutableListOf<Long>()
            var cursor = mdatPayloadStartOffset + audioFiller.size
            for (sample in samplePayloads) {
                chunkOffsets.add(cursor)
                mdatBody.write(sample)
                cursor += sample.size
            }
            val mdat = mp4Box("mdat", mdatBody.toByteArray())

            val totalTicks = chapters.sumOf { it.first }
            val totalDurationMs = (totalTicks * 1_000L) / timescale

            val audioTrack =
                mp4Box(
                    "trak",
                    ByteArrayOutputStream()
                        .apply {
                            write(tkhdV0(trackId = 1))
                            write(mp4Box("tref", mp4Box("chap", int32Be(2))))
                        }.toByteArray(),
                )

            val sttsPayload =
                ByteArrayOutputStream()
                    .apply {
                        write(ByteArray(4)) // version + flags
                        write(int32Be(chapters.size))
                        for ((durationTicks, _) in chapters) {
                            write(int32Be(1))
                            write(int32Be(durationTicks.toInt()))
                        }
                    }.toByteArray()

            val stscPayload =
                ByteArrayOutputStream()
                    .apply {
                        write(ByteArray(4)) // version + flags
                        write(int32Be(1)) // 1 entry: 1 sample per chunk starting at chunk 1
                        write(int32Be(1)) // first_chunk
                        write(int32Be(1)) // samples_per_chunk
                        write(int32Be(1)) // sample_description_index
                    }.toByteArray()

            val stszPayload =
                ByteArrayOutputStream()
                    .apply {
                        write(ByteArray(4)) // version + flags
                        write(int32Be(0)) // variable sample sizes
                        write(int32Be(samplePayloads.size))
                        for (sample in samplePayloads) {
                            write(int32Be(sample.size))
                        }
                    }.toByteArray()

            val chunkOffsetBox =
                if (useCo64) {
                    val co64Payload =
                        ByteArrayOutputStream()
                            .apply {
                                write(ByteArray(4))
                                write(int32Be(chunkOffsets.size))
                                for (off in chunkOffsets) {
                                    write(int64Be(off))
                                }
                            }.toByteArray()
                    mp4Box("co64", co64Payload)
                } else {
                    val stcoPayload =
                        ByteArrayOutputStream()
                            .apply {
                                write(ByteArray(4))
                                write(int32Be(chunkOffsets.size))
                                for (off in chunkOffsets) {
                                    write(int32Be(off.toInt()))
                                }
                            }.toByteArray()
                    mp4Box("stco", stcoPayload)
                }

            val stbl =
                mp4Box(
                    "stbl",
                    ByteArrayOutputStream()
                        .apply {
                            write(mp4Box("stts", sttsPayload))
                            write(mp4Box("stsc", stscPayload))
                            write(mp4Box("stsz", stszPayload))
                            write(chunkOffsetBox)
                        }.toByteArray(),
                )
            val mdia =
                mp4Box(
                    "mdia",
                    ByteArrayOutputStream()
                        .apply {
                            write(mdhdV0(timescale = timescale, duration = totalTicks.toInt()))
                            write(mp4Box("minf", stbl))
                        }.toByteArray(),
                )
            val textTrack =
                mp4Box(
                    "trak",
                    ByteArrayOutputStream()
                        .apply {
                            write(tkhdV0(trackId = 2))
                            write(mdia)
                        }.toByteArray(),
                )

            val moovPayload =
                ByteArrayOutputStream()
                    .apply {
                        write(mvhdV0(timescale = 1_000, duration = totalDurationMs.toInt()))
                        write(audioTrack)
                        write(textTrack)
                        if (neroChplEntries.isNotEmpty()) {
                            write(mp4Box("udta", chplV1(neroChplEntries)))
                        }
                    }.toByteArray()
            val moov = mp4Box("moov", moovPayload)

            return ByteArrayOutputStream()
                .apply {
                    write(ftyp)
                    write(mdat)
                    write(moov)
                }.toByteArray()
        }

        private fun tkhdV0(trackId: Int): ByteArray {
            val payload = ByteArray(20)
            payload[0] = 0 // version 0
            System.arraycopy(int32Be(trackId), 0, payload, 12, 4)
            return mp4Box("tkhd", payload)
        }

        private fun mdhdV0(
            timescale: Int,
            duration: Int,
        ): ByteArray {
            val payload = ByteArray(20)
            payload[0] = 0 // version 0
            System.arraycopy(int32Be(timescale), 0, payload, 12, 4)
            System.arraycopy(int32Be(duration), 0, payload, 16, 4)
            return mp4Box("mdhd", payload)
        }
    }
}
