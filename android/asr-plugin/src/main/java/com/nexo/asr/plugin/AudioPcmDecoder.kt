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

/**
 * Decodes an audio stream (`.mp3`, `.m4a`, `.m4b`, `.ogg`, `.wav`, etc.) from a
 * [ParcelFileDescriptor] into a normalized mono 16 kHz PCM [FloatArray] in `[-1f, 1f]`.
 */
object AudioPcmDecoder {
    const val TARGET_SAMPLE_RATE = 16_000
    private const val CODEC_TIMEOUT_US = 10_000L

    fun decodeToMono16k(
        audioPfd: ParcelFileDescriptor,
        isCancelled: () -> Boolean = { false },
    ): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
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

            var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var pcmEncoding =
                if (inputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    inputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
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
                    val inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                        if (inputBuffer != null) {
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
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
                            }
                        }
                    }
                }

                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = codec.outputFormat
                        if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }

                    outputIndex >= 0 -> {
                        val outputBuffer = codec.getOutputBuffer(outputIndex)
                        if (outputBuffer != null && bufferInfo.size > 0) {
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            val chunk = ByteArray(bufferInfo.size)
                            outputBuffer.get(chunk)
                            val interleaved = decodePcmBytes(chunk, pcmEncoding)
                            val mono = downmixToMono(interleaved, channelCount)
                            monoAccumulator.append(mono)
                        }
                        codec.releaseOutputBuffer(outputIndex, false)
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
                FloatArray(bytes.size) { i -> ((bytes[i].toInt() and 0xFF) - 128) / 128f }
            }

            else -> {
                val shortBuf =
                    ByteBuffer
                        .wrap(bytes)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer()
                val count = shortBuf.remaining()
                FloatArray(count) { shortBuf.get() / 32768f }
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
        initialCapacity: Int = TARGET_SAMPLE_RATE * 10,
    ) {
        private var data = FloatArray(initialCapacity)
        private var size = 0

        fun append(chunk: FloatArray) {
            if (chunk.isEmpty()) return
            val needed = size + chunk.size
            if (needed > data.size) {
                var newCap = data.size.coerceAtLeast(1024)
                while (newCap < needed) {
                    newCap = newCap * 2
                }
                data = data.copyOf(newCap)
            }
            System.arraycopy(chunk, 0, data, size, chunk.size)
            size = needed
        }

        fun toFloatArray(): FloatArray = data.copyOf(size)
    }
}
