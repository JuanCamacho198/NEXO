package com.nexo.presentation.feature.audiobook

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Pass-through Media3 [BaseAudioProcessor] that computes real-time voice
 * amplitude bands directly from ExoPlayer's decoded PCM buffers — requiring
 * zero `RECORD_AUDIO` permission and leaving the audio stream bit-identical.
 */
@OptIn(UnstableApi::class)
class AudiobookVoiceLevelProcessor(
    private val barCount: Int = DEFAULT_BAR_COUNT,
    private val onLevelsUpdated: ((FloatArray) -> Unit)? = null,
) : BaseAudioProcessor() {
    private val _levels = MutableStateFlow(FloatArray(barCount))
    val levels: StateFlow<FloatArray> = _levels.asStateFlow()

    private val smoothed = FloatArray(barCount)
    private val monoScratch = FloatArray(ANALYSIS_WINDOW_SIZE)
    private var bandFrequenciesHz = buildBandFrequencies(barCount)
    private var configuredSampleRateHz = DEFAULT_SAMPLE_RATE_HZ

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val encoding = inputAudioFormat.encoding
        if (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        configuredSampleRateHz = inputAudioFormat.sampleRate.takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE_HZ
        bandFrequenciesHz = buildBandFrequencies(barCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val analysisSlice = inputBuffer.duplicate().order(inputBuffer.order())
        analyzeBuffer(analysisSlice)

        val output = replaceOutputBuffer(remaining)
        output.put(inputBuffer)
        output.flip()
    }

    override fun onFlush() {
        resetLevels()
    }

    override fun onReset() {
        resetLevels()
    }

    /** Returns all bars to zero (resting state when playback pauses or stops). */
    fun resetLevels() {
        smoothed.fill(0f)
        val zeros = FloatArray(barCount)
        _levels.value = zeros
        onLevelsUpdated?.invoke(zeros)
    }

    private fun analyzeBuffer(buffer: ByteBuffer) {
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val encoding = inputAudioFormat.encoding
        val bytesPerSample = if (encoding == C.ENCODING_PCM_FLOAT) BYTES_PER_FLOAT else BYTES_PER_SHORT
        val frameBytes = channels * bytesPerSample
        val totalFrames = buffer.remaining() / frameBytes
        if (totalFrames <= 0) return

        val sampleCount = minOf(totalFrames, ANALYSIS_WINDOW_SIZE)
        val strideFrames = (totalFrames / sampleCount).coerceAtLeast(1)
        val startPos = buffer.position()

        var sumSquares = 0.0
        for (i in 0 until sampleCount) {
            val frameOffset = startPos + (i * strideFrames) * frameBytes
            var mono = 0f
            for (ch in 0 until channels) {
                val sampleOffset = frameOffset + ch * bytesPerSample
                mono +=
                    if (encoding == C.ENCODING_PCM_FLOAT) {
                        buffer.getFloat(sampleOffset)
                    } else {
                        buffer.getShort(sampleOffset) / PCM16_MAX_VALUE
                    }
            }
            val averaged = (mono / channels).coerceIn(-1f, 1f)
            monoScratch[i] = averaged
            sumSquares += averaged * averaged
        }

        val overallRms = sqrt(sumSquares / sampleCount).toFloat()
        val sampleRate = configuredSampleRateHz.toDouble()
        val effectiveRate = sampleRate / strideFrames.toDouble()
        val next = FloatArray(barCount)

        for (band in 0 until barCount) {
            val rawEnergy =
                if (overallRms < SILENCE_THRESHOLD) {
                    0f
                } else {
                    val targetHz = bandFrequenciesHz[band].coerceAtMost(effectiveRate * NYQUIST_MARGIN)
                    val goertzel = goertzelMagnitude(monoScratch, sampleCount, targetHz, effectiveRate)
                    // Blend spectral band magnitude with overall speech RMS so quiet formants stay readable.
                    val blended = (goertzel * SPECTRAL_WEIGHT + overallRms * RMS_WEIGHT) * DISPLAY_GAIN
                    sqrt(blended.coerceIn(0f, 1f))
                }

            val prev = smoothed[band]
            val factor = if (rawEnergy > prev) ATTACK_SMOOTHING else DECAY_SMOOTHING
            val updated = (prev + (rawEnergy - prev) * factor).coerceIn(0f, 1f)
            smoothed[band] = if (updated < FLOOR_EPSILON) 0f else updated
            next[band] = smoothed[band]
        }

        _levels.value = next
        onLevelsUpdated?.invoke(next)
    }

    private fun goertzelMagnitude(
        samples: FloatArray,
        count: Int,
        targetHz: Double,
        sampleRateHz: Double,
    ): Float {
        if (count <= 1 || sampleRateHz <= 0.0) return 0f
        val omega = 2.0 * PI * targetHz / sampleRateHz
        val coeff = 2.0 * cos(omega)
        var sPrev = 0.0
        var sPrev2 = 0.0
        for (i in 0 until count) {
            // Hann window reduces spectral leakage across adjacent speech bands.
            val window = HANN_HALF * (1.0 - cos(2.0 * PI * i / (count - 1)))
            val s = samples[i] * window + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
        }
        val power = (sPrev2 * sPrev2 + sPrev * sPrev - coeff * sPrev * sPrev2).coerceAtLeast(0.0)
        return (sqrt(power) / (count * HANN_HALF)).toFloat()
    }

    companion object {
        const val DEFAULT_BAR_COUNT: Int = 24
        private const val ANALYSIS_WINDOW_SIZE = 128
        private const val DEFAULT_SAMPLE_RATE_HZ = 44_100
        private const val MIN_VOICE_HZ = 120.0
        private const val MAX_VOICE_HZ = 3_800.0
        private const val NYQUIST_MARGIN = 0.45
        private const val BYTES_PER_SHORT = 2
        private const val BYTES_PER_FLOAT = 4
        private const val PCM16_MAX_VALUE = 32768f
        private const val SILENCE_THRESHOLD = 0.0015f
        private const val SPECTRAL_WEIGHT = 0.72f
        private const val RMS_WEIGHT = 0.28f
        private const val DISPLAY_GAIN = 2.6f
        private const val ATTACK_SMOOTHING = 0.58f
        private const val DECAY_SMOOTHING = 0.24f
        private const val FLOOR_EPSILON = 0.005f
        private const val HANN_HALF = 0.5

        private fun buildBandFrequencies(count: Int): DoubleArray {
            if (count <= 1) return doubleArrayOf(MIN_VOICE_HZ)
            val ratio = ln(MAX_VOICE_HZ / MIN_VOICE_HZ)
            return DoubleArray(count) { idx ->
                val fraction = idx.toDouble() / (count - 1).toDouble()
                MIN_VOICE_HZ * Math.E.pow(ratio * fraction)
            }
        }
    }
}
