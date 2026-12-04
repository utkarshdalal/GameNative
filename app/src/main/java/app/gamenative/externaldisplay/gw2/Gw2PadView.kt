package app.gamenative.externaldisplay.gw2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.winlator.xserver.XServer
import java.io.File

/**
 * Bottom-screen Guild Wars 2 button pad: Main, Skills, Map and World tabs plus a
 * settings panel. Every button sends the key combo from the loaded GW2 binds file.
 */
@SuppressLint("ViewConstructor")
class Gw2PadView(
    context: Context,
    xServer: XServer,
    containerRootProvider: () -> File?,
) : FrameLayout(context) {

    private enum class Tab(val title: String) { MAIN("Main"), SKILLS("Skills"), MAP("Map"), WORLD("World") }

    private val store = Gw2BindingStore(context, containerRootProvider)
    private val sender = Gw2KeySender(xServer)

    private val tabViews = LinkedHashMap<Tab, TextView>()
    private val content = FrameLayout(context)
    private val status = TextView(context)
    private val overlay = FrameLayout(context)
    private var currentTab = Tab.MAIN

    init {
        setBackgroundColor(COLOR_BG)

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(4))
        }

        val tabBar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        Tab.values().forEach { tab ->
            val view = TextView(context).apply {
                text = tab.title
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                setOnClickListener { showTab(tab) }
            }
            tabViews[tab] = view
            tabBar.addView(view, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
        }
        val gear = TextView(context).apply {
            text = "⚙"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(COLOR_GOLD_TEXT)
            background = rounded(COLOR_TAB, COLOR_TAB_BORDER)
            contentDescription = "Pad settings"
            setOnClickListener { showSettings() }
        }
        tabBar.addView(gear, LinearLayout.LayoutParams(dp(52), dp(42)))

        column.addView(tabBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })

        status.apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(COLOR_MUTED)
            maxLines = 1
            text = "Binds: ${store.sourceLabel}"
        }
        column.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(22)))

        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        overlay.visibility = View.GONE
        overlay.setBackgroundColor(Color.argb(215, 0, 0, 0))
        overlay.isClickable = true
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        showTab(Tab.MAIN)
    }

    // ---------- tabs ----------

    private fun showTab(tab: Tab) {
        currentTab = tab
        tabViews.forEach { (t, v) ->
            val on = t == tab
            v.background = rounded(if (on) COLOR_TAB_ON else COLOR_TAB, if (on) COLOR_GOLD else COLOR_TAB_BORDER)
            v.setTextColor(if (on) COLOR_GOLD_TEXT else COLOR_MUTED)
        }
        content.removeAllViews()
        val view = when (tab) {
            Tab.MAIN -> buildMain()
            Tab.SKILLS -> buildSkills()
            Tab.MAP -> buildMapTab()
            Tab.WORLD -> buildWorld()
        }
        content.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun buildMain(): View = rows(
        1.0f to row(Gw2PadLayouts.profession),
        1.3f to row(Gw2PadLayouts.weapon),
        1.15f to row(
            listOf(Gw2PadLayouts.heal) + Gw2PadLayouts.utilities +
                listOf(Gw2PadLayouts.elite, Gw2PadLayouts.dodge, Gw2PadLayouts.swap),
        ),
        2.6f to mapPlaceholder(compact = true),
    )

    private fun buildSkills(): View = rows(
        1f to row(Gw2PadLayouts.profession),
        1.2f to row(Gw2PadLayouts.weapon),
        1.1f to row(listOf(Gw2PadLayouts.heal) + Gw2PadLayouts.utilities + listOf(Gw2PadLayouts.elite)),
        1f to row(
            listOf(
                Gw2PadLayouts.swap, Gw2PadLayouts.dodge, Gw2PadLayouts.special,
                Gw2PadLayouts.nearestEnemy, Gw2PadLayouts.nearestAlly, Gw2PadLayouts.aboutFace,
            ),
        ),
    )

    private fun buildMapTab(): View = mapPlaceholder(compact = false)

    private fun buildWorld(): View = rows(*Gw2PadLayouts.world.map { 1f to row(it) }.toTypedArray())

    /** Stand-in until the live map lands in the next build. */
    private fun mapPlaceholder(compact: Boolean): View {
        val box = FrameLayout(context).apply {
            background = rounded(COLOR_MAP, COLOR_TAB_BORDER, radiusDp = 12)
        }
        val label = TextView(context).apply {
            text = if (compact) "Live map coming in the next build" else "Live map coming in the next build\nYour position will show here"
            gravity = Gravity.CENTER
            setTextColor(COLOR_MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        box.addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val mapButton = PadKey(context, Gw2PadLayouts.fullMap)
        box.addView(
            mapButton,
            LayoutParams(dp(120), dp(46), Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) },
        )
        return box
    }

    private fun rows(vararg weighted: Pair<Float, View>): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        weighted.forEachIndexed { i, (weight, view) ->
            addView(
                view,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight).apply {
                    if (i > 0) topMargin = dp(7)
                },
            )
        }
    }

    private fun row(buttons: List<Gw2PadButton>): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        buttons.forEachIndexed { i, button ->
            addView(
                PadKey(context, button),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i > 0) marginStart = dp(6)
                },
            )
        }
    }

    // ---------- buttons ----------

    @SuppressLint("ClickableViewAccessibility")
    private inner class PadKey(ctx: Context, private val button: Gw2PadButton) : TextView(ctx) {
        private var pressedCombo: Gw2KeyCombo? = null

        init {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            refreshLook()
            setOnTouchListener { _, event -> handleTouch(event) }
        }

        fun refreshLook() {
            val (fill, border, textColor) = colorsFor(button.style)
            val bound = store.comboFor(button) != null
            background = rounded(fill, if (store.editMode) COLOR_EDIT else border, strokeDp = if (store.editMode) 2 else 1)
            setTextColor(textColor)
            alpha = if (bound) 1f else 0.45f
            text = if (store.isOverridden(button)) "${button.label} *" else button.label
        }

        private fun handleTouch(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isPressed = true
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (store.editMode) return true
                    val combo = store.comboFor(button)
                    if (combo == null) {
                        status.text = "${button.label}: no key bound for \"${store.actionFor(button)}\""
                    } else {
                        sender.press(combo)
                        pressedCombo = combo
                        status.text = button.label
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isPressed = false
                    pressedCombo?.let { sender.release(it) }
                    pressedCombo = null
                    if (store.editMode && event.actionMasked == MotionEvent.ACTION_UP) {
                        showActionPicker(button)
                    }
                }
            }
            return true
        }

        override fun setPressed(pressed: Boolean) {
            super.setPressed(pressed)
            scaleX = if (pressed) 0.94f else 1f
            scaleY = if (pressed) 0.94f else 1f
        }
    }

    // ---------- settings ----------

    private fun showSettings() {
        val panel = panel("Pad settings")
        panel.addView(info("Binds in use: ${store.sourceLabel} (${store.binds.size} actions)"))
        panel.addView(
            actionButton("Load newest binds saved in GW2") {
                status.text = store.loadNewestFromGame()
                refreshAll()
                showSettings()
            },
        )
        panel.addView(
            actionButton("Use built-in binds") {
                status.text = store.useBuiltIn()
                refreshAll()
                showSettings()
            },
        )
        panel.addView(
            actionButton(if (store.editMode) "Edit buttons: ON (tap to finish)" else "Edit buttons: OFF") {
                store.editMode = !store.editMode
                status.text = if (store.editMode) "Edit mode: tap any button to change what it does" else "Edit mode off"
                hideOverlay()
                refreshAll()
            },
        )
        panel.addView(
            actionButton("Reset all button changes") {
                store.clearOverrides()
                status.text = "Button changes reset"
                refreshAll()
                hideOverlay()
            },
        )
        panel.addView(info("To use updated binds: in GW2 open Options > Control Options, save your binds, then press \"Load newest binds\"."))
        panel.addView(actionButton("Close") { hideOverlay() })
        showOverlay(panel)
    }

    private fun showActionPicker(button: Gw2PadButton) {
        val panel = panel("${button.label}: choose an action")
        panel.addView(info("Now: ${store.actionFor(button)}"))
        panel.addView(
            actionButton("Reset to default (${button.action})") {
                store.setOverride(button, null)
                refreshAll()
                hideOverlay()
            },
        )
        store.allActionNames().forEach { action ->
            val combo = store.binds[action] ?: Gw2PadLayouts.fallbacks[action]
            panel.addView(
                actionButton(if (combo != null) "$action  ·  ${combo.describe()}" else action) {
                    store.setOverride(button, action)
                    status.text = "${button.label} now does: $action"
                    refreshAll()
                    hideOverlay()
                },
            )
        }
        panel.addView(actionButton("Cancel") { hideOverlay() })
        showOverlay(panel)
    }

    private fun panel(title: String): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        addView(
            TextView(context).apply {
                text = title
                setTextColor(COLOR_GOLD_TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) },
        )
    }

    private fun info(textValue: String): View = TextView(context).apply {
        text = textValue
        setTextColor(COLOR_MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(0, dp(4), 0, dp(8))
    }

    private fun actionButton(label: String, onClick: () -> Unit): View = TextView(context).apply {
        text = label
        setTextColor(COLOR_TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), 0, dp(14), 0)
        minHeight = dp(48)
        background = rounded(COLOR_TAB, COLOR_TAB_BORDER)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        }
        setOnClickListener { onClick() }
    }

    private fun showOverlay(panel: LinearLayout) {
        overlay.removeAllViews()
        val scroll = ScrollView(context).apply {
            background = rounded(COLOR_PANEL, COLOR_GOLD, radiusDp = 14)
            addView(panel)
        }
        overlay.addView(
            scroll,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(dp(18), dp(18), dp(18), dp(18)) },
        )
        overlay.visibility = View.VISIBLE
    }

    private fun hideOverlay() {
        overlay.visibility = View.GONE
        overlay.removeAllViews()
    }

    private fun refreshAll() = showTab(currentTab)

    override fun onDetachedFromWindow() {
        sender.releaseAll()
        super.onDetachedFromWindow()
    }

    // ---------- styling ----------

    private fun colorsFor(style: Gw2PadStyle): Triple<Int, Int, Int> = when (style) {
        Gw2PadStyle.GOLD -> Triple(Color.rgb(42, 33, 18), Color.rgb(186, 117, 23), COLOR_GOLD_TEXT)
        Gw2PadStyle.TEAL -> Triple(Color.rgb(15, 42, 35), Color.rgb(29, 158, 117), Color.rgb(159, 225, 203))
        Gw2PadStyle.GRAY -> Triple(Color.rgb(38, 38, 44), Color.rgb(68, 68, 65), Color.rgb(211, 209, 199))
        Gw2PadStyle.ELITE -> Triple(Color.rgb(42, 33, 18), COLOR_GOLD_TEXT, COLOR_GOLD_TEXT)
    }

    private fun rounded(fill: Int, stroke: Int, radiusDp: Int = 10, strokeDp: Int = 1) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        setStroke(dp(strokeDp).coerceAtLeast(1), stroke)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private val COLOR_BG = Color.rgb(22, 22, 26)
        private val COLOR_TAB = Color.rgb(36, 36, 42)
        private val COLOR_TAB_ON = Color.rgb(65, 36, 2)
        private val COLOR_TAB_BORDER = Color.rgb(51, 51, 51)
        private val COLOR_GOLD = Color.rgb(239, 159, 39)
        private val COLOR_GOLD_TEXT = Color.rgb(250, 199, 117)
        private val COLOR_TEXT = Color.rgb(241, 239, 232)
        private val COLOR_MUTED = Color.rgb(180, 178, 169)
        private val COLOR_PANEL = Color.rgb(28, 28, 33)
        private val COLOR_MAP = Color.rgb(46, 56, 40)
        private val COLOR_EDIT = Color.rgb(133, 183, 235)
    }
}
