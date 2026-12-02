package com.winlator.xserver

import android.app.Application
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import com.winlator.xserver.XKeyEvents.Received
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], shadows = [InputDeviceManagerButtonReleaseTest.HeadlessDrawable::class])
class SoftKeyboardTextTest {
    private val x = XKeyEvents()

    /** A soft keyboard with no text field to type into sends text that has no key events as one event with the text. */
    @Test
    fun `soft keyboard text without key events is typed`() {
        val keyboard = Keyboard(x.server)
        val text = KeyEvent(SystemClock.uptimeMillis(), "hi п", KeyCharacterMap.VIRTUAL_KEYBOARD, 0)

        assertTrue(keyboard.onVirtualKeyEvent(text))

        val events = x.take()
        val h = XKeycode.KEY_H.id.toInt()
        val i = XKeycode.KEY_I.id.toInt()
        val space = XKeycode.KEY_SPACE.id.toInt()
        val pe = events[6].keycode
        assertEquals(
            listOf(
                Received("KeyPress", h), Received("KeyRelease", h),
                Received("KeyPress", i), Received("KeyRelease", i),
                Received("KeyPress", space), Received("KeyRelease", space),
                Received("MappingNotify", pe), Received("KeyPress", pe), Received("KeyRelease", pe),
            ),
            events,
        )
        assertNotEquals(space, pe)
        assertEquals(listOf(0x0100043f, 0x0100043f), x.keysyms(pe))
    }
}
