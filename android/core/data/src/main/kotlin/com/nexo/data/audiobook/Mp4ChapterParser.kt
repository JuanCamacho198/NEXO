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
 * Lightweight pure-Kotlin ISO BMFF / MP4 Nero chapters (`moov -> udta -> chpl`) parser.
 *
 * Uses random-access box seeking so multi-GB `.m4b` files (even when `moov` sits after
 * `mdat`) are parsed without reading audio payloads into memory. Corrupted, truncated,
 * or chapterless files safely return an empty list.
 */
object Mp4ChapterParser {
    private const val MAX_CHPL_BYTES = 4 * 1024 * 1024
    private const val MAX_MVHD_BYTES = 128

    private data class BoxHeader(
        val type: String,
        val payloadStart: Long,
        val boxEnd: Long,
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

        val udta = findChildBox(source, moov.payloadStart, moov.boxEnd, "udta") ?: return emptyList()
        val chpl = findChildBox(source, udta.payloadStart, udta.boxEnd, "chpl") ?: return emptyList()
        val chplPayload = readBoxPayload(source, chpl, MAX_CHPL_BYTES) ?: return emptyList()

        return parseChplPayload(chplPayload, effectiveTotalDurationMs)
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
