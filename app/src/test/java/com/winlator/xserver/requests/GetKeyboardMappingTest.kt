package com.winlator.xserver.requests

import android.app.Application
import com.winlator.xconnector.XInputStream
import com.winlator.xconnector.XOutputStream
import com.winlator.xconnector.XStreamLock
import com.winlator.xserver.InputDeviceManagerButtonReleaseTest
import com.winlator.xserver.Keyboard
import com.winlator.xserver.ScreenInfo
import com.winlator.xserver.XClient
import com.winlator.xserver.XKeycode
import com.winlator.xserver.XServer
import com.winlator.xserver.errors.BadValue
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], shadows = [InputDeviceManagerButtonReleaseTest.HeadlessDrawable::class])
class GetKeyboardMappingTest {
    private val server = XServer(ScreenInfo(640, 480), false)
    private val output = RecordingOutput()
    private val client = XClient(server, null, output)

    private fun request(firstKeycode: Int, count: Int) =
        KeyboardRequests.getKeyboardMapping(client, RequestInput(firstKeycode, count, 0, 0), output)

    private fun replyKeysym(index: Int) = output.buffer.getInt(32 + 4 * index)

    /** Xlib and Wine read keysyms-per-keycode × count keysyms; a shorter reply leaves them reading past it. */
    @Test
    fun `replies with both keysyms of each keycode asked for`() {
        request(XKeycode.KEY_A.id.toInt(), 2)

        assertEquals(2, output.buffer.get(1).toInt())
        assertEquals("reply length: 2 keycodes × 2 keysyms", 4, output.buffer.getInt(4))
        assertEquals(listOf('a', 'A', 's', 'S').map { it.code }, (0 until 4).map(::replyKeysym))
        assertEquals(32 + 4 * 4, output.buffer.position())
    }

    /** Clients ask for MIN_KEYCODE..MAX_KEYCODE, the range the connection setup reports. */
    @Test
    fun `covers every keycode the server reports`() {
        server.keyboard.setKeysyms(200.toByte(), 0x0100043f, 0x0100041f)

        request(Keyboard.MIN_KEYCODE.toInt(), Keyboard.KEYS_COUNT.toInt())

        assertEquals(Keyboard.KEYS_COUNT * 2, output.buffer.getInt(4))
        assertEquals(0x0100043f, replyKeysym((200 - 8) * 2))
        assertEquals(0x0100041f, replyKeysym((200 - 8) * 2 + 1))
        assertEquals(0, replyKeysym((255 - 8) * 2 + 1))
    }

    @Test(expected = BadValue::class)
    fun `rejects keycodes past the last one`() {
        request(250, 10)
    }

    /** A request body as the request handler leaves it: the bytes after the request header. */
    private class RequestInput(vararg bytes: Int) : XInputStream(0) {
        private val data = ByteBuffer.wrap(ByteArray(bytes.size) { bytes[it].toByte() })

        override fun readByte(): Byte = data.get()

        override fun readUnsignedByte(): Int = data.get().toInt() and 0xff

        override fun skip(length: Int) {
            data.position(data.position() + length)
        }
    }

    private class RecordingOutput : XOutputStream(4096) {
        init {
            setByteOrder(ByteOrder.LITTLE_ENDIAN)
        }

        override fun lock(): XStreamLock = XStreamLock {}
    }
}
