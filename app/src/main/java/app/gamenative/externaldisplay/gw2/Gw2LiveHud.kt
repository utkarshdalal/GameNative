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
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import timber.log.Timber

/**
 * One copy of the top screen's bars: [bitmap] covers both areas; [skillBar] and [profBar]
 * say where each area sits inside it, in bitmap pixels.
 */
class Gw2HudFrame(val bitmap: Bitmap, val skillBar: Rect, val profBar: Rect)

/**
 * Copies GW2's skill bar from the top screen's game surface so each skill button on the
 * pad can show its slot live: the game's own icon, cooldown sweep and seconds counter.
 *
 * Uses [PixelCopy] on the game surface: it reads only what's already on screen, never the
 * game's memory, and changes nothing on the top screen.
 */
class Gw2HudCapture(
    private val sourceProvider: () -> View?,
    private val store: Gw2BindingStore,
    private val onFrame: (Gw2HudFrame) -> Unit,
    private val onProblem: (String?) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var requestInFlight = false
    private val buffers = arrayOfNulls<Bitmap>(2)
    private var nextBuffer = 0
    private var emptyFrames = 0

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
    }

    private fun captureOnce() {
        val view = sourceProvider() as? SurfaceView
        if (view == null) {
            onProblem("Waiting for the game screen…")
            return
        }
        if (requestInFlight) return
        val holder = view.holder
        val surface = holder.surface
        if (surface == null || !surface.isValid) return
        val frame = holder.surfaceFrame
        val surfaceW = if (frame.width() > 0) frame.width() else view.width
        val surfaceH = if (frame.height() > 0) frame.height() else view.height
        if (surfaceW <= 0 || surfaceH <= 0) return

        fun toPixels(a: Gw2BindingStore.HudArea) = Rect(
            (a.left * surfaceW).toInt().coerceIn(0, surfaceW - 1),
            (a.top * surfaceH).toInt().coerceIn(0, surfaceH - 1),
            (a.right * surfaceW).toInt().coerceIn(1, surfaceW),
            (a.bottom * surfaceH).toInt().coerceIn(1, surfaceH),
        )
        // One copy covering both the skill bar and the profession bar above it.
        val skillPx = toPixels(store.hudArea)
        val profPx = toPixels(store.profArea)
        val src = Rect(skillPx).apply { union(profPx) }
        if (src.width() < 8 || src.height() < 8) return

        // Keep the copy small: at most MAX_COPY_WIDTH pixels wide.
        val scale = minOf(1f, MAX_COPY_WIDTH.toFloat() / src.width())
        val outW = (src.width() * scale).toInt().coerceAtLeast(8)
        val outH = (src.height() * scale).toInt().coerceAtLeast(8)
        var bitmap = buffers[nextBuffer]
        if (bitmap == null || bitmap.width != outW || bitmap.height != outH) {
            bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            buffers[nextBuffer] = bitmap
        }
        val target = bitmap
        fun inCopy(r: Rect) = Rect(
            ((r.left - src.left) * scale).toInt(),
            ((r.top - src.top) * scale).toInt(),
            ((r.right - src.left) * scale).toInt(),
            ((r.bottom - src.top) * scale).toInt(),
        )
        val frameInfo = Gw2HudFrame(target, inCopy(skillPx), inCopy(profPx))
        requestInFlight = true
        try {
            PixelCopy.request(view, src, target, { result ->
                requestInFlight = false
                if (!running) return@request
                if (result == PixelCopy.SUCCESS && !looksEmpty(target)) {
                    emptyFrames = 0
                    onProblem(null)
                    nextBuffer = 1 - nextBuffer
                    onFrame(frameInfo)
                } else {
                    emptyFrames++
                    if (emptyFrames == EMPTY_FRAMES_BEFORE_HINT) {
                        onProblem("Can't read the game screen. Use the Vulkan or OpenGL display renderer.")
                    }
                }
            }, handler)
        } catch (e: IllegalArgumentException) {
            requestInFlight = false
            Timber.w(e, "GW2 pad: PixelCopy rejected the skill bar area")
        }
    }

    /** A fully transparent or black copy means we are not seeing the game's pixels. */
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

    companion object {
        /** About 20 copies per second: smooth enough for cooldown counters. */
        private const val FRAME_INTERVAL_MS = 50L
        private const val MAX_COPY_WIDTH = 1000
        private const val EMPTY_FRAMES_BEFORE_HINT = 60

        /**
         * Where skill slot [index] (0-4 weapon, 5 heal, 6-8 utility, 9 elite) sits inside a copy
         * of the skill bar area: weapon skills fill the part left of the health orb, the rest
         * fill the part right of it. Slots are square, aligned to the bottom of the area.
         */
        /**
         * Where pad slot [slot] (0-9 skill bar, 10-14 F1-F5) sits in [frame], or false if that
         * slot isn't on the bar (for example F4 when the profession only has three F skills).
         */
        fun slotInFrame(slot: Int, frame: Gw2HudFrame, orbGap: Float, profCount: Int, out: Rect): Boolean {
            if (slot in 0..9) {
                val bar = frame.skillBar
                slotRect(slot, bar.width(), bar.height(), orbGap, out)
                out.offset(bar.left, bar.top)
                return out.width() > 0 && out.height() > 0
            }
            val f = slot - 10
            if (f < 0 || f >= profCount) return false
            val bar = frame.profBar
            val slotW = bar.width().toFloat() / profCount
            val side = minOf(slotW, bar.height().toFloat())
            val x0 = bar.left + f * slotW + (slotW - side) / 2
            val y0 = bar.top + (bar.height() - side) / 2
            out.set(x0.toInt(), y0.toInt(), (x0 + side).toInt(), (y0 + side).toInt())
            return out.width() > 0 && out.height() > 0
        }

        fun slotRect(index: Int, frameW: Int, frameH: Int, orbGap: Float, out: Rect) {
            val gap = orbGap.coerceIn(0f, 0.5f)
            val leftEnd = 0.5f - gap / 2
            val rightStart = 0.5f + gap / 2
            val start: Float
            val width: Float
            if (index < 5) {
                width = leftEnd / 5
                start = index * width
            } else {
                width = (1f - rightStart) / 5
                start = rightStart + (index - 5) * width
            }
            val slotW = width * frameW
            val side = minOf(slotW, frameH.toFloat())
            val x0 = start * frameW + (slotW - side) / 2
            out.set(x0.toInt(), (frameH - side).toInt(), (x0 + side).toInt(), frameH)
        }
    }
}

