package app.gamenative.externaldisplay.gw2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.winlator.xserver.Pointer
import com.winlator.xserver.XKeycode
import com.winlator.xserver.XServer
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.hypot

/** Saved quick phrases and chat options. */
class Gw2ChatPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("gw2_pad", Context.MODE_PRIVATE)

    var phrases: List<String>
        get() {
            val raw = prefs.getString("chat_phrases", null) ?: return DEFAULT_PHRASES
            return try {
                val a = JSONArray(raw)
                List(a.length()) { a.getString(it) }
            } catch (e: Exception) {
                DEFAULT_PHRASES
            }
        }
        set(v) = prefs.edit().putString("chat_phrases", JSONArray(v).toString()).apply()

    /** Chat command for the channel, e.g. "/m". */
    var channel: String
        get() = prefs.getString("chat_channel", "/m") ?: "/m"
        set(v) = prefs.edit().putString("chat_channel", v).apply()

    /** Trackpad cursor speed multiplier, 0.25x to 3x. */
    var mouseSpeed: Float
        get() = prefs.getFloat("mouse_speed", 1f)
        set(v) = prefs.edit().putFloat("mouse_speed", v.coerceIn(0.25f, 3f)).apply()

    var sendRightAway: Boolean
        get() = prefs.getBoolean("chat_send_now", true)
        set(v) = prefs.edit().putBoolean("chat_send_now", v).apply()

    companion object {
        val DEFAULT_PHRASES = listOf("LFG", "Thanks!", "GG", "brb", "omw", "Need help?", "Ty for the res!", "Anyone up for the meta?")
        /** Label to chat command. Whisper needs a name, so it is never sent automatically. */
        val CHANNELS = listOf("Say" to "/s", "Map" to "/m", "Party" to "/p", "Squad" to "/d", "Guild" to "/g", "Whisper" to "/w")
    }
}

/**
 * Types a line into GW2's chat: Enter to open the chat box, waits until GW2 says the text box
 * has focus (so letters never land as skill keys), types the text, then Enter to send.
 */
