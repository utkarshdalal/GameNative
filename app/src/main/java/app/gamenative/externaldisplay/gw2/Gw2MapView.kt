package app.gamenative.externaldisplay.gw2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Live GW2 map: official map tiles, points of interest and the player's position from
 * MumbleLink. Follows the player until dragged; [recenter] goes back to following.
 *
 * To stay smooth, tiles and points are painted into an off-screen buffer that's larger than
 * the view. Each frame only moves (and while zooming, scales) that buffer and draws the
 * player arrow; the buffer is repainted only when the view moves past its edge, the zoom
 * changes a lot, or new tiles arrive.
 */
@SuppressLint("ViewConstructor")
class Gw2MapView(context: Context, private val data: Gw2MapData) : View(context) {

    private var mumble: Gw2MumbleState? = null

    /** Continent coordinates at the middle of the view. */
    private var centerX = 0f
    private var centerY = 0f
    /** Continent units per screen pixel. Smaller = zoomed in. */
    private var unitsPerPx = 4f
    private var following = true
    private var initialisedFor = -1

    // Player position, smoothed between MumbleLink updates.
    private var fromX = 0f
    private var fromY = 0f
    private var toX = 0f
    private var toY = 0f
    private var moveStart = 0L
    private var hasPosition = false

    // Off-screen buffer.
    private var buffer: Bitmap? = null
    private var bufferCanvas: Canvas? = null
    private var bufferCenterX = 0f
    private var bufferCenterY = 0f
    private var bufferUnits = 1f
    private var bufferMapId = -1
    private var bufferDirty = true
    private var lastRepaint = 0L