/** Calibration preview: the copied skill bar area with each slot's box drawn on top. */
@SuppressLint("ViewConstructor")
class Gw2SkillBarPreview(
    context: Context,
    private val store: Gw2BindingStore,
    private val profCount: () -> Int,
) : View(context) {
    private var frame: Gw2HudFrame? = null
    private var message: String? = "Waiting for the game screen…"
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val framePaint = Paint().apply {
        style = Paint.Style.STROKE
        color = Color.rgb(107, 82, 48)
        strokeWidth = 2f * resources.displayMetrics.density
    }
    private val slotPaint = Paint().apply {
        style = Paint.Style.STROKE
        color = Color.rgb(133, 183, 235)
        strokeWidth = 1.5f * resources.displayMetrics.density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(140, 122, 88)
        textSize = 13f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.SERIF
    }
    private val imageRect = RectF()
    private val slot = Rect()
    private val slotOnScreen = RectF()

    fun showFrame(f: Gw2HudFrame) {
        frame = f
        message = null
        invalidate()
    }

    fun showMessage(text: String?) {
        message = text
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val f = frame
        if (f != null) {
            val b = f.bitmap
            val scale = minOf(w / b.width, h / b.height)
            val dw = b.width * scale
            val dh = b.height * scale
            imageRect.set((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2)
            canvas.drawBitmap(b, null, imageRect, bitmapPaint)
            for (i in 0 until 15) {
                if (!Gw2HudCapture.slotInFrame(i, f, store.hudOrbGap, profCount(), slot)) continue
                slotOnScreen.set(
                    imageRect.left + slot.left * scale,
                    imageRect.top + slot.top * scale,
                    imageRect.left + slot.right * scale,
                    imageRect.top + slot.bottom * scale,
                )
                canvas.drawRect(slotOnScreen, slotPaint)
            }
        } else {
            imageRect.set(0f, 0f, w, h)
        }
        canvas.drawRect(imageRect, framePaint)
        message?.let { canvas.drawText(it, w / 2, h / 2, textPaint) }
    }
}
