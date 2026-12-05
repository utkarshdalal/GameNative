package app.gamenative.externaldisplay.gw2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Live GW2 map: official map tiles, points of interest and the player's position from
 * MumbleLink. Follows the player until dragged; [recenter] goes back to following.
 */
@SuppressLint("ViewConstructor")
class Gw2MapView(context: Context, private val data: Gw2MapData) : View(context) {

    private var mumble: Gw2MumbleState? = null
    private var info: Gw2MapInfo? = null

    /** Continent coordinates at the middle of the view. */
    private var centerX = 0f
    private var centerY = 0f
    /** Continent units per screen pixel. Smaller = zoomed in. */
    private var unitsPerPx = 4f
    private var following = true
    private var initialisedFor = -1

    private val density = resources.displayMetrics.density
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val parchment = Paint().apply { color = Color.rgb(205, 185, 140) }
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
    private val path = Path()

    init {
        data.onChanged = { invalidate() }
    }

    fun update(state: Gw2MumbleState?) {
        mumble = state
        if (state != null) {
            info = data.mapInfo(state.mapId) ?: info?.takeIf { it.id == state.mapId }
            if (following) {
                centerX = state.playerX
                centerY = state.playerY
            }
        }
        invalidate()
    }

    fun zoomBy(factor: Float) {
        unitsPerPx = (unitsPerPx * factor).coerceIn(MIN_UNITS_PER_PX, MAX_UNITS_PER_PX)
        invalidate()
    }

    fun recenter() {
        following = true
        mumble?.let {
            centerX = it.playerX
            centerY = it.playerY
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, parchment)

        val state = mumble
        if (state == null) {
            drawHint(canvas, "Map appears once you're in the game world")
            return
        }
        val map = data.mapInfo(state.mapId) ?: run {
            drawHint(canvas, "Loading map…")
            return
        }
        info = map
        if (initialisedFor != map.id) {
            // First time on this map: zoom so roughly the whole map's width fits.
            initialisedFor = map.id
            unitsPerPx = ((map.rect[2] - map.rect[0]) / (w * 1.6f)).coerceIn(MIN_UNITS_PER_PX, MAX_UNITS_PER_PX)
        }

        drawTiles(canvas, map, w, h)
        map.points.forEach { drawPoint(canvas, it, w, h) }
        drawPlayer(canvas, state, w, h)

        // Map name, top-left.
        val name = map.name
        val pad = 6 * density
        val tw = textPaint.measureText(name)
        canvas.drawRect(pad, pad, pad * 3 + tw, pad * 2 + textPaint.textSize * 1.3f, labelBg)
        canvas.drawText(name, pad * 2, pad + textPaint.textSize * 1.15f, textPaint)
    }

    private fun drawHint(canvas: Canvas, text: String) {
        canvas.drawText(text, width / 2f, height / 2f, hintPaint)
    }

    private fun toScreenX(x: Float, w: Float) = (x - centerX) / unitsPerPx + w / 2
    private fun toScreenY(y: Float, h: Float) = (y - centerY) / unitsPerPx + h / 2

    private fun drawTiles(canvas: Canvas, map: Gw2MapInfo, w: Float, h: Float) {
        // Pick the tile zoom whose pixels best match the screen: at max zoom, 1 tile pixel = 1 unit.
        val log2 = ln(unitsPerPx.toDouble()) / ln(2.0)
        val zoom = (map.maxZoom - log2.roundToInt()).coerceIn(maxOf(map.minZoom, 1), map.maxZoom)
        val tileUnits = 256f * (1 shl (map.maxZoom - zoom))
        val left = centerX - w / 2 * unitsPerPx
        val top = centerY - h / 2 * unitsPerPx
        val right = centerX + w / 2 * unitsPerPx
        val bottom = centerY + h / 2 * unitsPerPx
        val tx0 = floor(left / tileUnits).toInt().coerceAtLeast(0)
        val ty0 = floor(top / tileUnits).toInt().coerceAtLeast(0)
        val tx1 = floor(right / tileUnits).toInt()
        val ty1 = floor(bottom / tileUnits).toInt()
        for (ty in ty0..ty1) {
            for (tx in tx0..tx1) {
                val bmp = data.tile(map.continentId, map.floor, zoom, tx, ty) ?: continue
                tmpRect.set(
                    toScreenX(tx * tileUnits, w),
                    toScreenY(ty * tileUnits, h),
                    toScreenX((tx + 1) * tileUnits, w),
                    toScreenY((ty + 1) * tileUnits, h),
                )
                canvas.drawBitmap(bmp, null as Rect?, tmpRect, tilePaint)
            }
        }
    }

    private fun drawPoint(canvas: Canvas, p: Gw2MapPoint, w: Float, h: Float) {
        val sx = toScreenX(p.x, w)
        val sy = toScreenY(p.y, h)
        if (sx < -20 || sy < -20 || sx > w + 20 || sy > h + 20) return
        val r = 6f * density
        when (p.type) {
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

    private fun drawPlayer(canvas: Canvas, s: Gw2MumbleState, w: Float, h: Float) {
        val sx = toScreenX(s.playerX, w)
        val sy = toScreenY(s.playerY, h)
        val len = hypot(s.facingX, s.facingY).takeIf { it > 0.001f } ?: 1f
        val dx = s.facingX / len
        val dy = s.facingY / len
        val size = 11f * density
        canvas.drawCircle(sx, sy, size * 1.6f, playerGlow)
        // Arrow pointing along the facing direction.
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

    companion object {
        private const val MIN_UNITS_PER_PX = 0.25f
        private const val MAX_UNITS_PER_PX = 64f
    }
}
