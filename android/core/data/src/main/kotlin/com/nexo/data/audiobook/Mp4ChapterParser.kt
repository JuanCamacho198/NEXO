package com.nexo.data.audiobook

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

data class Mp4Chapter(
    val title: String,
    val startMs: Long,
    val endMs: Long,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/**
 * Lightweight pure-Kotlin ISO BMFF / MP4 chapter parser.
 *
 * Supports Nero chapters (`moov -> udta -> chpl`) as primary source, with fallback
 * to QuickTime chapter tracks (`moov -> trak -> tref -> chap` referencing a text `trak`
 * with `mdia/mdhd` + `mdia/minf/stbl`).
 *
 * Uses random-access box seeking so multi-GB `.m4b` files (even when `moov` sits after
 * `mdat`) are parsed without reading audio payloads into memory. Corrupted, truncated,
 * or chapterless files safely return an empty list.
 */
object Mp4ChapterParser {
    private const val MAX_CHPL_BYTES = 4 * 1024 * 1024
    private const val MAX_MVHD_BYTES = 128
    private const val MAX_TKHD_BYTES = 128
    private const val MAX_MDHD_BYTES = 128
    private const val MAX_TREF_CHAP_BYTES = 1024
    private const val MAX_STBL_BOX_BYTES = 4 * 1024 * 1024
    private const val MAX_CHAPTER_COUNT = 10_000
    private const val MAX_TEXT_SAMPLE_BYTES = 64 * 1024

    private data class BoxHeader(
        val type: String,
        val payloadStart: Long,
        val boxEnd: Long,
    )

    private data class SttsEntry(
        val sampleCount: Long,
        val sampleDelta: Long,
    )

    private data class StscEntry(
        val firstChunk: Long,
        val samplesPerChunk: Long,
    )

    private interface SeekableSource {
        val length: Long

        fun readFully(
            offset: Long,
            buffer: ByteArray,
            length: Int = buffer.size,
        ): Boolean
    }

    private class RandomAccessSource(
        private val raf: RandomAccessFile,
    ) : SeekableSource {
        override val length: Long = raf.length()

        override fun readFully(
            offset: Long,
            buffer: ByteArray,
            length: Int,
        ): Boolean {
            if (offset < 0L || length < 0 || offset + length > this.length) return false
            return try {
                raf.seek(offset)
                raf.readFully(buffer, 0, length)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    private class ByteArraySource(
        private val bytes: ByteArray,
    ) : SeekableSource {
        override val length: Long = bytes.size.toLong()

        override fun readFully(
            offset: Long,
            buffer: ByteArray,
            length: Int,
        ): Boolean {
            if (offset < 0L || length < 0 || offset + length > this.length) return false
            System.arraycopy(bytes, offset.toInt(), buffer, 0, length)
            return true
        }
    }

    fun parse(
        file: File,
        fallbackTotalDurationMs: Long = 0L,
    ): List<Mp4Chapter> {
        if (!file.isFile || !file.canRead()) return emptyList()
        return try {
            RandomAccessFile(file, "r").use { raf ->
                parseSource(RandomAccessSource(raf), fallbackTotalDurationMs)
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun parse(
        bytes: ByteArray,
        fallbackTotalDurationMs: Long = 0L,
    ): List<Mp4Chapter> =
        try {
            parseSource(ByteArraySource(bytes), fallbackTotalDurationMs)
        } catch (_: Throwable) {
            emptyList()
        }

    private fun parseSource(
        source: SeekableSource,
        fallbackTotalDurationMs: Long,
    ): List<Mp4Chapter> {
        val moov = findChildBox(source, 0L, source.length, "moov") ?: return emptyList()

        val mvhdDurationMs =
            findChildBox(source, moov.payloadStart, moov.boxEnd, "mvhd")
                ?.let { readBoxPayload(source, it, MAX_MVHD_BYTES) }
                ?.let(::parseMvhdDurationMs)
                ?: 0L

        val effectiveTotalDurationMs = maxOf(mvhdDurationMs, fallbackTotalDurationMs.coerceAtLeast(0L))

        val udta = findChildBox(source, moov.payloadStart, moov.boxEnd, "udta")
        val chpl = udta?.let { findChildBox(source, it.payloadStart, it.boxEnd, "chpl") }
        val neroChapters =
            chpl
                ?.let { readBoxPayload(source, it, MAX_CHPL_BYTES) }
                ?.let { parseChplPayload(it, effectiveTotalDurationMs) }
                .orEmpty()
        if (neroChapters.isNotEmpty()) return neroChapters

        return parseQuickTimeChapters(source, moov, effectiveTotalDurationMs)
    }

    private fun parseQuickTimeChapters(
        source: SeekableSource,
        moov: BoxHeader,
        totalDurationMs: Long,
    ): List<Mp4Chapter> {
        val tracks = findAllChildBoxes(source, moov.payloadStart, moov.boxEnd, "trak")
        if (tracks.isEmpty()) return emptyList()

        val chapterTrackIds = LinkedHashSet<Long>()
        for (trak in tracks) {
            val tref = findChildBox(source, trak.payloadStart, trak.boxEnd, "tref") ?: continue
            val chap = findChildBox(source, tref.payloadStart, tref.boxEnd, "chap") ?: continue
            val chapPayload = readBoxPayload(source, chap, MAX_TREF_CHAP_BYTES) ?: continue
            var offset = 0
            while (offset + 4 <= chapPayload.size) {
                val trackId = readUInt32Be(chapPayload, offset)
                if (trackId > 0L) chapterTrackIds.add(trackId)
                offset += 4
            }
        }
        if (chapterTrackIds.isEmpty()) return emptyList()

        val tracksById = HashMap<Long, BoxHeader>(tracks.size)
        for (trak in tracks) {
            val tkhd = findChildBox(source, trak.payloadStart, trak.boxEnd, "tkhd") ?: continue
            val tkhdPayload = readBoxPayload(source, tkhd, MAX_TKHD_BYTES) ?: continue
            val trackId = parseTkhdTrackId(tkhdPayload) ?: continue
            if (trackId > 0L) tracksById[trackId] = trak
        }

        for (chapTrackId in chapterTrackIds) {
            val chapTrak = tracksById[chapTrackId] ?: continue
            val parsed = parseQuickTimeChapterTrack(source, chapTrak, totalDurationMs)
            if (parsed.isNotEmpty()) return parsed
        }
        return emptyList()
    }

    private fun parseQuickTimeChapterTrack(
        source: SeekableSource,
        trak: BoxHeader,
        totalDurationMs: Long,
    ): List<Mp4Chapter> {
        val mdia = findChildBox(source, trak.payloadStart, trak.boxEnd, "mdia") ?: return emptyList()
        val mdhd = findChildBox(source, mdia.payloadStart, mdia.boxEnd, "mdhd") ?: return emptyList()
        val mdhdPayload = readBoxPayload(source, mdhd, MAX_MDHD_BYTES) ?: return emptyList()
        val timescale = parseMdhdTimescale(mdhdPayload) ?: return emptyList()
        if (timescale <= 0L) return emptyList()

        val minf = findChildBox(source, mdia.payloadStart, mdia.boxEnd, "minf") ?: return emptyList()
        val stbl = findChildBox(source, minf.payloadStart, minf.boxEnd, "stbl") ?: return emptyList()

        val sttsPayload =
            findChildBox(source, stbl.payloadStart, stbl.boxEnd, "stts")
                ?.let { readBoxPayload(source, it, MAX_STBL_BOX_BYTES) }
                ?: return emptyList()
        val stscPayload =
            findChildBox(source, stbl.payloadStart, stbl.boxEnd, "stsc")
                ?.let { readBoxPayload(source, it, MAX_STBL_BOX_BYTES) }
                ?: return emptyList()
        val stszPayload =
            findChildBox(source, stbl.payloadStart, stbl.boxEnd, "stsz")
                ?.let { readBoxPayload(source, it, MAX_STBL_BOX_BYTES) }
                ?: return emptyList()

        val stcoBox = findChildBox(source, stbl.payloadStart, stbl.boxEnd, "stco")
        val co64Box = if (stcoBox == null) findChildBox(source, stbl.payloadStart, stbl.boxEnd, "co64") else null
        val chunkOffsets =
            when {
                stcoBox != null -> readBoxPayload(source, stcoBox, MAX_STBL_BOX_BYTES)?.let(::parseStco)
                co64Box != null -> readBoxPayload(source, co64Box, MAX_STBL_BOX_BYTES)?.let(::parseCo64)
                else -> null
            } ?: return emptyList()

        val sttsEntries = parseStts(sttsPayload) ?: return emptyList()
        val stscEntries = parseStsc(stscPayload) ?: return emptyList()
        val sampleSizes = parseStsz(stszPayload) ?: return emptyList()

        if (sampleSizes.isEmpty() || chunkOffsets.isEmpty() || stscEntries.isEmpty() || sttsEntries.isEmpty()) {
            return emptyList()
        }

        val sampleOffsets = resolveSampleOffsets(sampleSizes, stscEntries, chunkOffsets) ?: return emptyList()
        val sampleTimes = expandSttsTimesMs(sttsEntries, sampleSizes.size, timescale)
        val count = minOf(sampleOffsets.size, sampleTimes.size)
        if (count == 0) return emptyList()

        data class RawQtChapter(
            val startMs: Long,
            val endMs: Long,
            val title: String,
        )

        val raw = ArrayList<RawQtChapter>(count)
        for (i in 0 until count) {
            val offset = sampleOffsets[i]
            val size = sampleSizes[i]
            if (offset < 0L || size < 2 || offset + size > source.length) {
                return emptyList()
            }
            val bytesToRead = size.coerceAtMost(MAX_TEXT_SAMPLE_BYTES)
            val buffer = ByteArray(bytesToRead)
            if (!source.readFully(offset, buffer, bytesToRead)) {
                return emptyList()
            }
            val textLen = ((buffer[0].toInt() and 0xFF) shl 8) or (buffer[1].toInt() and 0xFF)
            val available = (bytesToRead - 2).coerceAtLeast(0)
            val actualLen = textLen.coerceAtMost(available)
            val decoded = decodeQuickTimeText(buffer, 2, actualLen)
            val cleaned = decoded.trim { it == '\u0000' || it.isWhitespace() }
            val (startMs, endMs) = sampleTimes[i]
            raw.add(RawQtChapter(startMs = startMs, endMs = endMs, title = cleaned))
        }

        if (raw.isEmpty()) return emptyList()
        val sorted = raw.sortedBy { it.startMs }
        return sorted.mapIndexed { index, entry ->
            val endMs =
                if (index + 1 < sorted.size) {
                    maxOf(sorted[index + 1].startMs, entry.startMs)
                } else {
                    maxOf(entry.endMs, totalDurationMs, entry.startMs)
                }
            val resolvedTitle = entry.title.ifEmpty { "Chapter ${index + 1}" }
            Mp4Chapter(title = resolvedTitle, startMs = entry.startMs, endMs = endMs)
        }
    }

    private fun decodeQuickTimeText(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): String {
        if (length <= 0) return ""
        if (length >= 2) {
            val b0 = bytes[offset].toInt() and 0xFF
            val b1 = bytes[offset + 1].toInt() and 0xFF
            if (b0 == 0xFE && b1 == 0xFF) {
                return String(bytes, offset + 2, length - 2, StandardCharsets.UTF_16BE)
            }
            if (b0 == 0xFF && b1 == 0xFE) {
                return String(bytes, offset + 2, length - 2, StandardCharsets.UTF_16LE)
            }
        }
        return String(bytes, offset, length, StandardCharsets.UTF_8)
    }

    private fun parseTkhdTrackId(payload: ByteArray): Long? {
        if (payload.size < 4) return null
        return when (payload[0].toInt() and 0xFF) {
            0 -> if (payload.size >= 16) readUInt32Be(payload, 12) else null
            1 -> if (payload.size >= 24) readUInt32Be(payload, 20) else null
            else -> null
        }
    }

    private fun parseMdhdTimescale(payload: ByteArray): Long? {
        if (payload.size < 4) return null
        return when (payload[0].toInt() and 0xFF) {
            0 -> if (payload.size >= 16) readUInt32Be(payload, 12) else null
            1 -> if (payload.size >= 24) readUInt32Be(payload, 20) else null
            else -> null
        }
    }

    private fun parseStts(payload: ByteArray): List<SttsEntry>? {
        if (payload.size < 8) return null
        val entryCount = readUInt32Be(payload, 4)
        if (entryCount <= 0L || entryCount > MAX_CHAPTER_COUNT) return null
        val required = 8L + entryCount * 8L
        if (required > payload.size) return null
        val entries = ArrayList<SttsEntry>(entryCount.toInt())
        var offset = 8
        for (i in 0 until entryCount.toInt()) {
            val count = readUInt32Be(payload, offset)
            val delta = readUInt32Be(payload, offset + 4)
            entries.add(SttsEntry(sampleCount = count, sampleDelta = delta))
            offset += 8
        }
        return entries
    }

    private fun parseStsc(payload: ByteArray): List<StscEntry>? {
        if (payload.size < 8) return null
        val entryCount = readUInt32Be(payload, 4)
        if (entryCount <= 0L || entryCount > MAX_CHAPTER_COUNT) return null
        val required = 8L + entryCount * 12L
        if (required > payload.size) return null
        val entries = ArrayList<StscEntry>(entryCount.toInt())
        var offset = 8
        for (i in 0 until entryCount.toInt()) {
            val firstChunk = readUInt32Be(payload, offset)
            val samplesPerChunk = readUInt32Be(payload, offset + 4)
            if (firstChunk < 1L || samplesPerChunk <= 0L) return null
            entries.add(StscEntry(firstChunk = firstChunk, samplesPerChunk = samplesPerChunk))
            offset += 12
        }
        return entries
    }

    private fun parseStsz(payload: ByteArray): IntArray? {
        if (payload.size < 12) return null
        val constantSize = readUInt32Be(payload, 4)
        val sampleCount = readUInt32Be(payload, 8)
        if (sampleCount <= 0L || sampleCount > MAX_CHAPTER_COUNT) return null
        val count = sampleCount.toInt()
        if (constantSize > 0L) {
            if (constantSize > Int.MAX_VALUE) return null
            return IntArray(count) { constantSize.toInt() }
        }
        val required = 12L + sampleCount * 4L
        if (required > payload.size) return null
        val sizes = IntArray(count)
        var offset = 12
        for (i in 0 until count) {
            val size = readUInt32Be(payload, offset)
            if (size > Int.MAX_VALUE) return null
            sizes[i] = size.toInt()
            offset += 4
        }
        return sizes
    }

    private fun parseStco(payload: ByteArray): LongArray? {
        if (payload.size < 8) return null
        val entryCount = readUInt32Be(payload, 4)
        if (entryCount <= 0L || entryCount > MAX_CHAPTER_COUNT) return null
        val required = 8L + entryCount * 4L
        if (required > payload.size) return null
        val offsets = LongArray(entryCount.toInt())
        var pos = 8
        for (i in 0 until entryCount.toInt()) {
            offsets[i] = readUInt32Be(payload, pos)
            pos += 4
        }
        return offsets
    }

    private fun parseCo64(payload: ByteArray): LongArray? {
        if (payload.size < 8) return null
        val entryCount = readUInt32Be(payload, 4)
        if (entryCount <= 0L || entryCount > MAX_CHAPTER_COUNT) return null
        val required = 8L + entryCount * 8L
        if (required > payload.size) return null
        val offsets = LongArray(entryCount.toInt())
        var pos = 8
        for (i in 0 until entryCount.toInt()) {
            val value = readInt64Be(payload, pos)
            if (value < 0L) return null
            offsets[i] = value
            pos += 8
        }
        return offsets
    }

    private fun resolveSampleOffsets(
        sampleSizes: IntArray,
        stscEntries: List<StscEntry>,
        chunkOffsets: LongArray,
    ): LongArray? {
        val sampleOffsets = LongArray(sampleSizes.size)
        var sampleIdx = 0
        val totalChunks = chunkOffsets.size
        for (i in stscEntries.indices) {
            val entry = stscEntries[i]
            val firstChunk = entry.firstChunk.toInt()
            val lastChunk =
                if (i + 1 < stscEntries.size) {
                    (stscEntries[i + 1].firstChunk - 1L).coerceAtMost(totalChunks.toLong()).toInt()
                } else {
                    totalChunks
                }
            if (firstChunk < 1 || firstChunk > totalChunks || lastChunk < firstChunk) continue
            for (chunk in firstChunk..lastChunk) {
                var fileOffset = chunkOffsets[chunk - 1]
                var s = 0L
                while (s < entry.samplesPerChunk && sampleIdx < sampleSizes.size) {
                    sampleOffsets[sampleIdx] = fileOffset
                    fileOffset += sampleSizes[sampleIdx].toLong()
                    sampleIdx += 1
                    s += 1L
                }
                if (sampleIdx >= sampleSizes.size) break
            }
            if (sampleIdx >= sampleSizes.size) break
        }
        return if (sampleIdx == sampleSizes.size) sampleOffsets else null
    }

    private fun expandSttsTimesMs(
        sttsEntries: List<SttsEntry>,
        maxSamples: Int,
        timescale: Long,
    ): List<Pair<Long, Long>> {
        val result = ArrayList<Pair<Long, Long>>(maxSamples)
        var cumulativeTicks = 0L
        for (entry in sttsEntries) {
            var remaining = entry.sampleCount
            while (remaining > 0L && result.size < maxSamples) {
                val startMs = (cumulativeTicks * 1_000L) / timescale
                cumulativeTicks += entry.sampleDelta
                val endMs = (cumulativeTicks * 1_000L) / timescale
                result.add(startMs to endMs)
                remaining -= 1L
            }
            if (result.size >= maxSamples) break
        }
        return result
    }

    private fun readBoxHeader(
        source: SeekableSource,
        offset: Long,
        containerEnd: Long,
    ): BoxHeader? {
        if (offset < 0L || offset + 8L > containerEnd) return null
        val header = ByteArray(8)
        if (!source.readFully(offset, header)) return null

        val size32 = readUInt32Be(header, 0)
        val type = String(header, 4, 4, StandardCharsets.ISO_8859_1)

        val headerLen: Long
        val totalSize: Long
        when {
            size32 == 0L -> {
                headerLen = 8L
                totalSize = containerEnd - offset
            }
            size32 == 1L -> {
                if (offset + 16L > containerEnd) return null
                val ext = ByteArray(8)
                if (!source.readFully(offset + 8L, ext)) return null
                val size64 = readInt64Be(ext, 0)
                if (size64 < 16L) return null
                headerLen = 16L
                totalSize = size64
            }
            size32 >= 8L -> {
                headerLen = 8L
                totalSize = size32
            }
            else -> return null
        }

        val payloadStart = offset + headerLen
        val rawEnd = if (totalSize > containerEnd - offset) containerEnd else offset + totalSize
        if (rawEnd < payloadStart) return null
        return BoxHeader(type = type, payloadStart = payloadStart, boxEnd = rawEnd)
    }

    private fun findChildBox(
        source: SeekableSource,
        start: Long,
        end: Long,
        targetType: String,
    ): BoxHeader? {
        var cursor = start
        while (cursor < end) {
            val header = readBoxHeader(source, cursor, end) ?: return null
            if (header.type == targetType) return header
            if (header.boxEnd <= cursor) return null
            cursor = header.boxEnd
        }
        return null
    }

    private fun findAllChildBoxes(
        source: SeekableSource,
        start: Long,
        end: Long,
        targetType: String,
    ): List<BoxHeader> {
        val matches = mutableListOf<BoxHeader>()
        var cursor = start
        while (cursor < end) {
            val header = readBoxHeader(source, cursor, end) ?: break
            if (header.type == targetType) matches.add(header)
            if (header.boxEnd <= cursor) break
            cursor = header.boxEnd
        }
        return matches
    }

    private fun readBoxPayload(
        source: SeekableSource,
        header: BoxHeader,
        maxBytes: Int,
    ): ByteArray? {
        val len = (header.boxEnd - header.payloadStart).coerceAtMost(maxBytes.toLong()).toInt()
        if (len <= 0) return ByteArray(0)
        val buffer = ByteArray(len)
        return if (source.readFully(header.payloadStart, buffer, len)) buffer else null
    }

    private fun parseMvhdDurationMs(payload: ByteArray): Long? {
        if (payload.size < 4) return null
        val version = payload[0].toInt() and 0xFF
        val timescale: Long
        val duration: Long
        when (version) {
            0 -> {
                if (payload.size < 20) return null
                timescale = readUInt32Be(payload, 12)
                duration = readUInt32Be(payload, 16)
                if (duration == 0xFFFFFFFFL) return null
            }
            1 -> {
                if (payload.size < 32) return null
                timescale = readUInt32Be(payload, 20)
                duration = readInt64Be(payload, 24)
                if (duration < 0L || duration == Long.MAX_VALUE) return null
            }
            else -> return null
        }
        if (timescale <= 0L) return null
        return (duration * 1_000L) / timescale
    }

    private fun parseChplPayload(
        payload: ByteArray,
        totalDurationMs: Long,
    ): List<Mp4Chapter> {
        if (payload.size < 5) return emptyList()
        val version = payload[0].toInt() and 0xFF
        val countOffset = if (version != 0) 8 else 4
        if (countOffset >= payload.size) return emptyList()

        val count = payload[countOffset].toInt() and 0xFF
        if (count == 0) return emptyList()

        var offset = countOffset + 1
        val raw = ArrayList<Pair<Long, String>>(count)

        for (i in 0 until count) {
            if (offset + 9 > payload.size) break
            val start100ns = readInt64Be(payload, offset)
            offset += 8
            val titleLen = payload[offset].toInt() and 0xFF
            offset += 1
            if (offset + titleLen > payload.size) break

            val rawTitle = String(payload, offset, titleLen, StandardCharsets.UTF_8)
            offset += titleLen

            val cleaned = rawTitle.trim { it == '\u0000' || it.isWhitespace() }
            val startMs = if (start100ns <= 0L) 0L else start100ns / 10_000L
            raw.add(startMs to cleaned)
        }

        if (raw.isEmpty()) return emptyList()
        val sorted = raw.sortedBy { it.first }

        return sorted.mapIndexed { index, (startMs, title) ->
            val endMs =
                if (index + 1 < sorted.size) {
                    maxOf(sorted[index + 1].first, startMs)
                } else {
                    maxOf(totalDurationMs, startMs)
                }
            val resolvedTitle = title.ifEmpty { "Chapter ${index + 1}" }
            Mp4Chapter(title = resolvedTitle, startMs = startMs, endMs = endMs)
        }
    }

    private fun readUInt32Be(
        bytes: ByteArray,
        offset: Int,
    ): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    private fun readInt64Be(
        bytes: ByteArray,
        offset: Int,
    ): Long = ByteBuffer.wrap(bytes, offset, 8).order(ByteOrder.BIG_ENDIAN).long
}
