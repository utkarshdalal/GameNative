package app.gamenative.externaldisplay.gw2

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** Eases a shown value toward its target each frame; returns true while still moving. */
private class Eased(var shown: Float = 0f) {
    var target: Float = 0f
    fun step(rate: Float): Boolean {
        val d = target - shown
        if (abs(d) < 0.002f) {
            shown = target
            return false
        }
        shown += d * rate
        return true
    }
}

/**
 * The pad's own health orb: red liquid in a glass ball inside a bronze bezel, with endurance as
 * two gold half-rings, left for the first dodge and right for the second, filling bottom to top.
 */
class Gw2HealthOrbView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val health = Eased(1f)
    private val endL = Eased(1f)
    private val endR = Eased(1f)
    private var hasHealth = false
    private var hasEndurance = false

    private val bezel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bezelInner = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glassDark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val liquid = Paint(Paint.ANTI_ALIAS_FLAG)
    private val surfaceLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trough = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(28, 23, 16)
    }
    private val troughEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(84, 64, 36)
    }
    private val gold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        color = Color.rgb(250, 240, 220)
        setShadowLayer(3f * density, 0f, density, Color.BLACK)
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SERIF
        textAlign = Paint.Align.CENTER
        color = Color.rgb(140, 122, 88)
    }
    private val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        color = Color.rgb(240, 214, 190)
        setShadowLayer(2f * density, 0f, density, Color.BLACK)
    }
    private val clip = Path()
    private val wave = Path()
    private val oval = RectF()

    /** Max health of the current character; 0 means unknown (the orb then shows a percentage). */
    var maxHealth: Int = 0
        set(v) {
            field = v
            invalidate()
        }

    fun setVitals(v: Gw2Vitals) {
        hasHealth = v.health != null
        v.health?.let { health.target = it }
        hasEndurance = v.enduranceLeft != null || v.enduranceRight != null
        endL.target = v.enduranceLeft ?: 0f
        endR.target = v.enduranceRight ?: 0f
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        val cy = h / 2
        val outer = min(w, h) / 2 - 2 * density
        val ringW = outer * 0.13f
        val ringR = outer - ringW / 2
        val r = ringR - ringW / 2 - outer * 0.07f // orb radius inside the endurance ring

        val moving = health.step(0.18f) or endL.step(0.25f) or endR.step(0.25f)

        // ---- endurance: two half rings with a gap at top and bottom ----
        oval.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
        trough.strokeWidth = ringW + 2 * density
        troughEdge.strokeWidth = ringW + 4 * density
        canvas.drawArc(oval, 100f, 160f, false, troughEdge)
        canvas.drawArc(oval, 280f, 160f, false, troughEdge)
        canvas.drawArc(oval, 100f, 160f, false, trough)
        canvas.drawArc(oval, 280f, 160f, false, trough)
        if (!hasEndurance && hasHealth) {
            // Not learned yet: show the ring full but faint until the first dodges teach it.
            gold.strokeWidth = ringW
            gold.shader = null
            gold.color = Color.argb(70, 255, 222, 120)
            canvas.drawArc(oval, 100f, 160f, false, gold)
            canvas.drawArc(oval, 80f, -160f, false, gold)
        }
        if (hasEndurance) {
            gold.strokeWidth = ringW
            gold.color = Color.WHITE
            gold.shader = LinearGradient(0f, cy + ringR, 0f, cy - ringR, Color.rgb(196, 128, 32), Color.rgb(255, 222, 120), Shader.TileMode.CLAMP)
            // Left fills bottom -> top (clockwise on screen), right mirrors it.
            if (endL.shown > 0.01f) canvas.drawArc(oval, 100f, 160f * endL.shown, false, gold)
            if (endR.shown > 0.01f) canvas.drawArc(oval, 80f, -160f * endR.shown, false, gold)
        }

        // ---- bezel ----
        bezel.strokeWidth = outer * 0.08f
        bezel.shader = LinearGradient(cx, cy - r, cx, cy + r, Color.rgb(201, 154, 62), Color.rgb(92, 66, 30), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r + bezel.strokeWidth / 2, bezel)
        bezelInner.strokeWidth = density
        bezelInner.color = Color.rgb(36, 26, 12)
        canvas.drawCircle(cx, cy, r, bezelInner)

        // ---- glass and liquid ----
        clip.reset()
        clip.addCircle(cx, cy, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        glassDark.shader = RadialGradient(cx, cy - r * 0.2f, r * 1.2f, Color.rgb(46, 18, 16), Color.rgb(12, 6, 6), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r, glassDark)

        val level = if (hasHealth) health.shown else 0f
        if (level > 0.003f) {
            val top = cy + r - 2 * r * level
            val t = SystemClock.uptimeMillis() / 1000f
            val amp = r * 0.035f
            wave.reset()
            wave.moveTo(cx - r, cy + r)
            var x = cx - r
            while (x <= cx + r) {
                wave.lineTo(x, top + sin((x / r) * 5f + t * 2.6f) * amp)
                x += r / 12
            }
            wave.lineTo(cx + r, cy + r)
            wave.close()
            val low = level < 0.25f
            val pulse = if (low) (0.5f + 0.5f * sin(t * 7f)) else 0f
            val topColor = if (low) Color.rgb(255, (90 + 60 * pulse).toInt(), 70) else Color.rgb(232, 64, 48)
            liquid.shader = LinearGradient(0f, top, 0f, cy + r, topColor, Color.rgb(110, 14, 12), Shader.TileMode.CLAMP)
            canvas.drawPath(wave, liquid)
            surfaceLine.strokeWidth = 1.2f * density
            surfaceLine.color = Color.argb(150, 255, 170, 150)
            wave.reset()
            x = cx - r
            wave.moveTo(x, top + sin((x / r) * 5f + t * 2.6f) * amp)
            while (x <= cx + r) {
                wave.lineTo(x, top + sin((x / r) * 5f + t * 2.6f) * amp)
                x += r / 12
            }
            canvas.drawPath(wave, surfaceLine)
        }
        // Glass shine, top-left.
        shine.shader = RadialGradient(cx - r * 0.35f, cy - r * 0.45f, r * 0.55f, Color.argb(95, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx - r * 0.35f, cy - r * 0.45f, r * 0.55f, shine)
        canvas.restore()

        // ---- number ----
        if (hasHealth && maxHealth > 0) {
            // Real numbers: current health big, max under it.
            val current = Math.round(health.shown * maxHealth)
            val big = String.format(java.util.Locale.US, "%,d", current)
            text.textSize = r * 0.42f
            while (text.measureText(big) > r * 1.7f && text.textSize > r * 0.2f) text.textSize *= 0.92f
            canvas.drawText(big, cx, cy + text.textSize * 0.2f, text)
            sub.textSize = r * 0.2f
            canvas.drawText("/ " + String.format(java.util.Locale.US, "%,d", maxHealth), cx, cy + r * 0.48f, sub)
        } else if (hasHealth) {
            text.textSize = r * 0.5f
            canvas.drawText("${(health.shown * 100).toInt()}%", cx, cy + text.textSize * 0.35f, text)
        } else {
            text.textSize = r * 0.55f
            canvas.drawText("—", cx, cy + text.textSize * 0.35f, text)
            small.textSize = r * 0.2f
            canvas.drawText("no reading", cx, cy + r * 0.55f, small)
        }

        // The liquid keeps rippling while there's health to show; otherwise only animate changes.
        if (moving) postInvalidateOnAnimation() else if (hasHealth && level > 0.003f) postInvalidateDelayed(RIPPLE_FRAME_MS)
    }

    companion object {
        /** The idle ripple runs at about 25 fps to save battery; changes animate at full rate. */
        private const val RIPPLE_FRAME_MS = 40L
    }
}

/**
 * Experience bar along the bottom of the Main tab: level badge on the left, a segmented bronze
 * trough with a gold fill, and the character name and percentage written over it.
 */
class Gw2XpBarView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val xp = Eased(0f)
    private var hasXp = false
    var level: Int? = null
        set(v) {
            field = v
            invalidate()
        }
    var characterName: String = ""
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(201, 154, 62)
    }
    private val troughPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(22, 18, 13) }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(107, 82, 48)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tick = Paint().apply { color = Color.argb(150, 10, 8, 5) }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        color = Color.rgb(244, 213, 138)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        color = Color.rgb(250, 240, 220)
        setShadowLayer(2f * density, 0f, 0.5f * density, Color.BLACK)
    }
    private val rect = RectF()

    fun setXp(value: Float?) {
        hasXp = value != null
        value?.let { xp.target = it }
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val moving = xp.step(0.15f)

        // Level badge.
        val br = h / 2 - density
        val bcx = br + density
        badgeFill.shader = RadialGradient(bcx, h / 2 - br * 0.3f, br, Color.rgb(74, 56, 30), Color.rgb(24, 19, 12), Shader.TileMode.CLAMP)
        canvas.drawCircle(bcx, h / 2, br, badgeFill)
        badgeRim.strokeWidth = 1.5f * density
        canvas.drawCircle(bcx, h / 2, br, badgeRim)
        badgeText.textSize = br * (if ((level ?: 0) >= 10) 0.95f else 1.1f)
        canvas.drawText(level?.toString() ?: "?", bcx, h / 2 + badgeText.textSize * 0.36f, badgeText)

        // Trough.
        val left = bcx + br + 5 * density
        val barH = h * 0.56f
        rect.set(left, (h - barH) / 2, w - density, (h + barH) / 2)
        val rad = barH / 2
        canvas.drawRoundRect(rect, rad, rad, troughPaint)
        if (hasXp && xp.shown > 0.002f) {
            val fr = RectF(rect.left, rect.top, rect.left + rect.width() * xp.shown, rect.bottom)
            fill.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, Color.rgb(255, 230, 150), Color.rgb(176, 120, 36), Shader.TileMode.CLAMP)
            canvas.drawRoundRect(fr, rad, rad, fill)
        }
        // Ten segments, like GW2's bar.
        for (i in 1 until 10) {
            val x = rect.left + rect.width() * i / 10
            canvas.drawRect(x - 0.75f * density, rect.top + 1, x + 0.75f * density, rect.bottom - 1, tick)
        }
        edge.strokeWidth = density
        canvas.drawRoundRect(rect, rad, rad, edge)

        // Text over the bar.
        label.textSize = barH * 0.72f
        val ty = h / 2 + label.textSize * 0.36f
        label.textAlign = Paint.Align.LEFT
        val lv = level?.let { if (it >= 80) "Level 80 · Mastery" else "Level $it" } ?: "Level ? (hold to set)"
        canvas.drawText(if (characterName.isNotBlank()) "$characterName  ·  $lv" else lv, rect.left + 8 * density, ty, label)
        label.textAlign = Paint.Align.RIGHT
        canvas.drawText(if (hasXp) "${(xp.shown * 100).toInt()}%" else "—", rect.right - 8 * density, ty, label)

        if (moving) postInvalidateOnAnimation()
    }
}
