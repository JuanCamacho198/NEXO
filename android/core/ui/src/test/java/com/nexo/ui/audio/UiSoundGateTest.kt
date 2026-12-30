package com.nexo.ui.audio

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiSoundGateTest {
    @Test
    fun `plays when enabled, ringer is normal, and no media is active`() {
        var now = 1_000L
        val gate = UiSoundGate(clock = { now })

        assertTrue(
            gate.shouldPlay(
                sound = UiSound.TAP,
                enabled = true,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                isMediaPlaying = false,
            ),
        )
    }

    @Test
    fun `blocks playback when ui sounds preference is disabled`() {
        val gate = UiSoundGate(clock = { 1_000L })

        assertFalse(
            gate.shouldPlay(
                sound = UiSound.FAVORITE,
                enabled = false,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                isMediaPlaying = false,
            ),
        )
    }

    @Test
    fun `blocks playback in silent and vibrate ringer modes`() {
        val gate = UiSoundGate(clock = { 1_000L })

        assertFalse(
            gate.shouldPlay(
                sound = UiSound.BOOKMARK,
                enabled = true,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                isMediaPlaying = false,
            ),
        )
        assertFalse(
            gate.shouldPlay(
                sound = UiSound.BOOKMARK,
                enabled = true,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                isMediaPlaying = false,
            ),
        )
    }

    @Test
    fun `blocks playback while audiobook or read aloud media is active`() {
        val gate = UiSoundGate(clock = { 1_000L })

        assertFalse(
            gate.shouldPlay(
                sound = UiSound.PILL,
                enabled = true,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                isMediaPlaying = true,
            ),
        )
        assertFalse(
            gate.shouldPlay(
                sound = UiSound.MILESTONE,
                enabled = true,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                isMediaPlaying = true,
            ),
        )
    }

    @Test
    fun `enforces per-sound cooldown without blocking different sound kinds`() {
        var now = 10_000L
        val gate = UiSoundGate(clock = { now })

        // First tap passes
        assertTrue(gate.shouldPlay(UiSound.TAP, enabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL, isMediaPlaying = false))

        // Immediate repeat within 60ms cooldown is blocked
        now += 30L
        assertFalse(gate.shouldPlay(UiSound.TAP, enabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL, isMediaPlaying = false))

        // A different sound kind (PILL) is NOT blocked by TAP's cooldown
        assertTrue(gate.shouldPlay(UiSound.PILL, enabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL, isMediaPlaying = false))

        // Once 60ms has elapsed since the accepted TAP, TAP plays again
        now += 30L
        assertTrue(gate.shouldPlay(UiSound.TAP, enabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL, isMediaPlaying = false))
    }

    @Test
    fun `milestone enforces longer 600ms cooldown`() {
        var now = 5_000L
        val gate = UiSoundGate(clock = { now })

        assertTrue(gate.shouldPlay(UiSound.MILESTONE, enabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL, isMediaPlaying = false))
        now += 599L
        assertFalse(gate.shouldPlay(UiSound.MILESTONE, enabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL, isMediaPlaying = false))
        now += 1L
        assertTrue(gate.shouldPlay(UiSound.MILESTONE, enabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL, isMediaPlaying = false))
    }

    @Test
    fun `star playback rates ascend monotonically and clamp out-of-range ratings`() {
        val rates = (1..5).map { UiSoundGate.starPlaybackRate(it) }
        assertEquals(listOf(1.0f, 1.12f, 1.26f, 1.50f, 1.68f), rates)
        assertEquals(1.0f, UiSoundGate.starPlaybackRate(0), 0.0001f)
        assertEquals(1.68f, UiSoundGate.starPlaybackRate(99), 0.0001f)
    }

    @Test
    fun `blocked attempt does not start a cooldown window`() {
        var now = 1_000L
        val gate = UiSoundGate(clock = { now })

        // Blocked because media is playing
        assertFalse(gate.shouldPlay(UiSound.SHEET, enabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL, isMediaPlaying = true))

        // Media stops 10ms later — sheet should play immediately
        now += 10L
        assertTrue(gate.shouldPlay(UiSound.SHEET, enabled = true, ringerMode = AudioManager.RINGER_MODE_NORMAL, isMediaPlaying = false))
    }
}
