package com.winlator.xserver

import com.winlator.xconnector.XOutputStream
import com.winlator.xconnector.XStreamLock
import com.winlator.xserver.events.Event
import java.nio.ByteOrder

/**
 * An X server with one focused window under the pointer and a client listening for its key events, which records the
 * events the client is sent.
 */
class XKeyEvents {
    val server = XServer(ScreenInfo(640, 480), false)
    private val output = RecordingOutput()

    init {
        val client = XClient(server, null, output)
        val window = server.windowManager.createWindow(
            42, server.windowManager.rootWindow, 0, 0, 200, 200,
            WindowAttributes.WindowClass.INPUT_ONLY, null, 0, client,
        )
        client.setEventListenerForWindow(window, Bitmask((Event.KEY_PRESS or Event.KEY_RELEASE).toLong()))
        server.windowManager.mapWindow(window)
        server.windowManager.setFocus(window, WindowManager.FocusRevertTo.NONE)
        server.pointer.setPosition(10, 10)
    }

    /** An event as the client gets it: MappingNotify carries the first remapped keycode, key events their keycode. */
    data class Received(val type: String, val keycode: Int)

    /** The events sent since the last call. */
    fun take(): List<Received> {
        val buffer = output.buffer
        val events = (0 until buffer.position() / 32).map { i ->
            val code = buffer.get(i * 32).toInt()
            when (code) {
                MAPPING_NOTIFY -> Received("MappingNotify", buffer.get(i * 32 + 5).toInt() and 0xff)
                KEY_PRESS -> Received("KeyPress", buffer.get(i * 32 + 1).toInt() and 0xff)
                KEY_RELEASE -> Received("KeyRelease", buffer.get(i * 32 + 1).toInt() and 0xff)
                else -> Received("event $code", buffer.get(i * 32 + 1).toInt() and 0xff)
            }
        }
        buffer.clear()
        return events
    }

    /** Both keysyms the keymap holds for a keycode. */
    fun keysyms(keycode: Int): List<Int> {
        val index = (keycode - Keyboard.MIN_KEYCODE) * Keyboard.KEYSYMS_PER_KEYCODE
        return listOf(server.keyboard.keysyms[index], server.keyboard.keysyms[index + 1])
    }

    private class RecordingOutput : XOutputStream(64 * 1024) {
        init {
            setByteOrder(ByteOrder.LITTLE_ENDIAN)
        }

        override fun lock(): XStreamLock = XStreamLock {}
    }

    private companion object {
        const val KEY_PRESS = 2
        const val KEY_RELEASE = 3
        const val MAPPING_NOTIFY = 34
    }
}
