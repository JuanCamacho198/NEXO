package com.nexo.asr.plugin

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.floor

/**
 * Decodes an audio stream (`.mp3`, `.m4a`, `.m4b`, `.ogg`, `.wav`, etc.) from a
 * [ParcelFileDescriptor] into normalized mono 16 kHz PCM [FloatArray] in `[-1f, 1f]`.
 *
 * Supports both full-buffer decoding ([decodeToMono16k]) for Parakeet and bounded-RAM
 * chunked streaming ([decodeToMono16kChunks]) for long audiobook chapters with TinyASR.
 */
object AudioPcmDecoder {
    const val TARGET_SAMPLE_RATE = 16_000
    const val DEFAULT_STREAM_CHUNK_SAMPLES = TARGET_SAMPLE_RATE * 10
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val PCM_8BIT_BIAS = 128
    private const val PCM_8BIT_SCALE = 128f
    private const val PCM_16BIT_SCALE = 32768f
    private const val BYTE_MASK = 0xFF
    private const val INITIAL_ACCUMULATOR_SECONDS = 10
    private const val MIN_ACCUMULATOR_CAPACITY = 1024

    fun decodeToMono16k(
        audioPfd: ParcelFileDescriptor,
        isCancelled: () -> Boolean = { false },
    ): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            val track = openAudioTrack(extractor, audioPfd)
            var sampleRate = track.sampleRate
            var channelCount = track.channelCount
            var pcmEncoding = track.pcmEncoding

