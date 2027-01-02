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
class Gw2LoadingCover(
    context: Context,
    /** Builds the trackpad + mouse panel. */
    private val mouseFactory: () -> View,
    /** Builds the keyboard (keys go to the game, e.g. to name a new character). */
    private val keyboardFactory: () -> View,
) : FrameLayout(context) {
    private val d = resources.displayMetrics.density
    private val title = TextView(context)
    private val subtitle = TextView(context)
    private val spinner = Spinner(context)
    private val header = LinearLayout(context)
    private val openBar = LinearLayout(context)
    private val panel = LinearLayout(context)
    private val toolArea = FrameLayout(context)
    private val panelTabs = mutableMapOf<Tool, TextView>()
    private var tool = Tool.NONE

    private enum class Tool { NONE, MOUSE, KEYBOARD }

    init {
        background = Gw2Texture.drawable(resources)
        isClickable = true // swallow touches so nothing behind gets pressed

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }

        // The loading screen itself.
        header.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        header.addView(spinner, LinearLayout.LayoutParams(dp(110), dp(110)))
        title.apply {
            setTextColor(Color.rgb(244, 213, 138))
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            setShadowLayer(4 * d, 0f, d, Color.BLACK)
        }
        header.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        subtitle.apply {
            setTextColor(Color.rgb(200, 186, 152))
            typeface = Typeface.SERIF
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.2f)
        }
        header.addView(subtitle, LinearLayout.LayoutParams(dp(320), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        column.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // Minimized: just the two buttons along the bottom.
        openBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(button("Mouse", false) { pick(Tool.MOUSE) }, LinearLayout.LayoutParams(dp(130), dp(46)).apply { marginEnd = dp(8) })
            addView(button("Keyboard", false) { pick(Tool.KEYBOARD) }, LinearLayout.LayoutParams(dp(130), dp(46)))
        }
        column.addView(openBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        // Open: a framed panel with Mouse / Keyboard tabs and a Minimize button on top.
        panel.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.rgb(24, 21, 16))
                cornerRadius = 8 * d
                setStroke((2 * d).toInt(), Color.rgb(201, 154, 62))
            }
            val top = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            panelTabs[Tool.MOUSE] = button("Mouse", false) { pick(Tool.MOUSE) }
            panelTabs[Tool.KEYBOARD] = button("Keyboard", false) { pick(Tool.KEYBOARD) }
            panelTabs.values.forEach { top.addView(it, LinearLayout.LayoutParams(dp(100), dp(38)).apply { marginEnd = dp(6) }) }
            top.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            top.addView(button("\u25be  Minimize", false) { pick(Tool.NONE) }, LinearLayout.LayoutParams(dp(120), dp(38)))
            addView(top)
            addView(toolArea, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
        }
        column.addView(panel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0f).apply { topMargin = dp(8) })

        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        pick(Tool.NONE)
    }

    /** Open the panel on the mouse or keyboard (the loading screen shrinks to its title), or minimize it. */
    private fun pick(next: Tool) {
        tool = next
        toolArea.removeAllViews()
        panelTabs.forEach { (t, v) ->
            v.background = frame(t == next)
            v.setTextColor(if (t == next) Color.rgb(244, 213, 138) else Color.rgb(232, 220, 192))
        }
        val headerLp = header.layoutParams as LinearLayout.LayoutParams
        val panelLp = panel.layoutParams as LinearLayout.LayoutParams
        if (next == Tool.NONE) {
            panel.visibility = View.GONE
            openBar.visibility = View.VISIBLE
            headerLp.height = 0
            headerLp.weight = 1f
            panelLp.weight = 0f
            spinner.visibility = View.VISIBLE
            subtitle.visibility = View.VISIBLE
        } else {
            toolArea.addView(
                if (next == Tool.MOUSE) mouseFactory() else keyboardFactory(),
                LayoutParams(LayoutParams.MATCH_PARENT, if (next == Tool.MOUSE) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
            )
            panel.visibility = View.VISIBLE
            openBar.visibility = View.GONE
            headerLp.height = LinearLayout.LayoutParams.WRAP_CONTENT
            headerLp.weight = 0f
            panelLp.weight = 1f
            spinner.visibility = View.GONE
            subtitle.visibility = View.GONE
        }
        header.layoutParams = headerLp
        panel.layoutParams = panelLp
    }

    /** Minimize the panel (when the cover is put away). */
    fun closeTools() = pick(Tool.NONE)

    private fun button(label: String, on: Boolean, onClick: () -> Unit) = TextView(context).apply {
        text = label
        setTextColor(if (on) Color.rgb(244, 213, 138) else Color.rgb(232, 220, 192))
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.CENTER
        background = frame(on)
        setOnClickListener { onClick() }
    }

    fun setText(titleText: String, subtitleText: String) {
        title.text = titleText
        subtitle.text = subtitleText
    }

    private fun frame(on: Boolean) = GradientDrawable().apply {
        setColor(if (on) Color.rgb(74, 58, 30) else Color.rgb(34, 27, 17))
        cornerRadius = 6 * d
        setStroke((1.5f * d).toInt(), if (on) Color.rgb(201, 154, 62) else Color.rgb(107, 82, 48))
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
