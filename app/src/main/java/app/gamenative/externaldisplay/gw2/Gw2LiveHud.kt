package app.gamenative.externaldisplay.gw2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import timber.log.Timber

/**
 * Copies GW2's HUD (skill bar, health orb, endurance) from the top screen's game surface
 * and, optionally, covers that strip on the top screen with a stone-textured bar.
 *
 * The copy reads the game surface with [PixelCopy], which only sees the game's own pixels,
 * so the cover bar (a normal view drawn above the surface) never ends up in the copy.
 * Nothing reads the game's memory.
 */
class Gw2HudCapture(
    private val sourceProvider: () -> View?,
    private val store: Gw2BindingStore,
    private val onFrame: (Bitmap) -> Unit,
    private val onProblem: (String?) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var requestInFlight = false
    private var buffers = arrayOfNulls<Bitmap>(2)
    private var nextBuffer = 0
    private var emptyFrames = 0
    private var cover: View? = null
    private var coverParent: FrameLayout? = null

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            captureOnce()
            handler.postDelayed(this, FRAME_INTERVAL_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        handler.post(tick)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
        removeCover()
    }

    private fun surfaceView(): SurfaceView? = sourceProvider() as? SurfaceView

    private fun captureOnce() {
        val view = surfaceView()
        if (view == null) {
            onProblem("Waiting for the game screen…")
            removeCover()
            return
        }
        updateCover(view)
        if (requestInFlight) return

        val holder = view.holder
        val surface = holder.surface
        if (surface == null || !surface.isValid) return
        val frame = holder.surfaceFrame
        val surfaceW = if (frame.width() > 0) frame.width() else view.width
        val surfaceH = if (frame.height() > 0) frame.height() else view.height
        if (surfaceW <= 0 || surfaceH <= 0) return

        val area = store.hudArea
        val src = Rect(
            (area.left * surfaceW).toInt().coerceIn(0, surfaceW - 1),
            (area.top * surfaceH).toInt().coerceIn(0, surfaceH - 1),
            (area.right * surfaceW).toInt().coerceIn(1, surfaceW),
            (area.bottom * surfaceH).toInt().coerceIn(1, surfaceH),
        )
        if (src.width() < 8 || src.height() < 8) return

        // Keep the copy small enough to be cheap: at most MAX_COPY_WIDTH pixels wide.
        val scale = minOf(1f, MAX_COPY_WIDTH.toFloat() / src.width())
        val outW = (src.width() * scale).toInt().coerceAtLeast(8)
        val outH = (src.height() * scale).toInt().coerceAtLeast(8)
        var bitmap = buffers[nextBuffer]
        if (bitmap == null || bitmap.width != outW || bitmap.height != outH) {
            bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            buffers[nextBuffer] = bitmap
        }
        val target = bitmap
        requestInFlight = true
        try {
            PixelCopy.request(view, src, target, { result ->
                requestInFlight = false
                if (!running) return@request
                if (result == PixelCopy.SUCCESS && !looksEmpty(target)) {
                    emptyFrames = 0
                    onProblem(null)
                    nextBuffer = 1 - nextBuffer
                    onFrame(target)
                } else {
                    emptyFrames++
                    if (emptyFrames == EMPTY_FRAMES_BEFORE_HINT) {
                        onProblem(
                            "Can't read the game screen. If your container uses the SurfaceFlinger display " +
                                "renderer, switch it to Vulkan or OpenGL.",
                        )
                    }
                }
            }, handler)
        } catch (e: IllegalArgumentException) {
            requestInFlight = false
            Timber.w(e, "GW2 pad: PixelCopy rejected the HUD area")
        }
    }

    /** A copy that is fully transparent or fully black means we are not seeing the game's pixels. */
    private fun looksEmpty(b: Bitmap): Boolean {
        val stepX = maxOf(1, b.width / 8)
        val stepY = maxOf(1, b.height / 4)
        var y = stepY / 2
        while (y < b.height) {
            var x = stepX / 2
            while (x < b.width) {
                val p = b.getPixel(x, y)
                if (Color.alpha(p) > 0 && (Color.red(p) > 6 || Color.green(p) > 6 || Color.blue(p) > 6)) return false
                x += stepX
            }
            y += stepY
        }
        return true
    }

    // ---------- cover bar on the top screen ----------

    private fun updateCover(view: View) {
        if (!store.coverHudOnTop || view.width == 0 || view.height == 0) {
            removeCover()
            return
        }
        // The bar is positioned with FrameLayout margins, so only add it to a FrameLayout parent.
        val parent = view.parent as? FrameLayout ?: return
        val area = store.hudArea
        val left = (area.left * view.width).toInt()
        val top = (area.top * view.height).toInt()
        val width = ((area.right - area.left) * view.width).toInt()
        val height = ((area.bottom - area.top) * view.height).toInt()
        // Extend the bar to the bottom edge so nothing of the HUD peeks out below it.
        val fullHeight = view.height - top

        var bar = cover
        if (bar == null || coverParent !== parent) {
            removeCover()
            bar = CoverBarView(view.context)
            parent.addView(bar, FrameLayout.LayoutParams(width, fullHeight))
            cover = bar
            coverParent = parent
        }
        val lp = bar.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(width, fullHeight)
        val x = view.left + left
        val y = view.top + top
        if (lp.width != width || lp.height != fullHeight || lp.leftMargin != x || lp.topMargin != y) {
            lp.width = width
            lp.height = maxOf(fullHeight, height)
            lp.leftMargin = x
            lp.topMargin = y
            bar.layoutParams = lp
        }
    }

    private fun removeCover() {
        cover?.let { (it.parent as? ViewGroup)?.removeView(it) }
        cover = null
        coverParent = null
    }

    /** Stone-textured bar with a thin gold line, drawn above the game on the top screen. */
    private class CoverBarView(context: Context) : View(context) {
        private val line = Paint().apply { color = Color.argb(150, 201, 154, 62) }
        private val edge = Paint().apply { color = Color.rgb(107, 82, 48) }

        init {
            background = Gw2Texture.drawable(resources)
            isClickable = false
            isFocusable = false
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), 1.5f * resources.displayMetrics.density, edge)
            val cy = height * 0.45f
            canvas.drawRect(width * 0.36f, cy, width * 0.64f, cy + resources.displayMetrics.density, line)
        }
    }

    companion object {
        /** About 25 copies per second. */
        private const val FRAME_INTERVAL_MS = 40L
        private const val MAX_COPY_WIDTH = 1000
        private const val EMPTY_FRAMES_BEFORE_HINT = 75
    }
}