            codec = MediaCodec.createDecoderByType(track.mime)
            codec.configure(track.inputFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val monoAccumulator = FloatAccumulator()
            var inputDone = false
            var outputDone = false

            while (!outputDone) {
                if (isCancelled()) {
                    throw CancellationException("Audio decoding cancelled")
                }

                if (!inputDone) {
                    inputDone = feedDecoderInput(codec, extractor)
                }

                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val updated = readOutputFormat(codec.outputFormat, sampleRate, channelCount, pcmEncoding)
                        sampleRate = updated.sampleRate
                        channelCount = updated.channelCount
                        pcmEncoding = updated.pcmEncoding
                    }

                    outputIndex >= 0 -> {
                        val mono = extractMonoOutput(codec, outputIndex, bufferInfo, pcmEncoding, channelCount)
                        if (mono.isNotEmpty()) {
                            monoAccumulator.append(mono)
                        }
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            val monoSamples = monoAccumulator.toFloatArray()
            return if (sampleRate != TARGET_SAMPLE_RATE) {
                resampleLinear(monoSamples, sampleRate, TARGET_SAMPLE_RATE)
            } else {
                monoSamples
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Streams decoded mono 16 kHz PCM in fixed-size [FloatArray] chunks (default 10 s / ~640 KB)
     * so multi-hour audiobook chapters never accumulate full PCM arrays in heap memory.
     */
    fun decodeToMono16kChunks(
        audioPfd: ParcelFileDescriptor,
        chunkSamples: Int = DEFAULT_STREAM_CHUNK_SAMPLES,
        isCancelled: () -> Boolean = { false },
        onChunk: (samples: FloatArray, progressFraction: Float) -> Unit,
    ) {
        val safeChunkSize = chunkSamples.coerceAtLeast(TARGET_SAMPLE_RATE)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            val track = openAudioTrack(extractor, audioPfd)
            var sampleRate = track.sampleRate
            var channelCount = track.channelCount
            var pcmEncoding = track.pcmEncoding
            val durationUs = track.durationUs

            codec = MediaCodec.createDecoderByType(track.mime)
            codec.configure(track.inputFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var resampler = StreamingLinearResampler(sampleRate, TARGET_SAMPLE_RATE)
            val chunkBuffer = FloatArray(safeChunkSize)
            var chunkFilled = 0
            var inputDone = false
            var outputDone = false
            var lastProgress = 0f

            fun emitResampled(samples: FloatArray) {
                var srcOffset = 0
                while (srcOffset < samples.size) {
                    val space = safeChunkSize - chunkFilled
                    val copyLen = minOf(space, samples.size - srcOffset)
                    System.arraycopy(samples, srcOffset, chunkBuffer, chunkFilled, copyLen)
                    chunkFilled += copyLen
                    srcOffset += copyLen
                    if (chunkFilled == safeChunkSize) {
                        onChunk(chunkBuffer.copyOf(chunkFilled), lastProgress)
                        chunkFilled = 0
                    }
                }
            }

            while (!outputDone) {
                if (isCancelled()) {
                    throw CancellationException("Audio decoding cancelled")
                }

                if (!inputDone) {
                    inputDone = feedDecoderInput(codec, extractor)
                }

                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val updated = readOutputFormat(codec.outputFormat, sampleRate, channelCount, pcmEncoding)
                        if (updated.sampleRate != sampleRate) {
                            emitResampled(resampler.flush())
                            sampleRate = updated.sampleRate
                            resampler = StreamingLinearResampler(sampleRate, TARGET_SAMPLE_RATE)
                        }
                        channelCount = updated.channelCount
                        pcmEncoding = updated.pcmEncoding
                    }

                    outputIndex >= 0 -> {
                        if (durationUs > 0L && bufferInfo.presentationTimeUs > 0L) {
                            lastProgress =
                                (bufferInfo.presentationTimeUs.toFloat() / durationUs.toFloat())
                                    .coerceIn(lastProgress, 1f)
                        }
                        val mono = extractMonoOutput(codec, outputIndex, bufferInfo, pcmEncoding, channelCount)
                        if (mono.isNotEmpty()) {
                            emitResampled(resampler.process(mono))
                        }
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            emitResampled(resampler.flush())
            if (chunkFilled > 0) {
                onChunk(chunkBuffer.copyOf(chunkFilled), 1f)
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    internal fun downmixToMono(
        interleaved: FloatArray,
        channelCount: Int,
    ): FloatArray {
        if (channelCount <= 1 || interleaved.isEmpty()) return interleaved
        val frameCount = interleaved.size / channelCount
        val mono = FloatArray(frameCount)
        val invChannels = 1f / channelCount
        var src = 0
        for (i in 0 until frameCount) {
            var sum = 0f
            for (ch in 0 until channelCount) {
                sum += interleaved[src++]
            }
            mono[i] = sum * invChannels
        }
        return mono
    }

    internal fun resampleLinear(
        samples: FloatArray,
        fromRate: Int,
        toRate: Int,
    ): FloatArray {
        if (samples.isEmpty() || fromRate <= 0 || toRate <= 0 || fromRate == toRate) {
            return samples
        }
        val ratio = fromRate.toDouble() / toRate.toDouble()
        val outLength = ((samples.size.toDouble() * toRate) / fromRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outLength)
        val lastIndex = samples.size - 1
        for (i in 0 until outLength) {
            val pos = i * ratio
            val idx0 = pos.toInt().coerceIn(0, lastIndex)
            val idx1 = (idx0 + 1).coerceAtMost(lastIndex)
            val frac = (pos - idx0).toFloat()
            out[i] = samples[idx0] + (samples[idx1] - samples[idx0]) * frac
        }
        return out
    }

    /**
     * Stateful linear resampler that maintains fractional phase and boundary sample across
     * chunks so streamed 16 kHz output stays continuous with zero cumulative timing drift.
     */
    internal class StreamingLinearResampler(
        private val fromRate: Int,
        private val toRate: Int,
    ) {
        private val step =
            if (fromRate > 0 && toRate > 0) {
                fromRate.toDouble() / toRate.toDouble()
            } else {
                1.0
            }
        private var totalInputSamples = 0L
        private var outIndex = 0L
        private var prevSample = 0f
        private var hasPrev = false

        fun process(input: FloatArray): FloatArray {
            if (input.isEmpty() || fromRate <= 0 || toRate <= 0 || fromRate == toRate) {
                return input
            }
            val estimated = ((input.size / step) + 2).toInt().coerceAtLeast(1)
            var out = FloatArray(estimated)
            var outCount = 0
            val chunkStart = totalInputSamples.toDouble()
            val limit = (input.size - 1).toDouble()

            while (true) {
                val localPos = outIndex.toDouble() * step - chunkStart
                if (localPos >= limit) break
                val idx0 = floor(localPos).toInt()
                val frac = (localPos - idx0).toFloat()
                val s0 = if (idx0 < 0 && hasPrev) prevSample else input[idx0.coerceAtLeast(0)]
                val s1 = input[(idx0 + 1).coerceIn(0, input.lastIndex)]
                if (outCount == out.size) {
                    out = out.copyOf(out.size * 2)
                }
                out[outCount++] = s0 + (s1 - s0) * frac
                outIndex++
            }

            prevSample = input[input.lastIndex]
            hasPrev = true
            totalInputSamples += input.size.toLong()
            return out.copyOf(outCount)
        }

        fun flush(): FloatArray {
            if (!hasPrev || fromRate <= 0 || toRate <= 0 || fromRate == toRate) {
                return FloatArray(0)
            }
            val expectedTotalOut = ((totalInputSamples.toDouble() * toRate) / fromRate).toLong().coerceAtLeast(1L)
            val remaining = (expectedTotalOut - outIndex).coerceAtLeast(0L).toInt()
            val tail = FloatArray(remaining) { prevSample }
            hasPrev = false
            totalInputSamples = 0L
            outIndex = 0L
            return tail
        }
    }

    private data class AudioTrackMeta(
        val inputFormat: MediaFormat,
        val mime: String,
        val sampleRate: Int,
        val channelCount: Int,
        val pcmEncoding: Int,
        val durationUs: Long,
    )

    private data class OutputFormatMeta(
        val sampleRate: Int,
        val channelCount: Int,
        val pcmEncoding: Int,
    )

    private fun openAudioTrack(
        extractor: MediaExtractor,
        audioPfd: ParcelFileDescriptor,
    ): AudioTrackMeta {
        extractor.setDataSource(audioPfd.fileDescriptor)
        val audioTrackIndex = findAudioTrackIndex(extractor)
        if (audioTrackIndex < 0) {
            throw IOException("No audio track found in input stream")
        }

        extractor.selectTrack(audioTrackIndex)
        val inputFormat = extractor.getTrackFormat(audioTrackIndex)
        val mime =
            inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("Audio track missing MIME type")
        val sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val pcmEncoding =
            if (inputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                inputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }
        val durationUs =
            if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }
        return AudioTrackMeta(
            inputFormat = inputFormat,
            mime = mime,
            sampleRate = sampleRate,
            channelCount = channelCount,
            pcmEncoding = pcmEncoding,
            durationUs = durationUs,
        )
    }

    private fun feedDecoderInput(
        codec: MediaCodec,
        extractor: MediaExtractor,
    ): Boolean {
        val inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
        if (inputIndex < 0) return false
        val inputBuffer = codec.getInputBuffer(inputIndex) ?: return false
        val sampleSize = extractor.readSampleData(inputBuffer, 0)
        return if (sampleSize < 0) {
            codec.queueInputBuffer(
                inputIndex,
                0,
                0,
                0L,
                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
            )
            true
        } else {
            val presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
            codec.queueInputBuffer(
                inputIndex,
                0,
                sampleSize,
                presentationTimeUs,
                0,
            )
            extractor.advance()
            false
        }
    }

    private fun readOutputFormat(
        outFormat: MediaFormat,
        fallbackSampleRate: Int,
        fallbackChannelCount: Int,
        fallbackPcmEncoding: Int,
    ): OutputFormatMeta =
        OutputFormatMeta(
            sampleRate =
                if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                } else {
                    fallbackSampleRate
                },
            channelCount =
                if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                } else {
                    fallbackChannelCount
                },
            pcmEncoding =
                if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else {
                    fallbackPcmEncoding
                },
        )

    private fun extractMonoOutput(
        codec: MediaCodec,
        outputIndex: Int,
        bufferInfo: MediaCodec.BufferInfo,
        pcmEncoding: Int,
        channelCount: Int,
    ): FloatArray {
        val outputBuffer = codec.getOutputBuffer(outputIndex)
        val mono =
            if (outputBuffer != null && bufferInfo.size > 0) {
                outputBuffer.position(bufferInfo.offset)
                outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                val chunk = ByteArray(bufferInfo.size)
                outputBuffer.get(chunk)
                val interleaved = decodePcmBytes(chunk, pcmEncoding)
                downmixToMono(interleaved, channelCount)
            } else {
                FloatArray(0)
            }
        codec.releaseOutputBuffer(outputIndex, false)
        return mono
    }

    private fun decodePcmBytes(
        bytes: ByteArray,
        pcmEncoding: Int,
    ): FloatArray =
        when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floatBuf =
                    ByteBuffer
                        .wrap(bytes)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asFloatBuffer()
                FloatArray(floatBuf.remaining()).also { floatBuf.get(it) }
            }

            AudioFormat.ENCODING_PCM_8BIT -> {
                FloatArray(bytes.size) { i -> ((bytes[i].toInt() and BYTE_MASK) - PCM_8BIT_BIAS) / PCM_8BIT_SCALE }
            }

            else -> {
                val shortBuf =
                    ByteBuffer
                        .wrap(bytes)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer()
                val count = shortBuf.remaining()
                FloatArray(count) { shortBuf.get() / PCM_16BIT_SCALE }
            }
        }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                return i
            }
        }
        return -1
    }

    private class FloatAccumulator(
        initialCapacity: Int = TARGET_SAMPLE_RATE * INITIAL_ACCUMULATOR_SECONDS,
    ) {
        private var data = FloatArray(initialCapacity)
        private var size = 0

        fun append(chunk: FloatArray) {
            if (chunk.isEmpty()) return
            val needed = size + chunk.size
            if (needed > data.size) {
                var newCap = data.size.coerceAtLeast(MIN_ACCUMULATOR_CAPACITY)
                while (newCap < needed) {
                    newCap *= 2
                }
                data = data.copyOf(newCap)
            }
            System.arraycopy(chunk, 0, data, size, chunk.size)
            size = needed
        }

        fun toFloatArray(): FloatArray = data.copyOf(size)
    }
}