    private val density = resources.displayMetrics.density
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bufferPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val parchment = Color.rgb(205, 185, 140)
    private val parchmentPaint = Paint().apply { color = parchment }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(244, 213, 138)
        textSize = 14f * resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(90, 68, 36)
        textSize = 14f * resources.displayMetrics.scaledDensity
        typeface = Typeface.SERIF
        textAlign = Paint.Align.CENTER
    }
    private val labelBg = Paint().apply { color = Color.argb(200, 20, 17, 13) }
    private val waypointFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(61, 111, 143) }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.rgb(239, 228, 200)
    }
    private val heartFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(239, 159, 39) }
    private val vistaFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(127, 119, 221) }
    private val heroFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(29, 158, 117) }
    private val landmarkFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 68, 36) }
    private val playerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(192, 57, 43) }
    private val playerGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 244, 213, 138) }
    private val playerEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.rgb(58, 26, 18)
    }
    private val tmpRect = RectF()
    private var showDebug = false
    private var lastTapUp = 0L
    private val debugPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(232, 220, 192)
        textSize = 11f * resources.displayMetrics.scaledDensity
        typeface = Typeface.MONOSPACE
    }
    private val path = Path()

    init {
        // New tiles arrived: repaint the buffer (throttled in drawBuffered).
        data.onChanged = {
            bufferDirty = true
            invalidate()
        }
    }

    fun update(state: Gw2MumbleState?) {
        val previous = mumble
        mumble = state
        if (state != null) {
            val (x, y) = Gw2MapData.continentPosition(state, data.mapInfo(state.mapId))
            if (!hasPosition || previous?.mapId != state.mapId) {
                fromX = x
                fromY = y
                hasPosition = true
            } else {
                fromX = currentPlayerX()
                fromY = currentPlayerY()
            }
            toX = x
            toY = y
            moveStart = SystemClock.uptimeMillis()
        }
        invalidate()
    }

    fun zoomBy(factor: Float) {
        unitsPerPx = (unitsPerPx * factor).coerceIn(MIN_UNITS_PER_PX, MAX_UNITS_PER_PX)
        bufferDirty = true
        invalidate()
    }

    fun recenter() {
        following = true
        invalidate()
    }

    private fun progress(): Float = ((SystemClock.uptimeMillis() - moveStart) / GLIDE_MS.toFloat()).coerceIn(0f, 1f)
    private fun currentPlayerX(): Float = fromX + (toX - fromX) * progress()
    private fun currentPlayerY(): Float = fromY + (toY - fromY) * progress()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(parchment)

        val state = mumble
        if (state == null || !hasPosition) {
            canvas.drawText("Map appears once you're in the game world", w / 2, h / 2, hintPaint)
            return
        }
        val map = data.mapInfo(state.mapId)
        if (map == null) {
            canvas.drawText("Loading map…", w / 2, h / 2, hintPaint)
            return
        }
        if (initialisedFor != map.id) {
            // First time on this map: zoom so roughly the whole map's width fits.
            initialisedFor = map.id
            unitsPerPx = ((map.rect[2] - map.rect[0]) / (w * 1.6f)).coerceIn(MIN_UNITS_PER_PX, MAX_UNITS_PER_PX)
            bufferDirty = true
        }

        val px = currentPlayerX()
        val py = currentPlayerY()
        if (following) {
            centerX = px
            centerY = py
        }

        drawBuffered(canvas, map, w, h)
        drawPlayer(canvas, toScreenX(px, w), toScreenY(py, h), state)

        // Map name, top-left.
        val pad = 6 * density
        val tw = textPaint.measureText(map.name)
        canvas.drawRect(pad, pad, pad * 3 + tw, pad * 2 + textPaint.textSize * 1.3f, labelBg)
        canvas.drawText(map.name, pad * 2, pad + textPaint.textSize * 1.15f, textPaint)

        if (showDebug) {
            val lines = listOf(
                "map ${state.mapId}  zoom ${"%.2f".format(unitsPerPx)} u/px",
                "avatar m ${"%.1f".format(state.avatarX)}, ${"%.1f".format(state.avatarZ)}",
                "context ${"%.0f".format(state.playerX)}, ${"%.0f".format(state.playerY)}",
                "shown ${"%.0f".format(px)}, ${"%.0f".format(py)}" + if (map.mapRect != null) " (from avatar)" else " (from context)",
                "map rect ${map.rect.joinToString { "%.0f".format(it) }}",
            )
            var y = h - pad - lines.size * textPaint.textSize * 1.2f
            canvas.drawRect(0f, y - textPaint.textSize, w, h, labelBg)
            lines.forEach {
                canvas.drawText(it, pad, y, debugPaint)
                y += textPaint.textSize * 1.2f
            }
        }

        // Keep animating only while the arrow is still gliding.
        if (progress() < 1f) postInvalidateOnAnimation()
    }

    private fun toScreenX(x: Float, w: Float) = (x - centerX) / unitsPerPx + w / 2
    private fun toScreenY(y: Float, h: Float) = (y - centerY) / unitsPerPx + h / 2

    private fun drawBuffered(canvas: Canvas, map: Gw2MapInfo, w: Float, h: Float) {
        val bw = (w * BUFFER_SCALE).toInt().coerceAtLeast(1)
        val bh = (h * BUFFER_SCALE).toInt().coerceAtLeast(1)
        var buf = buffer
        if (buf == null || buf.width != bw || buf.height != bh) {
            buf = Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565)
            buffer = buf
            bufferCanvas = Canvas(buf)
            bufferDirty = true
        }
        val ratio = bufferUnits / unitsPerPx
        val dx = abs(centerX - bufferCenterX) / unitsPerPx
        val dy = abs(centerY - bufferCenterY) / unitsPerPx
        val marginX = (bw - w) / 2 * 0.8f
        val marginY = (bh - h) / 2 * 0.8f
        val now = SystemClock.uptimeMillis()
        val mustRepaint = bufferMapId != map.id || ratio < 0.75f || ratio > 1.33f || dx > marginX || dy > marginY
        if (mustRepaint || (bufferDirty && now - lastRepaint > REPAINT_THROTTLE_MS)) {
            repaintBuffer(map, bw, bh)
            lastRepaint = now
        } else if (bufferDirty) {
            postInvalidateDelayed(REPAINT_THROTTLE_MS)
        }
        // Place the buffer: its centre is bufferCenter, its scale bufferUnits.
        val scale = bufferUnits / unitsPerPx
        val left = (bufferCenterX - centerX) / unitsPerPx + w / 2 - bw * scale / 2
        val top = (bufferCenterY - centerY) / unitsPerPx + h / 2 - bh * scale / 2
        tmpRect.set(left, top, left + bw * scale, top + bh * scale)
        canvas.drawBitmap(buf, null as Rect?, tmpRect, bufferPaint)
    }

    private fun repaintBuffer(map: Gw2MapInfo, bw: Int, bh: Int) {
        val c = bufferCanvas ?: return
        bufferCenterX = centerX
        bufferCenterY = centerY
        bufferUnits = unitsPerPx
        bufferMapId = map.id
        bufferDirty = false
        c.drawRect(0f, 0f, bw.toFloat(), bh.toFloat(), parchmentPaint)

        fun bx(x: Float) = (x - bufferCenterX) / bufferUnits + bw / 2f
        fun by(y: Float) = (y - bufferCenterY) / bufferUnits + bh / 2f

        // Pick the tile zoom whose pixels best match the screen: at max zoom, 1 tile pixel = 1 unit.
        val log2 = ln(bufferUnits.toDouble()) / ln(2.0)
        val zoom = (map.maxZoom - log2.roundToInt()).coerceIn(maxOf(map.minZoom, 1), map.maxZoom)
        val tileUnits = 256f * (1 shl (map.maxZoom - zoom))
        val left = bufferCenterX - bw / 2f * bufferUnits
        val top = bufferCenterY - bh / 2f * bufferUnits
        val right = bufferCenterX + bw / 2f * bufferUnits
        val bottom = bufferCenterY + bh / 2f * bufferUnits
        val tx0 = floor(left / tileUnits).toInt().coerceAtLeast(0)
        val ty0 = floor(top / tileUnits).toInt().coerceAtLeast(0)
        val tx1 = floor(right / tileUnits).toInt()
        val ty1 = floor(bottom / tileUnits).toInt()
        for (ty in ty0..ty1) {
            for (tx in tx0..tx1) {
                // Missing tiles start downloading here; data.onChanged repaints when they land.
                val bmp = data.tile(map.continentId, map.floor, zoom, tx, ty) ?: continue
                tmpRect.set(bx(tx * tileUnits), by(ty * tileUnits), bx((tx + 1) * tileUnits), by((ty + 1) * tileUnits))
                c.drawBitmap(bmp, null as Rect?, tmpRect, tilePaint)
            }
        }
        map.points.forEach { p ->
            val sx = bx(p.x)
            val sy = by(p.y)
            if (sx > -20 && sy > -20 && sx < bw + 20 && sy < bh + 20) drawPoint(c, p.type, sx, sy)
        }
    }

    private fun drawPoint(canvas: Canvas, type: Gw2PointType, sx: Float, sy: Float) {
        val r = 6f * density
        when (type) {
            Gw2PointType.WAYPOINT -> {
                path.reset()
                path.moveTo(sx, sy - r); path.lineTo(sx + r, sy); path.lineTo(sx, sy + r); path.lineTo(sx - r, sy); path.close()
                canvas.drawPath(path, waypointFill)
                canvas.drawPath(path, outline)
            }
            Gw2PointType.HEART -> {
                canvas.drawCircle(sx - r * 0.45f, sy - r * 0.2f, r * 0.55f, heartFill)
                canvas.drawCircle(sx + r * 0.45f, sy - r * 0.2f, r * 0.55f, heartFill)
                path.reset()
                path.moveTo(sx - r, sy); path.lineTo(sx + r, sy); path.lineTo(sx, sy + r); path.close()
                canvas.drawPath(path, heartFill)
            }
            Gw2PointType.VISTA -> {
                path.reset()
                path.moveTo(sx, sy - r); path.lineTo(sx + r, sy + r * 0.8f); path.lineTo(sx - r, sy + r * 0.8f); path.close()
                canvas.drawPath(path, vistaFill)
            }
            Gw2PointType.HERO_POINT -> canvas.drawCircle(sx, sy, r * 0.75f, heroFill)
            Gw2PointType.LANDMARK -> canvas.drawCircle(sx, sy, r * 0.45f, landmarkFill)
        }
    }

    private fun drawPlayer(canvas: Canvas, sx: Float, sy: Float, s: Gw2MumbleState) {
        val len = hypot(s.facingX, s.facingY).takeIf { it > 0.001f } ?: 1f
        val dx = s.facingX / len
        val dy = s.facingY / len
        val size = 11f * density
        canvas.drawCircle(sx, sy, size * 1.6f, playerGlow)
        path.reset()
        path.moveTo(sx + dx * size, sy + dy * size)
        path.lineTo(sx - dx * size * 0.7f - dy * size * 0.75f, sy - dy * size * 0.7f + dx * size * 0.75f)
        path.lineTo(sx - dx * size * 0.3f, sy - dy * size * 0.3f)
        path.lineTo(sx - dx * size * 0.7f + dy * size * 0.75f, sy - dy * size * 0.7f - dx * size * 0.75f)
        path.close()
        canvas.drawPath(path, playerFill)
        canvas.drawPath(path, playerEdge)
    }

    // ---------- gestures ----------

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                unitsPerPx = (unitsPerPx / detector.scaleFactor).coerceIn(MIN_UNITS_PER_PX, MAX_UNITS_PER_PX)
                invalidate()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                bufferDirty = true
                invalidate()
            }
        },
    )
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 1 && !scaleDetector.isInProgress) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    if (dragging || hypot(dx, dy) > 8 * density) {
                        dragging = true
                        following = false
                        centerX -= dx * unitsPerPx
                        centerY -= dy * unitsPerPx
                        invalidate()
                    }
                }
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_UP -> {
                // Double-tap toggles a small readout of the position data, for troubleshooting.
                if (!dragging && !scaleDetector.isInProgress) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastTapUp < 300) {
                        showDebug = !showDebug
                        invalidate()
                        lastTapUp = 0L
                    } else {
                        lastTapUp = now
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Continue dragging from the finger that stays down, without a jump.
                val remaining = if (event.actionIndex == 0) 1 else 0
                if (remaining < event.pointerCount) {
                    lastX = event.getX(remaining)
                    lastY = event.getY(remaining)
                }
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        buffer?.recycle()
        buffer = null
        bufferCanvas = null
    }

    companion object {
        /** Most zoomed in: map art at its full detail (1 map unit per pixel), so it never turns blocky. */
        private const val MIN_UNITS_PER_PX = 1f
        private const val MAX_UNITS_PER_PX = 64f
        /** The buffer is this many times the view's size, so short walks need no repaint. */
        private const val BUFFER_SCALE = 1.8f
        private const val REPAINT_THROTTLE_MS = 250L
        /** Time to glide the arrow between two position updates. */
        private const val GLIDE_MS = 110L
    }
}