/**
 * Shows the live HUD copy on the bottom screen. The skill bar is tappable: the left part
 * holds weapon skills 1-5, the middle gap is the health orb, the right part holds heal,
 * utilities and elite, matching GW2's layout.
 */
@SuppressLint("ViewConstructor")
class Gw2LiveHudView(
    context: Context,
    private val store: Gw2BindingStore,
    private val onSkillDown: (Gw2PadButton) -> Unit,
    private val onSkillUp: (Gw2PadButton) -> Unit,
) : View(context) {
    private var frame: Bitmap? = null
    private var message: String? = "Starting live HUD…"
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val framePaint = Paint().apply {
        style = Paint.Style.STROKE
        color = Color.rgb(107, 82, 48)
        strokeWidth = 2f * resources.displayMetrics.density
    }
    private val pressPaint = Paint().apply { color = Color.argb(70, 244, 213, 138) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(140, 122, 88)
        textSize = 13f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.SERIF
    }
    private val imageRect = RectF()
    private val pressed = HashMap<Int, Pair<Gw2PadButton, RectF>>()

    private val slots: List<Gw2PadButton> =
        Gw2PadLayouts.weapon + listOf(Gw2PadLayouts.heal) + Gw2PadLayouts.utilities + listOf(Gw2PadLayouts.elite)

    fun showFrame(bitmap: Bitmap) {
        frame = bitmap
        invalidate()
    }

    fun showMessage(text: String?) {
        if (text != message) {
            message = text
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val b = frame
        val w = width.toFloat()
        val h = height.toFloat()
        if (b != null) {
            // Fit the copy inside the view, keeping its shape.
            val scale = minOf(w / b.width, h / b.height)
            val dw = b.width * scale
            val dh = b.height * scale
            imageRect.set((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2)
            canvas.drawBitmap(b, null, imageRect, bitmapPaint)
            canvas.drawRect(imageRect, framePaint)
            pressed.values.forEach { (_, r) -> canvas.drawRect(r, pressPaint) }
        } else {
            imageRect.set(0f, 0f, w, h)
            canvas.drawRect(imageRect, framePaint)
        }
        message?.let { msg ->
            val lines = wrap(msg, (w * 0.9f))
            var y = h / 2 - (lines.size - 1) * textPaint.textSize * 0.6f
            lines.forEach {
                canvas.drawText(it, w / 2, y, textPaint)
                y += textPaint.textSize * 1.25f
            }
        }
    }

    private fun wrap(text: String, maxWidth: Float): List<String> {
        val out = mutableListOf<String>()
        var line = ""
        text.split(" ").forEach { word ->
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (textPaint.measureText(candidate) > maxWidth && line.isNotEmpty()) {
                out += line
                line = word
            } else {
                line = candidate
            }
        }
        if (line.isNotEmpty()) out += line
        return out
    }

    /** Which skill slot a touch at (x, y) lands on, plus the slot's rectangle for highlighting. */
    private fun slotAt(x: Float, y: Float): Pair<Gw2PadButton, RectF>? {
        if (frame == null || !imageRect.contains(x, y)) return null
        val rel = (x - imageRect.left) / imageRect.width()
        val gap = store.hudOrbGap.coerceIn(0f, 0.5f)
        val leftEnd = 0.5f - gap / 2
        val rightStart = 0.5f + gap / 2
        val index = when {
            rel < leftEnd -> ((rel / leftEnd) * 5).toInt().coerceIn(0, 4)
            rel > rightStart -> 5 + (((rel - rightStart) / (1f - rightStart)) * 5).toInt().coerceIn(0, 4)
            else -> return null
        }
        val slotStart = if (index < 5) index * leftEnd / 5 else rightStart + (index - 5) * (1f - rightStart) / 5
        val slotWidth = if (index < 5) leftEnd / 5 else (1f - rightStart) / 5
        val r = RectF(
            imageRect.left + slotStart * imageRect.width(),
            imageRect.top,
            imageRect.left + (slotStart + slotWidth) * imageRect.width(),
            imageRect.bottom,
        )
        return slots[index] to r
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val i = event.actionIndex
        val id = event.getPointerId(i)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val hit = slotAt(event.getX(i), event.getY(i)) ?: return true
                pressed[id] = hit
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onSkillDown(hit.first)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                pressed.remove(id)?.let { onSkillUp(it.first) }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed.values.forEach { onSkillUp(it.first) }
                pressed.clear()
                invalidate()
            }
        }
        return true
    }
}
