package app.gamenative.externaldisplay.gw2

import android.util.Xml
import com.winlator.xserver.XKeycode
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

/** One key press with optional modifiers, as Guild Wars 2 stores it. */
data class Gw2KeyCombo(
    val key: XKeycode,
    val shift: Boolean = false,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
) {
    fun describe(): String = buildString {
        if (ctrl) append("Ctrl+")
        if (shift) append("Shift+")
        if (alt) append("Alt+")
        append(key.name.removePrefix("KEY_").replace('_', ' '))
    }
}

/**
 * Reads a Guild Wars 2 InputBinds XML file (Options > Control Options > Save).
 *
 * Each `<action>` has a primary binding (`device`/`button`/`mod`) and an optional
 * secondary one (`device2`/`button2`/`mod2`). `button` is a Windows virtual-key code
 * and `mod` is a bit mask: 1 = Shift, 2 = Ctrl, 4 = Alt.
 */
object Gw2Keybinds {

    fun parse(input: InputStream): Map<String, Gw2KeyCombo> {
        val result = LinkedHashMap<String, Gw2KeyCombo>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(input, null)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name.equals("action", ignoreCase = true)) {
                val name = parser.getAttributeValue(null, "name")
                if (!name.isNullOrBlank()) {
                    val primary = comboFrom(
                        parser.getAttributeValue(null, "device"),
                        parser.getAttributeValue(null, "button"),
                        parser.getAttributeValue(null, "mod"),
                    )
                    val secondary = comboFrom(
                        parser.getAttributeValue(null, "device2"),
                        parser.getAttributeValue(null, "button2"),
                        parser.getAttributeValue(null, "mod2"),
                    )
                    pickBest(primary, secondary)?.let { result[name.trim()] = it }
                }
            }
            event = parser.next()
        }
        return result
    }

    /**
     * Prefer a binding whose main key is a normal key. A binding like "Ctrl + Shift"
     * (a modifier used as the main key) is unreliable to send, so fall back to the
     * other slot when that happens.
     */
    private fun pickBest(primary: Gw2KeyCombo?, secondary: Gw2KeyCombo?): Gw2KeyCombo? {
        if (primary != null && !isModifierKey(primary.key)) return primary
        if (secondary != null && !isModifierKey(secondary.key)) return secondary
        return primary ?: secondary
    }

    private fun isModifierKey(key: XKeycode): Boolean = key == XKeycode.KEY_SHIFT_L ||
        key == XKeycode.KEY_CTRL_L || key == XKeycode.KEY_ALT_L

    private fun comboFrom(device: String?, button: String?, mod: String?): Gw2KeyCombo? {
        if (device == null || !device.equals("Keyboard", ignoreCase = true)) return null
        val vk = button?.trim()?.toIntOrNull() ?: return null
        val key = vkToXKeycode(vk) ?: return null
        val mask = mod?.trim()?.toIntOrNull() ?: 0
        return Gw2KeyCombo(
            key = key,
            shift = (mask and 1) != 0,
            ctrl = (mask and 2) != 0,
            alt = (mask and 4) != 0,
        )
    }

    /** Windows virtual-key code to the X keycode Wine expects. */
    fun vkToXKeycode(vk: Int): XKeycode? = when (vk) {
        in 0x41..0x5A -> LETTERS[vk - 0x41]
        in 0x30..0x39 -> DIGITS[vk - 0x30]
        in 0x70..0x7B -> FKEYS[vk - 0x70]
        0x08 -> XKeycode.KEY_BKSP
        0x09 -> XKeycode.KEY_TAB
        0x0D -> XKeycode.KEY_ENTER
        0x10 -> XKeycode.KEY_SHIFT_L
        0x11 -> XKeycode.KEY_CTRL_L
        0x12 -> XKeycode.KEY_ALT_L
        0x1B -> XKeycode.KEY_ESC
        0x20 -> XKeycode.KEY_SPACE
        0x25 -> XKeycode.KEY_LEFT
        0x26 -> XKeycode.KEY_UP
        0x27 -> XKeycode.KEY_RIGHT
        0x28 -> XKeycode.KEY_DOWN
        0xBA -> XKeycode.KEY_SEMICOLON
        0xBB -> XKeycode.KEY_EQUAL
        0xBC -> XKeycode.KEY_COMMA
        0xBD -> XKeycode.KEY_MINUS
        0xBE -> XKeycode.KEY_PERIOD
        0xBF -> XKeycode.KEY_SLASH
        0xC0 -> XKeycode.KEY_GRAVE
        0xDB -> XKeycode.KEY_BRACKET_LEFT
        0xDC -> XKeycode.KEY_BACKSLASH
        0xDD -> XKeycode.KEY_BRACKET_RIGHT
        0xDE -> XKeycode.KEY_APOSTROPHE
        else -> null
    }

    private val LETTERS = arrayOf(
        XKeycode.KEY_A, XKeycode.KEY_B, XKeycode.KEY_C, XKeycode.KEY_D, XKeycode.KEY_E,
        XKeycode.KEY_F, XKeycode.KEY_G, XKeycode.KEY_H, XKeycode.KEY_I, XKeycode.KEY_J,
        XKeycode.KEY_K, XKeycode.KEY_L, XKeycode.KEY_M, XKeycode.KEY_N, XKeycode.KEY_O,
        XKeycode.KEY_P, XKeycode.KEY_Q, XKeycode.KEY_R, XKeycode.KEY_S, XKeycode.KEY_T,
        XKeycode.KEY_U, XKeycode.KEY_V, XKeycode.KEY_W, XKeycode.KEY_X, XKeycode.KEY_Y,
        XKeycode.KEY_Z,
    )

    private val DIGITS = arrayOf(
        XKeycode.KEY_0, XKeycode.KEY_1, XKeycode.KEY_2, XKeycode.KEY_3, XKeycode.KEY_4,
        XKeycode.KEY_5, XKeycode.KEY_6, XKeycode.KEY_7, XKeycode.KEY_8, XKeycode.KEY_9,
    )

    private val FKEYS = arrayOf(
        XKeycode.KEY_F1, XKeycode.KEY_F2, XKeycode.KEY_F3, XKeycode.KEY_F4,
        XKeycode.KEY_F5, XKeycode.KEY_F6, XKeycode.KEY_F7, XKeycode.KEY_F8,
        XKeycode.KEY_F9, XKeycode.KEY_F10, XKeycode.KEY_F11, XKeycode.KEY_F12,
    )
}
