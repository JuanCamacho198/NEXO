package com.nexo.presentation.feature.audiobook

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(UnstableApi::class)
class AudiobookVoiceLevelProcessorTest {
    @Test
    fun `initial levels are zeroed with default 24 bars`() {
        val processor = AudiobookVoiceLevelProcessor()
        val initial = processor.levels.value
        assertEquals(AudiobookVoiceLevelProcessor.DEFAULT_BAR_COUNT, initial.size)
        assertTrue(initial.all { it == 0f })
    }

    @Test
    fun `silence PCM16 buffer produces zero levels and passes audio through unchanged`() {
        val processor = AudiobookVoiceLevelProcessor()
        val format = AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT)
        assertEquals(format, processor.configure(format))
        processor.flush()

        val samples = ShortArray(256) { 0 }
        val input = pcm16Buffer(samples)
        processor.queueInput(input)

        val output = processor.output
        assertEquals(samples.size * 2, output.remaining())
        val outBytes = ByteArray(output.remaining())
        output.get(outBytes)
        assertTrue(outBytes.all { it == 0.toByte() })
        assertTrue(processor.levels.value.all { it == 0f })
    }

    @Test
    fun `voiced PCM16 sine wave produces normalized non-zero bars and preserves output samples`() {
        val processor = AudiobookVoiceLevelProcessor()
        val format = AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.flush()

        val frames = 512
        val samples = ShortArray(frames * 2)
        for (i in 0 until frames) {
            val value = (sin(2.0 * PI * 440.0 * i / 44_100.0) * 20_000.0).roundToInt().toShort()
            samples[i * 2] = value
            samples[i * 2 + 1] = value
        }
        val input = pcm16Buffer(samples)
        val expectedBytes = ByteArray(input.remaining()).also { input.duplicate().get(it) }

        processor.queueInput(input)

        val output = processor.output
        val actualBytes = ByteArray(output.remaining())
        output.get(actualBytes)
        assertArrayEquals(expectedBytes, actualBytes)

        val levels = processor.levels.value
        assertEquals(AudiobookVoiceLevelProcessor.DEFAULT_BAR_COUNT, levels.size)
        assertTrue("Expected at least one active bar, got ${levels.toList()}", levels.any { it > 0.05f })
        assertTrue("All bars must be normalized 0..1", levels.all { it in 0f..1f })
    }

    @Test
    fun `resetLevels and flush return all bars to rest`() {
        val processor = AudiobookVoiceLevelProcessor()
        processor.configure(AudioFormat(44_100, 1, C.ENCODING_PCM_16BIT))
        processor.flush()

        val samples =
            ShortArray(512) { i ->
                (sin(2.0 * PI * 600.0 * i / 44_100.0) * 24_000.0).roundToInt().toShort()
            }
        processor.queueInput(pcm16Buffer(samples))
        assertTrue(processor.levels.value.any { it > 0.05f })

        processor.resetLevels()
        assertTrue(processor.levels.value.all { it == 0f })

        processor.queueInput(pcm16Buffer(samples))
        assertTrue(processor.levels.value.any { it > 0.05f })

        processor.flush()
        assertTrue(processor.levels.value.all { it == 0f })
    }

    private fun pcm16Buffer(samples: ShortArray): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) {
            buffer.putShort(sample)
        }
        buffer.flip()
        return buffer
    }
}
