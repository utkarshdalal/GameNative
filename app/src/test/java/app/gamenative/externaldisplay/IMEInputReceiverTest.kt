package app.gamenative.externaldisplay

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.inputmethod.EditorInfo
import com.winlator.xserver.InputDeviceManagerButtonReleaseTest
import com.winlator.xserver.XKeyEvents
import com.winlator.xserver.XKeyEvents.Received
import com.winlator.xserver.XKeycode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], shadows = [InputDeviceManagerButtonReleaseTest.HeadlessDrawable::class])
class IMEInputReceiverTest {
    private val x = XKeyEvents()

    /** The connection a soft keyboard gets once the receiver has asked for it. */
    private fun connect() = Robolectric.buildActivity(Activity::class.java).setup().get().let { activity ->
        val receiver = IMEInputReceiver(activity, x.server)
        activity.setContentView(receiver)
        receiver.showKeyboard()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(receiver.hasFocus())
        receiver.onCreateInputConnection(EditorInfo())
    }

    @Test
    fun `committed text reaches the game whatever its script`() {
        val connection = connect()

        connection.commitText("aп😀", 1)

        val events = x.take()
        val a = XKeycode.KEY_A.id.toInt()
        val pe = events[2].keycode
        val grin = events[5].keycode
        assertEquals(
            listOf(
                Received("KeyPress", a), Received("KeyRelease", a),
                Received("MappingNotify", pe), Received("KeyPress", pe), Received("KeyRelease", pe),
                Received("MappingNotify", grin), Received("KeyPress", grin), Received("KeyRelease", grin),
            ),
            events,
        )
        assertEquals(listOf(0x0100043f, 0x0100043f), x.keysyms(pe))
        assertEquals("one character, not its two UTF-16 halves", listOf(0x0101f600, 0x0101f600), x.keysyms(grin))
    }

    @Test
    fun `the keyboard gets a plain text field, not a password field`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val receiver = IMEInputReceiver(activity, x.server)
        activity.setContentView(receiver)
        receiver.showKeyboard()
        shadowOf(Looper.getMainLooper()).idle()
        val attrs = EditorInfo()

        receiver.onCreateInputConnection(attrs)

        assertEquals(EditorInfo.TYPE_CLASS_TEXT and attrs.inputType, EditorInfo.TYPE_CLASS_TEXT)
        assertEquals(0, attrs.inputType and EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
    }

    @Test
    fun `a committed word is typed in order`() {
        val connection = connect()

        connection.commitText("привет", 1)

        val pressed = x.take().filter { it.type == "KeyPress" }.map { x.keysyms(it.keycode)[0] }
        assertEquals("привет".map { 0x01000000 or it.code }, pressed)
    }
}
