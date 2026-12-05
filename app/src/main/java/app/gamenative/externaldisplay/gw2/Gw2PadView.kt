package app.gamenative.externaldisplay.gw2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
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
 *
 * Main tab: less-used buttons along the top, skill buttons in thumb-reach columns on the
 * left and right, and the live map in the middle with profession skills under it.
 * Buttons show a drawn symbol with their name; mount buttons show the mount's picture.
 */
@SuppressLint("ViewConstructor")
class Gw2PadView(
    context: Context,
    private val xServer: XServer,
    containerRootProvider: () -> File?,
    /** The top screen's game view, used for screenshots. */
    private val gameViewProvider: () -> View?,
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

    // ---------- live map ----------
    private val mapData = Gw2MapData(context)
    private var mapView: Gw2MapView? = null
    private var latestMumble: Gw2MumbleState? = null
    private val mumbleReader = Gw2MumbleReader(context) { state ->
        latestMumble = state
        mapView?.update(state)
    }

    // ---------- mount pictures ----------
    private val mountIcons = Gw2MountIcons(context)
    private val mountKeys = mutableListOf<PadKey>()

    init {
        background = Gw2Texture.drawable(resources)
        mountIcons.onLoaded = { mountKeys.forEach { it.invalidate() } }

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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mumbleReader.start()
    }

    override fun onDetachedFromWindow() {
        mumbleReader.stop()
        mapData.shutdown()
        mountIcons.shutdown()
        stopBossTicker()
        sender.releaseAll()
        super.onDetachedFromWindow()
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
        mountKeys.clear()
        mapView = null
        val view = when (tab) {
            Tab.MAIN -> buildMain()
            Tab.SKILLS -> buildSkills()
            Tab.MAP -> buildMapPanel(compact = false)
            Tab.WORLD -> buildWorld()
            Tab.MOUNTS -> buildMounts()
            Tab.BOSSES -> buildBosses()
            Tab.CHAT -> buildChat()
        }
        content.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /**
     * Top: less-used buttons. Middle: weapon skills + dodge on the left, heal/utility/elite +
     * swap on the right (both in thumb reach), the live map in between with F1-F5 under it.
     */
    private fun buildMain(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(
            row(
                listOf(
                    Gw2PadLayouts.actionCam, Gw2PadLayouts.mount, Gw2PadLayouts.autorun, Gw2PadLayouts.special, Gw2PadLayouts.interact,
                    Gw2PadLayouts.inventory, Gw2PadLayouts.hero, Gw2PadLayouts.fullMap,
                ),
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.62f),
        )
        val middle = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                grid(
                    listOf(
                        listOf(Gw2PadLayouts.weapon[0], Gw2PadLayouts.weapon[1]),
                        listOf(Gw2PadLayouts.weapon[2], Gw2PadLayouts.weapon[3]),
                        listOf(Gw2PadLayouts.weapon[4], Gw2PadLayouts.dodge),
                    ),
                ),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.05f),
            )
            val center = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(buildMapPanel(compact = true), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f))
                addView(
                    row(Gw2PadLayouts.profession),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.85f).apply { topMargin = dp(6) },
                )
            }
            addView(
                center,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.9f).apply {
                    marginStart = dp(7)
                    marginEnd = dp(7)
                },
            )
            addView(
                grid(
                    listOf(
                        listOf(Gw2PadLayouts.heal, Gw2PadLayouts.utilities[0]),
                        listOf(Gw2PadLayouts.utilities[1], Gw2PadLayouts.utilities[2]),
                        listOf(Gw2PadLayouts.elite, Gw2PadLayouts.swap),
                    ),
                ),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.05f),
            )
        }
        addView(middle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3.6f).apply { topMargin = dp(7) })
    }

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

    /** Live map in a bronze frame, with zoom and recenter buttons on its right edge. */
    private fun buildMapPanel(compact: Boolean): View {
        val frame = FrameLayout(context).apply { background = mapFrame() }
        val map = Gw2MapView(context, mapData)
        map.update(latestMumble)
        mapView = map
        val inset = dp(3)
        frame.addView(map, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(inset, inset, inset, inset) })
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val size = if (compact) dp(34) else dp(44)
            listOf<Pair<String, () -> Unit>>(
                "+" to { map.zoomBy(0.7f) },
                "−" to { map.zoomBy(1.43f) },
                "◎" to { map.recenter() },
            ).forEachIndexed { i, (symbol, action) ->
                addView(
                    TextView(context).apply {
                        text = symbol
                        gravity = Gravity.CENTER
                        setTextColor(GOLD_TEXT)
                        typeface = SERIF_BOLD
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 16f else 19f)
                        background = panelFrame(Color.argb(215, 20, 17, 13), BRONZE)
                        setOnClickListener { action() }
                    },
                    LinearLayout.LayoutParams(size, size).apply { if (i > 0) topMargin = dp(5) },
                )
            }
        }
        frame.addView(
            controls,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP).apply {
                setMargins(dp(7), dp(7), dp(7), dp(7))
            },
        )
        if (!compact) {
            frame.addView(
                PadKey(context, Gw2PadLayouts.fullMap),
                LayoutParams(dp(110), dp(52), Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) },
            )
        }
        return frame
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

    private fun sectionLabel(textValue: String): View = TextView(context).apply {
        text = textValue
        setTextColor(MUTED)
        typeface = Typeface.SERIF
        letterSpacing = 0.12f
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        gravity = Gravity.BOTTOM or Gravity.START
        setPadding(dp(2), 0, 0, 0)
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

    /** Equal-sized rows of buttons, used for the skill columns on the Main tab. */
    private fun grid(rowsOfButtons: List<List<Gw2PadButton>>): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        rowsOfButtons.forEachIndexed { i, buttons ->
            addView(
                row(buttons),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { if (i > 0) topMargin = dp(6) },
            )
        }
    }

    // ---------- buttons ----------

    /** A pad button: drawn symbol (or mount picture) above its name, in a skill-slot frame. */
    @SuppressLint("ClickableViewAccessibility")
    private inner class PadKey(ctx: Context, private val button: Gw2PadButton) : View(ctx) {
        private var pressedCombo: Gw2KeyCombo? = null
        private val symbol = Gw2Icons.symbolFor(button.id)
        private val isMount = button.id.startsWith("mount_") && button.id != "mount_toggle"
        private var labelColor = PARCHMENT
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = SERIF_BOLD
            textAlign = Paint.Align.CENTER
        }
        private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val imageRect = RectF()

        init {
            if (isMount) mountKeys += this
            refreshLook()
            setOnTouchListener { _, event -> handleTouch(event) }
        }

        fun refreshLook() {
            val (border, color) = colorsFor(button.style)
            labelColor = color
            background = slotFrame(if (store.editMode) EDIT_BLUE else border)
            alpha = if (button.id == SCREENSHOT_ID || store.comboFor(button) != null) 1f else 0.45f
            contentDescription = button.label
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val sd = resources.displayMetrics.scaledDensity
            val label = if (store.isOverridden(button)) "${button.label} *" else button.label

            // Label: one line, shrunk to fit the button's width.
            labelPaint.color = labelColor
            labelPaint.textSize = 12f * sd
            val maxW = w - dp(8)
            while (labelPaint.measureText(label) > maxW && labelPaint.textSize > 8.5f * sd) labelPaint.textSize -= 0.5f * sd
            val shown = if (labelPaint.measureText(label) <= maxW) label else ellipsize(label, maxW)

            val textH = labelPaint.textSize * 1.25f
            val gap = dp(3)
            val iconSide = minOf(w * 0.62f, h - textH - gap - dp(8)).coerceAtLeast(0f)
            val blockH = iconSide + gap + textH
            val top = (h - blockH) / 2
            val cx = w / 2
            val iconCy = top + iconSide / 2

            val picture = if (isMount) mountIcons.iconFor(button.id) else null
            if (picture != null) {
                imageRect.set(cx - iconSide / 2, top, cx + iconSide / 2, top + iconSide)
                canvas.drawBitmap(picture, null as Rect?, imageRect, imagePaint)
            } else if (iconSide > dp(6)) {
                stroke.color = labelColor
                stroke.strokeWidth = (iconSide * 0.09f).coerceIn(dp(1).toFloat(), dp(3).toFloat())
                fill.color = labelColor
                Gw2Icons.draw(canvas, symbol, cx, iconCy, iconSide * 0.86f, stroke, fill)
            }
            canvas.drawText(shown, cx, top + iconSide + gap + labelPaint.textSize, labelPaint)
        }

        private fun ellipsize(text: String, maxW: Float): String {
            var end = text.length
            while (end > 1 && labelPaint.measureText(text, 0, end) + labelPaint.measureText("…") > maxW) end--
            return text.substring(0, end) + "…"
        }

        private fun handleTouch(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    isPressed = true
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (store.editMode) return true
                    if (button.id == SCREENSHOT_ID) return true
                    val combo = store.comboFor(button)
                    if (combo == null) {
                        status.text = "${button.label} isn't bound yet. See the gear menu."
                    } else {
                        sender.press(combo)
                        pressedCombo = combo
                        status.text = "${button.label}  ·  ${combo.describe()}"
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isPressed = false
                    pressedCombo?.let { sender.release(it) }
                    pressedCombo = null
                    if (store.editMode && event.actionMasked == MotionEvent.ACTION_UP) {
                        showActionPicker(button)
                    } else if (button.id == SCREENSHOT_ID && event.actionMasked == MotionEvent.ACTION_UP) {
                        takeScreenshot()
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
            info(
                "GW2 keeps keybinds per installation. To use these binds in the game, open GW2's Options > " +
                    "Control Options, press Load, and pick \"${Gw2BindingStore.GAME_BINDS_FILE_NAME}\".",
            ),
        )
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
            actionButton("Screenshot folder: ${store.screenshotFolder}") {
                val folders = Gw2Screenshot.FOLDERS
                store.screenshotFolder = folders[(folders.indexOf(store.screenshotFolder) + 1) % folders.size]
                showSettings()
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

    /** One picture of both screens: the game on top, this pad below. */
    private fun takeScreenshot() {
        status.text = "Taking screenshot\u2026"
        hideOverlay()
        // Let the press animation settle so the pad is captured as it normally looks.
        postDelayed({
            Gw2Screenshot.take(context, gameViewProvider(), this, store.screenshotFolder) { message ->
                status.text = message
            }
        }, 120)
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

    private fun mapFrame(): Drawable = GradientDrawable().apply {
        cornerRadius = dp(4).toFloat()
        setColor(STONE_DARK)
        setStroke(dp(2), BRONZE)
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
        private const val SCREENSHOT_ID = "screenshot"
    }
}
