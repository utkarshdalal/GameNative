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

    // Player position. Samples are kept with their arrival time and the arrow is drawn a fixed
    // moment in the past, interpolating between the two samples around that moment. That gives
    // even, steady motion however unevenly the updates arrive.
    private class Sample(val t: Long, val x: Float, val y: Float, val angle: Float, val camAngle: Float)
    private val samples = ArrayDeque<Sample>()
    private var hasPosition = false
    private var shownX = 0f
    private var shownY = 0f
    private var shownAngle = 0f
    private var shownCamAngle = 0f

    // The fading dotted trail GW2 leaves behind you on the map.
    private class TrailDot(val x: Float, val y: Float, val t: Long)
    private val trail = ArrayDeque<TrailDot>()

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
    private val playerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(250, 248, 240) }
    private val playerShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f * density
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(110, 0, 0, 0)
    }
    private val playerRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeJoin = Paint.Join.ROUND
        color = Color.rgb(214, 168, 72)
    }
    private val playerEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * density
        strokeJoin = Paint.Join.ROUND
        color = Color.rgb(46, 32, 14)
    }
    private val conePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(250, 246, 232) }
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
            val now = SystemClock.uptimeMillis()
            val angle = angleOf(state.facingX, state.facingY, samples.lastOrNull()?.angle ?: 0f)
            val cam = angleOf(state.cameraX, state.cameraY, samples.lastOrNull()?.camAngle ?: angle)
            if (!hasPosition || previous?.mapId != state.mapId) {
                samples.clear()
                trail.clear()
                hasPosition = true
                shownX = x; shownY = y; shownAngle = angle; shownCamAngle = cam
            }
            samples.addLast(Sample(now, x, y, angle, cam))
            while (samples.size > 2 && samples[1].t < now - RENDER_DELAY_MS - 500) samples.removeFirst()
            val last = trail.lastOrNull()
            if (last == null || hypot(x - last.x, y - last.y) >= TRAIL_SPACING_UNITS) {
                trail.addLast(TrailDot(x, y, now))
                if (trail.size > TRAIL_MAX_DOTS) trail.removeFirst()
            }
        }
        postInvalidateOnAnimation()
    }

    /** Direction as an angle, or [fallback] when the vector is empty. */
    private fun angleOf(x: Float, y: Float, fallback: Float): Float =
        if (hypot(x, y) < 0.001f) fallback else kotlin.math.atan2(y, x)

    /** Shortest turn between two angles, so the arrow never spins the long way round. */
    private fun lerpAngle(a: Float, b: Float, f: Float): Float {
        var d = b - a
        while (d > Math.PI) d -= (2 * Math.PI).toFloat()
        while (d < -Math.PI) d += (2 * Math.PI).toFloat()
        return a + d * f
    }

    /**
     * Where the arrow is right now. Returns true while it is still moving, so drawing keeps
     * going at the display's frame rate only while needed.
     */
    private fun advance(): Boolean {
        if (samples.isEmpty()) return false
        val t = SystemClock.uptimeMillis() - RENDER_DELAY_MS
        var target: Sample = samples.last()
        var tx = target.x
        var ty = target.y
        var ta = target.angle
        var tc = target.camAngle
        for (i in samples.size - 1 downTo 1) {
            val a = samples[i - 1]
            val b = samples[i]
            if (t >= a.t && t <= b.t) {
                val f = if (b.t == a.t) 1f else (t - a.t).toFloat() / (b.t - a.t)
                tx = a.x + (b.x - a.x) * f
                ty = a.y + (b.y - a.y) * f
                ta = lerpAngle(a.angle, b.angle, f)
                tc = lerpAngle(a.camAngle, b.camAngle, f)
                target = b
                break
            }
        }
        if (t < samples.first().t) {
            tx = samples.first().x; ty = samples.first().y; ta = samples.first().angle; tc = samples.first().camAngle
        }
        // A light extra ease hides the last bits of jitter from uneven frame times.
        shownX += (tx - shownX) * EASE
        shownY += (ty - shownY) * EASE
        shownAngle = lerpAngle(shownAngle, ta, EASE)
        shownCamAngle = lerpAngle(shownCamAngle, tc, EASE)
        val last = samples.last()
        val settled = t > last.t && abs(shownX - last.x) < 0.05f && abs(shownY - last.y) < 0.05f &&
            abs(lerpAngle(shownAngle, last.angle, 1f) - shownAngle) < 0.002f &&
            abs(lerpAngle(shownCamAngle, last.camAngle, 1f) - shownCamAngle) < 0.002f
        return !settled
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

        val moving = advance()
        val px = shownX
        val py = shownY
        if (following) {
            centerX = px
            centerY = py
        }

        drawBuffered(canvas, map, w, h)
        drawLabels(canvas, map, w, h)
        val trailFading = drawTrail(canvas, w, h)
        drawPlayer(canvas, toScreenX(px, w), toScreenY(py, h))

        // Map name, top-left, with the area you're standing in.
        val pad = 6 * density
        val area = currentArea(map, px, py)
        val title = if (area != null) "${map.name}  \u00b7  $area" else map.name
        val tw = textPaint.measureText(title)
        canvas.drawRect(pad, pad, pad * 3 + tw, pad * 2 + textPaint.textSize * 1.3f, labelBg)
        canvas.drawText(title, pad * 2, pad + textPaint.textSize * 1.15f, textPaint)
        drawCallout(canvas, w, h)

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

        // Keep animating at the display's frame rate only while something is moving.
        if (moving) postInvalidateOnAnimation() else if (trailFading) postInvalidateDelayed(500)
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
            Gw2PointType.SECTOR -> Unit // named areas are labels only, drawn crisp on top
        }
    }

    /** GW2's breadcrumb trail: small dots behind you that fade out over a minute. Returns true while any are visible. */
    private fun drawTrail(canvas: Canvas, w: Float, h: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        while (trail.isNotEmpty() && now - trail.first().t > TRAIL_LIFE_MS) trail.removeFirst()
        val r = 1.8f * density
        for (i in 0 until trail.size - 1) { // the newest dot sits under the arrow
            val d = trail[i]
            val life = 1f - (now - d.t).toFloat() / TRAIL_LIFE_MS
            trailPaint.alpha = (215 * life).toInt().coerceIn(0, 255)
            canvas.drawCircle(toScreenX(d.x, w), toScreenY(d.y, h), r, trailPaint)
        }
        return trail.size > 1
    }

    /**
     * The player marker as GW2 draws it: a pale view cone showing where the camera looks, and a
     * white arrowhead with a gold rim and dark edge pointing where the character faces.
     */
    private fun drawPlayer(canvas: Canvas, sx: Float, sy: Float) {
        val size = 12f * density

        // View cone: a soft wedge, 70 degrees wide, out along the camera direction.
        val coneR = size * 3.6f
        val half = Math.toDegrees(0.61).toFloat()
        val camDeg = Math.toDegrees(shownCamAngle.toDouble()).toFloat()
        tmpRect.set(sx - coneR, sy - coneR, sx + coneR, sy + coneR)
        conePaint.shader = android.graphics.RadialGradient(
            sx, sy, coneR,
            intArrayOf(Color.argb(120, 255, 248, 220), Color.argb(0, 255, 248, 220)),
            null, android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawArc(tmpRect, camDeg - half, half * 2, true, conePaint)

        // Arrowhead with a notched tail, rotated to the facing.
        canvas.save()
        canvas.translate(sx, sy)
        canvas.rotate(Math.toDegrees(shownAngle.toDouble()).toFloat())
        path.reset()
        path.moveTo(size * 1.05f, 0f)
        path.lineTo(-size * 0.75f, size * 0.78f)
        path.lineTo(-size * 0.32f, 0f)
        path.lineTo(-size * 0.75f, -size * 0.78f)
        path.close()
        canvas.drawPath(path, playerShadow)
        canvas.drawPath(path, playerFill)
        canvas.drawPath(path, playerRim)
        canvas.drawPath(path, playerEdge)
        canvas.restore()
    }

    // ---------- labels ----------

    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        textAlign = Paint.Align.CENTER
        color = Color.rgb(58, 40, 18)
    }
    private val areaHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(200, 240, 226, 190)
    }
    private val heartLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        color = Color.rgb(250, 240, 220)
    }
    private val heartHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(210, 30, 20, 10)
    }
    private val placed = ArrayList<RectF>()

    /**
     * Area names (like the cursive region names on GW2's map) and renown heart tasks, drawn crisp
     * at any zoom. Labels that would overlap one already drawn are skipped.
     */
    private fun drawLabels(canvas: Canvas, map: Gw2MapInfo, w: Float, h: Float) {
        placed.clear()
        if (unitsPerPx <= AREA_LABEL_MAX_UNITS) {
            areaPaint.textSize = 14f * density
            areaHalo.textSize = areaPaint.textSize
            areaHalo.strokeWidth = 3.5f * density
            map.points.forEach { p ->
                if (p.type != Gw2PointType.SECTOR) return@forEach
                val sx = toScreenX(p.x, w)
                val sy = toScreenY(p.y, h)
                drawLabel(canvas, p.name, sx, sy, w, h, areaPaint, areaHalo)
            }
        }
        if (unitsPerPx <= HEART_LABEL_MAX_UNITS) {
            heartLabel.textSize = 10.5f * density
            heartHalo.textSize = heartLabel.textSize
            heartHalo.strokeWidth = 3f * density
            map.points.forEach { p ->
                if (p.type != Gw2PointType.HEART || p.name.isBlank()) return@forEach
                val text = if (p.name.length > 34) p.name.take(32).trimEnd() + "\u2026" else p.name
                drawLabel(canvas, text, toScreenX(p.x, w), toScreenY(p.y, h) + 17 * density, w, h, heartLabel, heartHalo)
            }
        }
    }

    private fun drawLabel(canvas: Canvas, text: String, x: Float, y: Float, w: Float, h: Float, fill: Paint, halo: Paint) {
        val tw = fill.measureText(text)
        if (x + tw / 2 < 0 || x - tw / 2 > w || y < 0 || y - fill.textSize > h) return
        val box = RectF(x - tw / 2 - 3, y - fill.textSize, x + tw / 2 + 3, y + fill.textSize * 0.3f)
        if (placed.any { RectF.intersects(it, box) }) return
        placed += box
        canvas.drawText(text, x, y, halo)
        canvas.drawText(text, x, y, fill)
    }

    /** Name of the area (sector) containing the point, if the map data has outlines. */
    private fun currentArea(map: Gw2MapInfo, x: Float, y: Float): String? {
        for (p in map.points) {
            val b = p.bounds ?: continue
            if (p.type != Gw2PointType.SECTOR) continue
            var inside = false
            var j = b.size - 2
            var i = 0
            while (i < b.size) {
                val xi = b[i]; val yi = b[i + 1]; val xj = b[j]; val yj = b[j + 1]
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
                j = i
                i += 2
            }
            if (inside) return p.name
        }
        return null
    }

    // Tap a waypoint, landmark, vista or heart to see its name.
    private var calloutText: String? = null
    private var calloutX = 0f
    private var calloutY = 0f
    private var calloutUntil = 0L

    private fun showCalloutAt(tapX: Float, tapY: Float) {
        val map = mumble?.let { data.mapInfo(it.mapId) } ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        var best: Gw2MapPoint? = null
        var bestD = 26 * density
        map.points.forEach { p ->
            if (p.type == Gw2PointType.SECTOR || p.type == Gw2PointType.HERO_POINT || p.name.isBlank()) return@forEach
            val d = hypot(toScreenX(p.x, w) - tapX, toScreenY(p.y, h) - tapY)
            if (d < bestD) {
                bestD = d
                best = p
            }
        }
        val p = best ?: return
        calloutText = when (p.type) {
            Gw2PointType.WAYPOINT -> "Waypoint: ${p.name}"
            Gw2PointType.HEART -> "Heart: ${p.name}"
            Gw2PointType.VISTA -> "Vista: ${p.name}"
            else -> p.name
        }
        calloutX = p.x
        calloutY = p.y
        calloutUntil = SystemClock.uptimeMillis() + 4000
        invalidate()
        postInvalidateDelayed(4100)
    }

    private fun drawCallout(canvas: Canvas, w: Float, h: Float) {
        val text = calloutText ?: return
        if (SystemClock.uptimeMillis() > calloutUntil) {
            calloutText = null
            return
        }
        heartLabel.textSize = 12f * density
        val tw = heartLabel.measureText(text)
        val sx = toScreenX(calloutX, w).coerceIn(tw / 2 + 8 * density, w - tw / 2 - 8 * density)
        val sy = (toScreenY(calloutY, h) - 16 * density).coerceAtLeast(28 * density)
        val box = RectF(sx - tw / 2 - 7 * density, sy - heartLabel.textSize - 5 * density, sx + tw / 2 + 7 * density, sy + 6 * density)
        canvas.drawRoundRect(box, 4 * density, 4 * density, labelBg)
        canvas.drawText(text, sx, sy, heartLabel)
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
                        showCalloutAt(event.x, event.y)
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
        /** Area names show from this zoom in (map units per screen pixel). */
        private const val AREA_LABEL_MAX_UNITS = 9f
        /** Heart tasks show from this zoom in. */
        private const val HEART_LABEL_MAX_UNITS = 3.2f
        /** The arrow is drawn this far in the past so there is always a next sample to glide toward. */
        private const val RENDER_DELAY_MS = 70L
        /** Extra per-frame easing toward the interpolated spot (1 = none). */
        private const val EASE = 0.45f
        /** One trail dot per this many map units walked (about 2.5 m). */
        private const val TRAIL_SPACING_UNITS = 100f
        private const val TRAIL_MAX_DOTS = 160
        private const val TRAIL_LIFE_MS = 60_000L
    }
}
