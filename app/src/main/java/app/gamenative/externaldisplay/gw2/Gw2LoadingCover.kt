package app.gamenative.externaldisplay.gw2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Covers the pad while you're not in the game world yet: at login and character select, and on
 * loading screens. A gold ring spins around a small emblem, with a title and a hint underneath.
 * "Show the pad anyway" uncovers it (handy for the keyboard and mouse at the login screen).
 */
@SuppressLint("ViewConstructor")
class Gw2LoadingCover(context: Context, private val onShowAnyway: () -> Unit) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val title = TextView(context)
    private val subtitle = TextView(context)

    init {
        background = Gw2Texture.drawable(resources)
        isClickable = true // swallow touches so nothing behind gets pressed

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        column.addView(Spinner(context), LinearLayout.LayoutParams(dp(120), dp(120)))
        title.apply {
            setTextColor(Color.rgb(244, 213, 138))
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            setShadowLayer(4 * d, 0f, d, Color.BLACK)
        }
        column.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        subtitle.apply {
            setTextColor(Color.rgb(200, 186, 152))
            typeface = Typeface.SERIF
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.2f)
        }
        column.addView(subtitle, LinearLayout.LayoutParams(dp(300), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        column.addView(
            TextView(context).apply {
                text = "Show the pad anyway"
                setTextColor(Color.rgb(232, 220, 192))
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(34, 27, 17))
                    cornerRadius = 6 * d
                    setStroke((1.5f * d).toInt(), Color.rgb(107, 82, 48))
                }
                setOnClickListener { onShowAnyway() }
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(26) },
        )
        addView(column, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun setText(titleText: String, subtitleText: String) {
        title.text = titleText
        subtitle.text = subtitleText
    }

    private fun dp(v: Int) = (v * d).toInt()

    /** A gold ring sweeping round a bronze-framed diamond emblem. */
    private class Spinner(context: Context) : View(context) {
        private val d = resources.displayMetrics.density
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.rgb(61, 47, 27)
        }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.rgb(244, 213, 138)
        }
        private val emblem = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(201, 154, 62) }
        private val emblemEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.rgb(92, 66, 30)
        }
        private val oval = RectF()
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f - 6 * d
            track.strokeWidth = 5 * d
            arc.strokeWidth = 5 * d
            oval.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawCircle(cx, cy, r, track)
            val t = SystemClock.uptimeMillis() % 1400L / 1400f
            val sweep = 70f + 60f * kotlin.math.sin(t * Math.PI.toFloat() * 2)
            canvas.drawArc(oval, t * 360f - 90f, sweep, false, arc)

            // Emblem: a diamond with a smaller diamond cut into it.
            val e = r * 0.48f
            path.reset()
            path.moveTo(cx, cy - e)
            path.lineTo(cx + e * 0.75f, cy)
            path.lineTo(cx, cy + e)
            path.lineTo(cx - e * 0.75f, cy)
            path.close()
            canvas.drawPath(path, emblem)
            emblemEdge.strokeWidth = 2 * d
            canvas.drawPath(path, emblemEdge)
            path.reset()
            path.moveTo(cx, cy - e * 0.45f)
            path.lineTo(cx + e * 0.33f, cy)
            path.lineTo(cx, cy + e * 0.45f)
            path.lineTo(cx - e * 0.33f, cy)
            path.close()
            canvas.drawPath(path, emblemEdge)

            if (isShown) postInvalidateOnAnimation()
        }
    }
}