class Gw2ChatTyper(
    private val xServer: XServer,
    private val mumble: () -> Gw2MumbleState?,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var busy = false

    /**
     * [cursorAt]: after typing (and not sending), move the text cursor to this column, e.g. to
     * leave room for a whisper name.
     */
    fun post(text: String, send: Boolean, cursorAt: Int? = null, onStatus: (String) -> Unit) {
        if (busy) {
            onStatus("Still typing the last phrase…")
            return
        }
        busy = true
        val already = mumble()?.let { it.uiState and UI_TEXTBOX_FOCUS != 0 } ?: false
        if (!already) tapKey(XKeycode.KEY_ENTER)
        val start = SystemClock.uptimeMillis()
        val waitForBox = object : Runnable {
            override fun run() {
                val state = mumble()
                val focused = state != null && state.uiState and UI_TEXTBOX_FOCUS != 0
                val elapsed = SystemClock.uptimeMillis() - start
                when {
                    focused || (state == null && elapsed >= NO_DATA_WAIT_MS) -> typeAll(text, send, cursorAt, onStatus)
                    elapsed > FOCUS_TIMEOUT_MS -> {
                        busy = false
                        onStatus("Chat didn't open, so nothing was typed. Is Enter bound to chat in GW2?")
                    }
                    else -> handler.postDelayed(this, 30)
                }
            }
        }
        handler.postDelayed(waitForBox, 60)
    }

    private fun typeAll(text: String, send: Boolean, cursorAt: Int?, onStatus: (String) -> Unit) {
        var delay = 0L
        for (ch in text) {
            val (key, shift) = keyFor(ch) ?: continue
            handler.postDelayed({
                if (shift) xServer.injectKeyPress(XKeycode.KEY_SHIFT_L)
                xServer.injectKeyPress(key)
            }, delay)
            handler.postDelayed({
                xServer.injectKeyRelease(key)
                if (shift) xServer.injectKeyRelease(XKeycode.KEY_SHIFT_L)
            }, delay + KEY_DOWN_MS)
            delay += KEY_DOWN_MS + KEY_GAP_MS
        }
        if (!send && cursorAt != null) {
            handler.postDelayed({ tapKey(XKeycode.KEY_HOME) }, delay + 20)
            delay += 80
            repeat(cursorAt) {
                handler.postDelayed({ tapKey(XKeycode.KEY_RIGHT) }, delay + 20)
                delay += 60
            }
        }
        handler.postDelayed({
            if (send) tapKey(XKeycode.KEY_ENTER)
            busy = false
            onStatus(
                when {
                    send -> "Sent: $text"
                    cursorAt != null -> "Type the name, then tap Enter on the keyboard to send"
                    else -> "Typed into chat: $text  ·  tap Enter on the keyboard to send"
                },
            )
        }, delay + 60)
    }

    private fun tapKey(key: XKeycode) {
        xServer.injectKeyPress(key)
        handler.postDelayed({ xServer.injectKeyRelease(key) }, 40)
    }

    companion object {
        /** MumbleLink uiState bit: a text box (like chat) has keyboard focus. */
        const val UI_TEXTBOX_FOCUS = 0x20
        private const val FOCUS_TIMEOUT_MS = 900L
        private const val NO_DATA_WAIT_MS = 300L
        private const val KEY_DOWN_MS = 18L
        private const val KEY_GAP_MS = 12L

        private val SHIFTED = mapOf(
            '!' to XKeycode.KEY_1, '@' to XKeycode.KEY_2, '#' to XKeycode.KEY_3, '$' to XKeycode.KEY_4, '%' to XKeycode.KEY_5,
            '^' to XKeycode.KEY_6, '&' to XKeycode.KEY_7, '*' to XKeycode.KEY_8, '(' to XKeycode.KEY_9, ')' to XKeycode.KEY_0,
            '_' to XKeycode.KEY_MINUS, '+' to XKeycode.KEY_EQUAL, '{' to XKeycode.KEY_BRACKET_LEFT, '}' to XKeycode.KEY_BRACKET_RIGHT,
            ':' to XKeycode.KEY_SEMICOLON, '"' to XKeycode.KEY_APOSTROPHE, '<' to XKeycode.KEY_COMMA, '>' to XKeycode.KEY_PERIOD,
            '?' to XKeycode.KEY_SLASH, '~' to XKeycode.KEY_GRAVE, '|' to XKeycode.KEY_BACKSLASH,
        )
        private val PLAIN = mapOf(
            ' ' to XKeycode.KEY_SPACE, '-' to XKeycode.KEY_MINUS, '=' to XKeycode.KEY_EQUAL, '[' to XKeycode.KEY_BRACKET_LEFT,
            ']' to XKeycode.KEY_BRACKET_RIGHT, ';' to XKeycode.KEY_SEMICOLON, '\'' to XKeycode.KEY_APOSTROPHE, ',' to XKeycode.KEY_COMMA,
            '.' to XKeycode.KEY_PERIOD, '/' to XKeycode.KEY_SLASH, '`' to XKeycode.KEY_GRAVE, '\\' to XKeycode.KEY_BACKSLASH,
        )

        /** US-layout key (and whether Shift is needed) for a character, or null if it can't be typed. */
        fun keyFor(ch: Char): Pair<XKeycode, Boolean>? {
            if (ch in 'a'..'z') return XKeycode.valueOf("KEY_" + ch.uppercaseChar()) to false
            if (ch in 'A'..'Z') return XKeycode.valueOf("KEY_$ch") to true
            if (ch in '0'..'9') return XKeycode.valueOf("KEY_$ch") to false
            PLAIN[ch]?.let { return it to false }
            SHIFTED[ch]?.let { return it to true }
            return null
        }
    }
}

/**
 * A drawn mouse: left and right buttons (held as long as your finger is down, so you can drag
 * items) and a two-part wheel for scrolling up and down.
 */
