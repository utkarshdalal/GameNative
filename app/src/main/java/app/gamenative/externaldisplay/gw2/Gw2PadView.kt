package app.gamenative.externaldisplay.gw2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.format.DateFormat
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
import app.gamenative.externaldisplay.ExternalOnScreenKeyboardView
import com.winlator.xserver.XServer
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Bottom-screen Guild Wars 2 pad, styled after the game's dark stone and bronze UI.
 * Every button sends the key combo from the loaded GW2 binds file.
 */
@SuppressLint("ViewConstructor")
class Gw2PadView(
    context: Context,
    private val xServer: XServer,
    containerRootProvider: () -> File?,
    hudSourceProvider: () -> View?,
) : FrameLayout(context) {

    private enum class Tab(val title: String) {
        MAIN("Main"), SKILLS("Skills"), MAP("Map"), WORLD("World"),
        MOUNTS("Mounts"), BOSSES("Bosses"), CHAT("Chat"),
    }

    private val store = Gw2BindingStore(context, containerRootProvider)
    private val sender = Gw2KeySender(xServer)

    private val tabViews = LinkedHashMap<Tab, TextView>()
    private val content = FrameLayout(context)
    private val status = TextView(context)
    private val overlay = FrameLayout(context)
    private var currentTab = Tab.MAIN
    private var bossTicker: Runnable? = null

    // Live HUD: every view currently showing the copied HUD (Main tab and the calibration preview).
    private val liveHudViews = mutableListOf<Gw2LiveHudView>()
    private var lastHudProblem: String? = "Starting live HUD…"
    private val hudCapture = Gw2HudCapture(
        sourceProvider = hudSourceProvider,
        store = store,
        onFrame = { bitmap -> liveHudViews.forEach { it.showFrame(bitmap) } },
        onProblem = { problem ->
            lastHudProblem = problem
            liveHudViews.forEach { it.showMessage(problem) }
        },
    )

    init {
        background = Gw2Texture.drawable(resources)

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(4))
        }

        val tabBar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        Tab.values().forEach { tab ->
            val view = TextView(context).apply {
                text = tab.title
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = SERIF_BOLD
                maxLines = 1
                setOnClickListener { showTab(tab) }
            }
            tabViews[tab] = view
            tabBar.addView(view, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(5) })
        }
        val gear = TextView(context).apply {
            text = "⚙"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(GOLD_TEXT)
            background = panelFrame(STONE, BRONZE_DIM)
            contentDescription = "Pad settings"
            setOnClickListener { showSettings() }
        }
        tabBar.addView(gear, LinearLayout.LayoutParams(dp(46), dp(40)))

        column.addView(tabBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })

        status.apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(MUTED)
            typeface = Typeface.SERIF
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
        stopBossTicker()
        tabViews.forEach { (t, v) ->
            val on = t == tab
            v.background = if (on) tabOnFrame() else panelFrame(STONE, BRONZE_DIM)
            v.setTextColor(if (on) GOLD_TEXT else MUTED)
        }
        content.removeAllViews()
        liveHudViews.clear()
        val view = when (tab) {
            Tab.MAIN -> buildMain()
            Tab.SKILLS -> buildSkills()
            Tab.MAP -> mapPlaceholder(compact = false)
            Tab.WORLD -> buildWorld()
            Tab.MOUNTS -> buildMounts()
            Tab.BOSSES -> buildBosses()
            Tab.CHAT -> buildChat()
        }
        content.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        updateHudCapture()
    }

    /**
     * The HUD is copied (and covered on the top screen) only while the Main tab shows it.
     * On other tabs GW2's own HUD is visible on the top screen again.
     */
    private fun updateHudCapture() {
        if (liveHudViews.isNotEmpty() && store.liveHudEnabled) hudCapture.start() else hudCapture.stop()
    }

    private fun newLiveHudView(): Gw2LiveHudView = Gw2LiveHudView(
        context = context,
        store = store,
        onSkillDown = { button -> pressButton(button) },
        onSkillUp = { button -> releaseButton(button) },
    ).also {
        it.showMessage(lastHudProblem)
        liveHudViews += it
    }

    private val heldFromHud = HashMap<Gw2PadButton, Gw2KeyCombo>()

    private fun pressButton(button: Gw2PadButton) {
        val combo = store.comboFor(button)
        if (combo == null) {
            status.text = "${button.label} isn't bound yet. See the gear menu."
            return
        }
        sender.press(combo)
        heldFromHud[button] = combo
        status.text = button.label
    }

    private fun releaseButton(button: Gw2PadButton) {
        heldFromHud.remove(button)?.let { sender.release(it) }
    }

    /** Dodge | weapon 1-5 | divider | heal, utilities, elite | swap, like the in-game bar. */
    private fun skillBar(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        val items: List<Gw2PadButton?> = listOf<Gw2PadButton?>(Gw2PadLayouts.dodge) + Gw2PadLayouts.weapon + listOf<Gw2PadButton?>(null) +
            listOf(Gw2PadLayouts.heal) + Gw2PadLayouts.utilities + listOf(Gw2PadLayouts.elite, Gw2PadLayouts.swap)
        items.forEachIndexed { i, button ->
            if (button == null) {
                addView(divider(), LinearLayout.LayoutParams(dp(10), ViewGroup.LayoutParams.MATCH_PARENT))
            } else {
                addView(
                    PadKey(context, button),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (i > 0) marginStart = dp(4)
                    },
                )
            }
        }
    }

    private fun buildMain(): View = if (store.liveHudEnabled) buildMainLive() else buildMainClassic()

    /** Live HUD copied from the game, then profession skills with dodge and swap, then the map. */
    private fun buildMainLive(): View = rows(
        0.22f to sectionLabel("LIVE FROM GAME  \u00b7  TAP A SKILL"),
        1.7f to newLiveHudView(),
        0.85f to row(Gw2PadLayouts.profession + listOf(Gw2PadLayouts.dodge, Gw2PadLayouts.swap)),
        2.1f to mapPlaceholder(compact = true),
    )

    private fun buildMainClassic(): View = rows(
        0.25f to sectionLabel("PROFESSION"),
        0.85f to row(Gw2PadLayouts.profession),
        0.25f to sectionLabel("SKILLS"),
        1.25f to skillBar(),
        2.7f to mapPlaceholder(compact = true),
    )

    private fun buildSkills(): View = rows(
        0.9f to row(Gw2PadLayouts.profession),
        1.1f to row(Gw2PadLayouts.weapon),
        1.1f to row(listOf(Gw2PadLayouts.heal) + Gw2PadLayouts.utilities + listOf(Gw2PadLayouts.elite)),
        1f to row(
            listOf(
                Gw2PadLayouts.swap, Gw2PadLayouts.dodge, Gw2PadLayouts.special,
                Gw2PadLayouts.nearestEnemy, Gw2PadLayouts.nearestAlly, Gw2PadLayouts.aboutFace,
            ),
        ),
        1f to row(Gw2PadLayouts.skillsExtra),
    )

    private fun buildWorld(): View = rows(
        *(
            Gw2PadLayouts.world.map { 1f to row(it) } +
                listOf(0.3f to sectionLabel("SQUAD MARKERS"), 0.8f to row(Gw2PadLayouts.squadMarkers))
            ).toTypedArray(),
    )

    private fun buildMounts(): View = rows(
        *(Gw2PadLayouts.mounts.map { 1f to row(it) } + listOf(0.6f to row(listOf(Gw2PadLayouts.autorun)))).toTypedArray(),
    )

    private fun buildChat(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(
            TextView(context).apply {
                text = "Enter opens chat in GW2. Type your message, then Enter to send."
                setTextColor(MUTED)
                typeface = Typeface.SERIF
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        addView(
            ExternalOnScreenKeyboardView(context, xServer),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    private fun buildBosses(): View {
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
        }
        val scroll = ScrollView(context).apply {
            background = panelFrame(STONE, BRONZE_DIM)
            addView(list)
        }
        val tick = object : Runnable {
            override fun run() {
                fillBossList(list)
                postDelayed(this, 1000)
            }
        }
        bossTicker = tick
        tick.run()
        return scroll
    }

    private fun fillBossList(list: LinearLayout) {
        list.removeAllViews()
        val now = Instant.now()
        val timeFormat = DateFormat.getTimeFormat(context)
        Gw2BossSchedule.upcoming(now, limit = 12).forEach { occ ->
            val until = Duration.between(now, occ.start)
            val upNow = until.isNegative
            val rowView = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
            }
            val clock = TextView(context).apply {
                text = timeFormat.format(Date(occ.start.toEpochMilli()))
                setTextColor(MUTED)
                typeface = Typeface.SERIF
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
            val name = TextView(context).apply {
                text = if (occ.boss.hardcore) "${occ.boss.name}  ★" else occ.boss.name
                setTextColor(if (occ.boss.hardcore) GOLD_TEXT else PARCHMENT)
                typeface = SERIF_BOLD
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            }
            val zone = TextView(context).apply {
                text = occ.boss.zone
                setTextColor(MUTED)
                typeface = Typeface.SERIF
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }
            val nameCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(name)
                addView(zone)
            }
            val countdown = TextView(context).apply {
                text = if (upNow) "Up now" else formatCountdown(until)
                setTextColor(if (upNow) TEAL_TEXT else GOLD_TEXT)
                typeface = SERIF_BOLD
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.END
            }
            rowView.addView(clock, LinearLayout.LayoutParams(dp(78), ViewGroup.LayoutParams.WRAP_CONTENT))
            rowView.addView(nameCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            rowView.addView(countdown, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            list.addView(rowView)
            list.addView(View(context).apply { setBackgroundColor(BRONZE_DIM) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        }
    }

    private fun formatCountdown(d: Duration): String {
        val total = d.seconds
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m ${s.toString().padStart(2, '0')}s"
    }

    private fun stopBossTicker() {
        bossTicker?.let { removeCallbacks(it) }
        bossTicker = null
    }

    /** Stand-in until the live map lands in a later build. */
    private fun mapPlaceholder(compact: Boolean): View {
        val box = FrameLayout(context).apply { background = mapFrame() }
        val label = TextView(context).apply {
            text = if (compact) "Live map coming in a later build" else "Live map coming in a later build\nYour position will show here"
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(90, 68, 36))
            typeface = Typeface.SERIF
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        box.addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val corner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf(Gw2PadLayouts.autorun, Gw2PadLayouts.mount, Gw2PadLayouts.fullMap).forEachIndexed { i, b ->
                addView(PadKey(context, b), LinearLayout.LayoutParams(dp(104), dp(44)).apply { if (i > 0) marginStart = dp(6) })
            }
        }
        box.addView(
            corner,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(dp(8), dp(8), dp(8), dp(8))
            },
        )
        return box
    }

    private fun sectionLabel(textValue: String): View = TextView(context).apply {
        text = textValue
        setTextColor(MUTED)
        typeface = Typeface.SERIF
        letterSpacing = 0.12f
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        gravity = Gravity.BOTTOM or Gravity.START
        setPadding(dp(2), 0, 0, 0)
    }

    /** Thin gold line between the weapon skills and the heal/utility skills. */
    private fun divider(): View = FrameLayout(context).apply {
        val line = View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(STONE_DARK, GOLD, STONE_DARK),
            )
        }
        addView(line, LayoutParams(dp(2), LayoutParams.MATCH_PARENT, Gravity.CENTER))
    }

    private fun rows(vararg weighted: Pair<Float, View>): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        weighted.forEachIndexed { i, (weight, view) ->
            addView(
                view,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, weight).apply {
                    if (i > 0) topMargin = dp(5)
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
                    if (i > 0) marginStart = dp(5)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = SERIF_BOLD
            maxLines = 2
            setPadding(dp(2), dp(2), dp(2), dp(2))
            refreshLook()
            setOnTouchListener { _, event -> handleTouch(event) }
        }

        fun refreshLook() {
            val (border, labelColor) = colorsFor(button.style)
            val bound = store.comboFor(button) != null
            background = slotFrame(if (store.editMode) EDIT_BLUE else border)
            setTextColor(labelColor)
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
                        status.text = "${button.label} isn't bound yet. See the gear menu."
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
            scaleX = if (pressed) 0.93f else 1f
            scaleY = if (pressed) 0.93f else 1f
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
            actionButton(if (store.liveHudEnabled) "Live HUD on Main tab: ON" else "Live HUD on Main tab: OFF") {
                store.liveHudEnabled = !store.liveHudEnabled
                refreshAll()
                showSettings()
            },
        )
        panel.addView(
            actionButton(if (store.coverHudOnTop) "Hide HUD on top screen: ON" else "Hide HUD on top screen: OFF") {
                store.coverHudOnTop = !store.coverHudOnTop
                showSettings()
            },
        )
        panel.addView(actionButton("Adjust live HUD area") { showHudCalibration() })
        panel.addView(
            actionButton("Reset all button changes") {
                store.clearOverrides()
                status.text = "Button changes reset"
                refreshAll()
                hideOverlay()
            },
        )
        panel.addView(
            info(
                "Dimmed buttons have no key yet (mounts, zoom, markers and so on). Bind them in GW2 under " +
                    "Options > Control Options, save your binds, then press \"Load newest binds\". If a button " +
                    "still stays dim, turn on edit mode, tap it and pick the matching action.",
            ),
        )
        panel.addView(actionButton("Close") { hideOverlay() })
        showOverlay(panel)
    }

    /** Nudge the four edges of the copied area (and the orb gap) until the skill bar fits exactly. */
    private fun showHudCalibration() {
        store.liveHudEnabled = true
        showTab(Tab.MAIN)
        val panel = panel("Adjust live HUD area")
        panel.addView(
            info(
                "Move the edges until the copy starts at the left edge of skill 1 and ends at the right edge " +
                    "of the elite skill, with the health orb in the middle. Then set the orb gap so the " +
                    "highlight lines up with each skill when you tap it.",
            ),
        )
        val preview = newLiveHudView()
        panel.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(130)).apply { bottomMargin = dp(8) })
        val readout = info("")
        fun refreshReadout() {
            val a = store.hudArea
            readout.let { (it as TextView).text = "Left ${pct(a.left)}  \u00b7  Right ${pct(a.right)}  \u00b7  Top ${pct(a.top)}  \u00b7  Bottom ${pct(a.bottom)}  \u00b7  Orb gap ${pct(store.hudOrbGap)}" }
        }
        fun nudge(change: (Gw2BindingStore.HudArea) -> Gw2BindingStore.HudArea) {
            val next = change(store.hudArea)
            if (next.right - next.left >= 0.05f && next.bottom - next.top >= 0.03f &&
                next.left >= 0f && next.top >= 0f && next.right <= 1f && next.bottom <= 1f
            ) {
                store.hudArea = next
            }
            refreshReadout()
        }
        val step = 0.004f
        panel.addView(nudgeRow("Left edge", { nudge { it.copy(left = it.left - step) } }, { nudge { it.copy(left = it.left + step) } }))
        panel.addView(nudgeRow("Right edge", { nudge { it.copy(right = it.right - step) } }, { nudge { it.copy(right = it.right + step) } }))
        panel.addView(nudgeRow("Top edge", { nudge { it.copy(top = it.top - step) } }, { nudge { it.copy(top = it.top + step) } }))
        panel.addView(nudgeRow("Bottom edge", { nudge { it.copy(bottom = it.bottom - step) } }, { nudge { it.copy(bottom = it.bottom + step) } }))
        panel.addView(
            nudgeRow(
                "Orb gap",
                { store.hudOrbGap = (store.hudOrbGap - 0.005f).coerceAtLeast(0f); refreshReadout() },
                { store.hudOrbGap = (store.hudOrbGap + 0.005f).coerceAtMost(0.5f); refreshReadout() },
            ),
        )
        panel.addView(readout)
        refreshReadout()
        panel.addView(
            actionButton("Reset to default area") {
                store.resetHudArea()
                refreshReadout()
            },
        )
        panel.addView(
            actionButton("Done") {
                liveHudViews.remove(preview)
                hideOverlay()
                updateHudCapture()
            },
        )
        showOverlay(panel)
        updateHudCapture()
    }

    private fun pct(v: Float): String = "${(v * 1000).toInt() / 10f}%"

    private fun nudgeRow(label: String, onLess: () -> Unit, onMore: () -> Unit): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            TextView(context).apply {
                text = label
                setTextColor(PARCHMENT)
                typeface = Typeface.SERIF
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        listOf("\u2212" to onLess, "+" to onMore).forEach { (symbol, action) ->
            addView(
                TextView(context).apply {
                    text = symbol
                    gravity = Gravity.CENTER
                    setTextColor(GOLD_TEXT)
                    typeface = SERIF_BOLD
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                    background = panelFrame(STONE, BRONZE_DIM)
                    setOnClickListener { action() }
                },
                LinearLayout.LayoutParams(dp(64), dp(44)).apply { marginStart = dp(6) },
            )
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        }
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
                setTextColor(GOLD_TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = SERIF_BOLD
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) },
        )
    }

    private fun info(textValue: String): View = TextView(context).apply {
        text = textValue
        setTextColor(MUTED)
        typeface = Typeface.SERIF
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(0, dp(4), 0, dp(8))
    }

    private fun actionButton(label: String, onClick: () -> Unit): View = TextView(context).apply {
        text = label
        setTextColor(PARCHMENT)
        typeface = Typeface.SERIF
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), 0, dp(14), 0)
        minHeight = dp(48)
        background = panelFrame(STONE, BRONZE_DIM)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(6)
        }
        setOnClickListener { onClick() }
    }

    private fun showOverlay(panel: LinearLayout) {
        overlay.removeAllViews()
        val scroll = ScrollView(context).apply {
            background = panelFrame(Color.rgb(24, 21, 16), GOLD, radiusDp = 6, strokeDp = 2)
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
        hudCapture.stop()
        heldFromHud.values.forEach { sender.release(it) }
        heldFromHud.clear()
        stopBossTicker()
        sender.releaseAll()
        super.onDetachedFromWindow()
    }

    // ---------- styling ----------

    private fun colorsFor(style: Gw2PadStyle): Pair<Int, Int> = when (style) {
        Gw2PadStyle.GOLD -> BRONZE to PARCHMENT
        Gw2PadStyle.TEAL -> Color.rgb(47, 107, 92) to TEAL_TEXT
        Gw2PadStyle.GRAY -> Color.rgb(84, 74, 60) to Color.rgb(214, 198, 160)
        Gw2PadStyle.ELITE -> GOLD to GOLD_TEXT
        Gw2PadStyle.HEAL -> Color.rgb(138, 58, 46) to Color.rgb(232, 160, 140)
    }

    /** Square skill-slot look: colored outer border, dark gap, thin inner bronze bevel. */
    private fun slotFrame(border: Int): Drawable {
        val outer = GradientDrawable().apply {
            cornerRadius = dp(3).toFloat()
            setColor(SLOT_FILL)
            setStroke(dp(1).coerceAtLeast(1), border)
        }
        val inner = GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(dp(1).coerceAtLeast(1), BRONZE_DIM)
        }
        return LayerDrawable(arrayOf<Drawable>(outer, inner)).apply {
            val inset = dp(3)
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    /** Selected tab: warm panel with a gold rim and a gold underline. */
    private fun tabOnFrame(): Drawable {
        val base = panelFrame(Color.argb(220, 44, 34, 21), GOLD)
        val underline = GradientDrawable().apply { setColor(GOLD) }
        return LayerDrawable(arrayOf<Drawable>(base, underline)).apply {
            setLayerInset(1, dp(6), dp(36), dp(6), dp(2))
        }
    }

    private fun mapFrame(): Drawable {
        val parchment = GradientDrawable().apply {
            cornerRadius = dp(4).toFloat()
            setColor(Color.rgb(205, 185, 140))
            setStroke(dp(2), BRONZE)
        }
        val inner = GradientDrawable().apply {
            cornerRadius = dp(3).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(dp(2), STONE_DARK)
        }
        return LayerDrawable(arrayOf<Drawable>(parchment, inner)).apply {
            setLayerInset(1, dp(2), dp(2), dp(2), dp(2))
        }
    }

    private fun panelFrame(fill: Int, stroke: Int, radiusDp: Int = 4, strokeDp: Int = 1) = GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        setStroke(dp(strokeDp).coerceAtLeast(1), stroke)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private val SERIF_BOLD: Typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        private val STONE_DARK = Color.rgb(20, 17, 13)
        // Tabs, panels and slots are partly see-through so the stone texture shows behind them.
        private val STONE = Color.argb(150, 20, 18, 14)
        private val SLOT_FILL = Color.argb(185, 18, 16, 12)
        private val BRONZE = Color.rgb(107, 82, 48)
        private val BRONZE_DIM = Color.rgb(61, 47, 27)
        private val GOLD = Color.rgb(201, 154, 62)
        private val GOLD_TEXT = Color.rgb(244, 213, 138)
        private val PARCHMENT = Color.rgb(232, 220, 192)
        private val MUTED = Color.rgb(140, 122, 88)
        private val TEAL_TEXT = Color.rgb(143, 209, 189)
        private val EDIT_BLUE = Color.rgb(133, 183, 235)
    }
}
