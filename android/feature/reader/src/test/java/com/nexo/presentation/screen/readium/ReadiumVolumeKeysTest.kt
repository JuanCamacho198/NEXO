package com.nexo.presentation.screen.readium

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadiumVolumeKeysTest {
    private val down = KeyEvent.KEYCODE_VOLUME_DOWN
    private val up = KeyEvent.KEYCODE_VOLUME_UP

    @Test
    fun `pages mode turns pages`() {
        assertEquals(VolumeKeyAction.NEXT_PAGE, action(keyCode = down))
        assertEquals(VolumeKeyAction.PREVIOUS_PAGE, action(keyCode = up))
    }

    @Test
    fun `scroll mode scrolls one screen`() {
        assertEquals(VolumeKeyAction.SCROLL_DOWN, action(paginated = false, keyCode = down))
        assertEquals(VolumeKeyAction.SCROLL_UP, action(paginated = false, keyCode = up))
    }

    @Test
    fun `option off leaves the volume keys alone`() {
        assertEquals(VolumeKeyAction.NONE, action(enabled = false, keyCode = down))
        assertEquals(VolumeKeyAction.NONE, action(enabled = false, paginated = false, keyCode = up))
    }

    @Test
    fun `outside the reader the volume keys behave normally`() {
        assertEquals(VolumeKeyAction.NONE, action(inForeground = false, keyCode = down))
        assertEquals(VolumeKeyAction.NONE, action(inForeground = false, keyCode = up))
    }

    @Test
    fun `other keys are never taken`() {
        assertEquals(VolumeKeyAction.NONE, action(keyCode = KeyEvent.KEYCODE_VOLUME_MUTE))
        assertEquals(VolumeKeyAction.NONE, action(keyCode = KeyEvent.KEYCODE_BACK))
        assertEquals(VolumeKeyAction.NONE, action(keyCode = KeyEvent.KEYCODE_DPAD_RIGHT))
    }

    private fun action(
        enabled: Boolean = true,
        inForeground: Boolean = true,
        paginated: Boolean = true,
        keyCode: Int,
    ) = volumeKeyAction(enabled, inForeground, paginated, keyCode)
}