@SuppressLint("ViewConstructor")
class Gw2MouseView(context: Context, private val xServer: XServer, private val onAction: (String) -> Unit) : View(context) {
    private val d = resources.displayMetrics.density
    private val body = Path()
    private val left = Path()
    private val right = Path()
    private val wheelUp = RectF()
    private val wheelDown = RectF()
    private var pressed: String? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        color = Color.rgb(244, 213, 138)
    }
    private var heldButton: Pointer.Button? = null
    private val bounds = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Keep a mouse shape (about 0.72 wide per 1 tall) and make it as big as the space allows.
        val h = minOf(height.toFloat() - 4 * d, (width.toFloat() - 4 * d) / 0.72f)
        val w = h * 0.72f
        val l = (width - w) / 2
        val t = (height - h) / 2
        bounds.set(l, t, l + w, t + h)
        val split = t + h * 0.42f
        val cx = l + w / 2
        left.reset()
        left.moveTo(cx - d, t)
        left.cubicTo(l + w * 0.15f, t, l, t + h * 0.15f, l, t + h * 0.33f)
        left.lineTo(l, split)
        left.lineTo(cx - d, split)
        left.close()
        right.reset()
        right.moveTo(cx + d, t)
        right.cubicTo(l + w * 0.85f, t, l + w, t + h * 0.15f, l + w, t + h * 0.33f)
        right.lineTo(l + w, split)
        right.lineTo(cx + d, split)
        right.close()
        body.reset()
        body.moveTo(l, split + 2 * d)
        body.lineTo(l + w, split + 2 * d)
        body.lineTo(l + w, t + h * 0.68f)
        body.cubicTo(l + w, t + h * 0.9f, l + w * 0.78f, t + h, cx, t + h)
        body.cubicTo(l + w * 0.22f, t + h, l, t + h * 0.9f, l, t + h * 0.68f)
        body.close()
        val ww = w * 0.13f
        wheelUp.set(cx - ww, t + h * 0.08f, cx + ww, t + h * 0.21f)
        wheelDown.set(cx - ww, t + h * 0.23f, cx + ww, t + h * 0.36f)

        fun part(p: Path, on: Boolean, stroke: Int) {
            fill.color = if (on) Color.rgb(74, 58, 30) else Color.rgb(28, 25, 18)
            canvas.drawPath(p, fill)
            line.color = stroke
            line.strokeWidth = 2 * d
            canvas.drawPath(p, line)
        }
        part(left, pressed == "left", Color.rgb(201, 154, 62))
        part(right, pressed == "right", Color.rgb(201, 154, 62))
        part(body, false, Color.rgb(107, 82, 48))
        for ((r, key) in listOf(wheelUp to "up", wheelDown to "down")) {
            fill.color = if (pressed == key) Color.rgb(244, 213, 138) else Color.rgb(74, 58, 30)
            canvas.drawRoundRect(r, 3 * d, 3 * d, fill)
            line.color = Color.rgb(244, 213, 138)
            line.strokeWidth = d
            canvas.drawRoundRect(r, 3 * d, 3 * d, line)
        }
        text.textSize = (h * 0.07f).coerceIn(13 * d, 22 * d)
        canvas.drawText("L", l + w * 0.24f, t + h * 0.3f, text)
        canvas.drawText("R", l + w * 0.76f, t + h * 0.3f, text)
        text.textSize = (h * 0.04f).coerceIn(9.5f * d, 14 * d)
        text.color = Color.rgb(140, 122, 88)
        canvas.drawText("scroll", cx, t + h * 0.62f, text)
        text.color = Color.rgb(244, 213, 138)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x
                val y = event.y
                val cx = bounds.centerX()
                val split = bounds.top + bounds.height() * 0.42f
                when {
                    wheelUp.contains(x, y) -> scroll(Pointer.Button.BUTTON_SCROLL_UP, "up", "Scroll up")
                    wheelDown.contains(x, y) -> scroll(Pointer.Button.BUTTON_SCROLL_DOWN, "down", "Scroll down")
                    y <= split + 4 * d -> {
                        val isLeft = x < cx
                        val b = if (isLeft) Pointer.Button.BUTTON_LEFT else Pointer.Button.BUTTON_RIGHT
                        xServer.injectPointerButtonPress(b)
                        heldButton = b
                        pressed = if (isLeft) "left" else "right"
                        onAction(if (isLeft) "Left click" else "Right click")
                    }
                    else -> return true
                }
                performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                heldButton?.let { xServer.injectPointerButtonRelease(it) }
                heldButton = null
                pressed = null
                invalidate()
            }
        }
        return true
    }

    private fun scroll(b: Pointer.Button, key: String, label: String) {
        xServer.injectPointerButtonPress(b)
        xServer.injectPointerButtonRelease(b)
        pressed = key
        onAction(label)
    }

    override fun onDetachedFromWindow() {
        heldButton?.let { xServer.injectPointerButtonRelease(it) }
        heldButton = null
        super.onDetachedFromWindow()
    }
}

/** A small trackpad: drag to move GW2's cursor, quick tap to left-click. */
@SuppressLint("ViewConstructor")
class Gw2TrackpadView(
    context: Context,
    private val xServer: XServer,
    private val speed: () -> Float,
    private val onAction: (String) -> Unit,
) : View(context) {
    private val d = resources.displayMetrics.density
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var carryX = 0f
    private var carryY = 0f
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(95, 94, 90)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.SERIF
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        hint.textSize = 11.5f * d
        canvas.drawText("Trackpad: drag to move the cursor, tap to click", width / 2f, height / 2f + hint.textSize / 3, hint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y; downX = event.x; downY = event.y
                downAt = SystemClock.uptimeMillis()
                carryX = 0f; carryY = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                // Faster swipes move further, like a laptop trackpad.
                val dx = event.x - lastX
                val dy = event.y - lastY
                val speed = hypot(dx, dy) / d
                val gain = (1.4f + speed * 0.12f).coerceAtMost(4f) * this.speed()
                carryX += dx * gain
                carryY += dy * gain
                val mx = carryX.toInt()
                val my = carryY.toInt()
                if (mx != 0 || my != 0) {
                    xServer.injectPointerMoveDelta(mx, my)
                    carryX -= mx
                    carryY -= my
                }
                lastX = event.x; lastY = event.y
            }
            MotionEvent.ACTION_UP -> {
                val moved = abs(event.x - downX) + abs(event.y - downY)
                if (SystemClock.uptimeMillis() - downAt < 200 && moved < 10 * d) {
                    xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT)
                    xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT)
                    onAction("Left click")
                }
            }
        }
        return true
    }
}
