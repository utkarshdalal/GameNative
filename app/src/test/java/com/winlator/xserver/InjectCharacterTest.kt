package com.winlator.xserver

import android.app.Application
import com.winlator.xserver.XKeyEvents.Received
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], shadows = [InputDeviceManagerButtonReleaseTest.HeadlessDrawable::class])
class InjectCharacterTest {
    private val x = XKeyEvents()
    private val keymapKeycodes = XKeycode.values().map { it.id.toInt() and 0xff }.toSet()
    private val spareKeycodeCount = (Keyboard.MIN_KEYCODE..Keyboard.MAX_KEYCODE).count { it !in keymapKeycodes }

    /** Types a character and returns the keycode it went out on, checking it was remapped to the keysym and pressed. */
    private fun typeRemapped(codePoint: Int, keysym: Int): Int {
        assertTrue(x.server.injectCharacter(codePoint))
        val events = x.take()
        val keycode = events.first().keycode
        assertEquals(
            listOf(Received("MappingNotify", keycode), Received("KeyPress", keycode), Received("KeyRelease", keycode)),
            events,
        )
        assertFalse("a spare keycode, not a key on the keymap", keycode in keymapKeycodes)
        assertEquals(listOf(keysym, keysym), x.keysyms(keycode))
        return keycode
    }

    @Test
    fun `types a character no key has on a spare keycode remapped to its keysym`() {
        typeRemapped('п'.code, 0x0100043f)
        typeRemapped('中'.code, 0x01004e2d)
        typeRemapped(0x1f600, 0x0101f600)
    }

    @Test
    fun `Latin-1 characters keep their own keysyms`() {
        typeRemapped('é'.code, 0xe9)
        typeRemapped('ß'.code, 0xdf)
    }

    @Test
    fun `a character typed again reuses its keycode without remapping it`() {
        val keycode = typeRemapped('п'.code, 0x0100043f)

        assertTrue(x.server.injectCharacter('п'.code))

        assertEquals(listOf(Received("KeyPress", keycode), Received("KeyRelease", keycode)), x.take())
    }

    /**
     * The client reads a remapped keycode's keysyms when it handles the MappingNotify, which is after the burst when a
     * soft keyboard commits a word: a keycode remapped twice in it would type the second character both times.
     */
    @Test
    fun `different characters get different keycodes until every spare one is in use`() {
        val keycodes = (0 until spareKeycodeCount).map { typeRemapped(0x4e00 + it, 0x01004e00 + it) }

        assertEquals(spareKeycodeCount, keycodes.toSet().size)
        assertTrue("keycodes up to 255 are usable", spareKeycodeCount > 100 && keycodes.any { it > 131 })
    }

    @Test
    fun `once every spare keycode is in use the least recently used one is remapped`() {
        val keycodes = (0 until spareKeycodeCount).map { typeRemapped(0x4e00 + it, 0x01004e00 + it) }
        assertTrue(x.server.injectCharacter(0x4e00))
        x.take()

        val keycode = typeRemapped('п'.code, 0x0100043f)

        assertEquals("the first character was typed again, so the second one's keycode goes", keycodes[1], keycode)
    }

    @Test
    fun `characters on the keymap are typed with their own keys`() {
        val a = XKeycode.KEY_A.id.toInt()
        val shift = XKeycode.KEY_SHIFT_L.id.toInt()

        assertTrue(x.server.injectCharacter('a'.code))
        assertEquals(listOf(Received("KeyPress", a), Received("KeyRelease", a)), x.take())

        assertTrue(x.server.injectCharacter('A'.code))
        assertEquals(
            listOf(Received("KeyPress", shift), Received("KeyPress", a), Received("KeyRelease", a), Received("KeyRelease", shift)),
            x.take(),
        )

        val enter = XKeycode.KEY_ENTER.id.toInt()
        assertTrue(x.server.injectCharacter('\n'.code))
        assertEquals(listOf(Received("KeyPress", enter), Received("KeyRelease", enter)), x.take())
    }

    @Test
    fun `control characters are not typed`() {
        assertFalse(x.server.injectCharacter(0x07))
        assertEquals(emptyList<Received>(), x.take())
    }

    /** In Gamescope mode a key carries a keysym only by its keycode; anything else is committed as text. */
    @Test
    fun `in Gamescope mode a character no key has goes out as text, one on the keymap as its key`() {
        val sink = RecordingSink()
        x.server.setInputEventSink(sink)

        assertTrue(x.server.injectCharacter('п'.code))
        assertEquals(listOf("text п"), sink.calls)

        assertTrue(x.server.injectCharacter('?'.code))
        assertEquals(
            listOf(
                "text п",
                "keyPress KEY_SHIFT_L", "keyPress KEY_SLASH", "keyRelease KEY_SLASH", "keyRelease KEY_SHIFT_L",
            ),
            sink.calls,
        )
        assertEquals(emptyList<Received>(), x.take())
    }

    private class RecordingSink : XServer.InputEventSink {
        val calls = mutableListOf<String>()

        override fun pointerMove(x: Int, y: Int) { calls += "pointerMove" }

        override fun pointerMoveDelta(dx: Int, dy: Int) { calls += "pointerMoveDelta" }

        override fun pointerButton(button: Pointer.Button, pressed: Boolean) { calls += "pointerButton" }

        override fun keyPress(xKeycode: XKeycode, keysym: Int) { calls += "keyPress $xKeycode" }

        override fun keyRelease(xKeycode: XKeycode) { calls += "keyRelease $xKeycode" }

        override fun text(text: String) { calls += "text $text" }
    }
}
