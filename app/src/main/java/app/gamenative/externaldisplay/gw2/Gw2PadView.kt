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
        state?.characterName?.let {
            if (it != latestMumble?.characterName) {
                characterLevel = vitalsLayout.level(it).takeIf { lv -> lv > 0 }
                orbView?.maxHealth = vitalsLayout.maxHealth(it)
            }
            levelLookup.onCharacter(it)
            xpView?.characterName = it
            xpView?.level = characterLevel
        }
        val mountChanged = latestMumble?.mountIndex != state?.mountIndex
        latestMumble = state
        mapView?.update(state)
        if (mountChanged) {
            // Whatever mount shows up in-game is clearly unlocked.
            Gw2PadLayouts.MOUNT_INDEX.entries.firstOrNull { it.value != 0 && it.value == state?.mountIndex }?.let {
                if (store.isMountLocked(it.key)) store.setMountLocked(it.key, false)
            }
            mountKeys.forEach { it.invalidate() }
        }
    }

    // ---------- health, endurance, experience ----------
    private val vitalsLayout = Gw2VitalsLayout(context)
    private var orbView: Gw2HealthOrbView? = null
    private var xpView: Gw2XpBarView? = null
    private var latestVitals = Gw2Vitals()
    private var characterLevel: Int? = null
    private val vitalsReader = Gw2VitalsReader(gameViewProvider, vitalsLayout, {
        val si = xServer.screenInfo
        if (si.width <= 0 || si.height <= 0) null
        else xServer.pointer.x.toFloat() / si.width to xServer.pointer.y.toFloat() / si.height
    }) { v ->
        latestVitals = v
        orbView?.setVitals(v)
        xpView?.setXp(v.xp)
    }
    private val levelLookup = Gw2CharacterLevel(vitalsLayout) { name, level, problem ->
        if (level != null) {
            vitalsLayout.setLevel(name, level)
            if (name == latestMumble?.characterName) {
                characterLevel = level
                xpView?.level = level
            }
        } else if (problem != null) {
            status.text = problem
        }
    }

    // ---------- mount pictures ----------
    private val mountIcons = Gw2MountIcons(context)
    private val mountKeys = mutableListOf<PadKey>()

    init {
        vitalsReader.onLevelUp = {
            val name = latestMumble?.characterName
            val lv = characterLevel
            if (name != null && lv != null && lv < 80) {
                characterLevel = lv + 1
                vitalsLayout.setLevel(name, lv + 1)
                xpView?.level = lv + 1
                status.text = "Level up! Now level ${lv + 1}"
            }
        }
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
        vitalsReader.start()
    }

    override fun onDetachedFromWindow() {
        mumbleReader.stop()
        vitalsReader.stop()
        levelLookup.shutdown()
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
        orbView = null
        xpView = null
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
     * Middle: weapon skills + dodge on the left, heal/utility/elite + swap on the right (both in
     * thumb reach). Between them, a small health orb with the endurance halves on top, the live map
     * as the main piece, and F1-F5 under it. Below: the XP bar, then the less-used buttons in a
     * slimmer row along the bottom edge.
     */
    private fun buildMain(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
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
                addView(
                    Gw2HealthOrbView(context).also {
                        orbView = it
                        it.maxHealth = latestMumble?.characterName?.let { n -> vitalsLayout.maxHealth(n) } ?: 0
                        it.setVitals(latestVitals)
                        it.setOnLongClickListener { showVitalsLineUp(); true }
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.85f),
                )
                addView(
                    buildMapPanel(compact = true),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f).apply { topMargin = dp(4) },
                )
                addView(
                    row(Gw2PadLayouts.profession),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.8f).apply { topMargin = dp(6) },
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
        addView(middle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(
            Gw2XpBarView(context).also {
                xpView = it
                it.characterName = latestMumble?.characterName ?: ""
                it.level = characterLevel
                it.setXp(latestVitals.xp)
                it.setOnLongClickListener { showVitalsLineUp(); true }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)).apply { topMargin = dp(7) },
        )
        addView(
            row(
                listOf(
                    Gw2PadLayouts.actionCam, Gw2PadLayouts.mount, Gw2PadLayouts.autorun, Gw2PadLayouts.special, Gw2PadLayouts.interact,
                    Gw2PadLayouts.inventory, Gw2PadLayouts.hero, Gw2PadLayouts.fullMap,
                ),
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(6) },
        )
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

            if (isMount) {
                val expected = Gw2PadLayouts.MOUNT_INDEX[button.id]
                if (expected != null && latestMumble?.mountIndex == expected) {
                    // The mount you're riding right now: bright gold ring.
                    stroke.color = GOLD_TEXT
                    stroke.strokeWidth = dp(3).toFloat()
                    canvas.drawRoundRect(dp(2).toFloat(), dp(2).toFloat(), w - dp(2), h - dp(2), dp(5).toFloat(), dp(5).toFloat(), stroke)
                } else if (store.isMountLocked(button.id)) {
                    // Didn't come out last time: darken it and stamp LOCKED across it.
                    fill.color = Color.argb(150, 0, 0, 0)
                    canvas.drawRect(0f, 0f, w, h, fill)
                    labelPaint.color = Color.rgb(214, 96, 80)
                    labelPaint.textSize = 13f * sd
                    canvas.drawText("LOCKED", cx, iconCy + labelPaint.textSize / 3, labelPaint)
                }
            }
        }

        /**
         * A mount tap sends the key; about 1.8 s later MumbleLink says whether the character is
         * on that mount. If not, the mount is locked (or can't be used here) and the button says so.
         */
        private fun checkMountAfterTap() {
            val expected = Gw2PadLayouts.MOUNT_INDEX[button.id] ?: return
            val before = latestMumble ?: return // no live game data, nothing to judge with
            if (before.mountIndex == expected) return // already on it: this tap dismounts
            postDelayed({
                val now = latestMumble ?: return@postDelayed
                if (now.mountIndex == expected) {
                    store.setMountLocked(button.id, false)
                    status.text = "${button.label}: mounted"
                } else {
                    store.setMountLocked(button.id, true)
                    val key = store.comboFor(button)?.describe() ?: "its key"
                    status.text = "${button.label}: locked, can't mount here, or $key isn't bound in GW2 yet"
                }
                invalidate()
            }, MOUNT_CHECK_MS)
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
                        status.text = "${button.label}  ·  sent ${combo.describe()}  ·  ${store.comboSource(button)}"
                        if (isMount) checkMountAfterTap()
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
            actionButton("Line up health, endurance and XP reading") { showVitalsLineUp() },
        )
        panel.addView(
            actionButton(
                if (vitalsLayout.apiKey.isBlank()) "GW2 API key (for your level): paste from clipboard"
                else "GW2 API key: set (tap to paste a new one)",
            ) {
                val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
                if (clip.isNullOrBlank() || clip.length < 40) {
                    status.text = "Copy your API key first (account.arena.net > Applications, with \"characters\" ticked)"
                } else {
                    vitalsLayout.apiKey = clip
                    levelLookup.forceRefresh()
                    latestMumble?.characterName?.let { levelLookup.onCharacter(it) }
                    status.text = "API key saved. Your level shows on the XP bar."
                }
                showSettings()
            },
        )
        if (vitalsLayout.apiKey.isNotBlank()) {
            panel.addView(
                actionButton("Remove API key") {
                    vitalsLayout.apiKey = ""
                    characterLevel = null
                    xpView?.level = null
                    showSettings()
                },
            )
        }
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
        panel.addView(
            info(
                "Mounts tab: each mount sends Ctrl+Alt+1 to 9 (Raptor 1, Springer 2, Skimmer 3, Jackal 4, " +
                    "Griffon 5, Roller Beetle 6, Warclaw 7, Skyscale 8, Siege Turtle 9). In GW2's Control " +
                    "Options, click the key slot for a mount, then tap that mount here to bind it. A mount " +
                    "that doesn't come out is marked LOCKED; it clears as soon as you ride it.",
            ),
        )
        panel.addView(
            info(
                "If any button sends the wrong thing: turn on edit mode, tap the button, then \"Set exact keys\" " +
                    "and pick the same keys GW2 shows for that action.",
            ),
        )
        panel.addView(actionButton("Close") { hideOverlay() })
        showOverlay(panel)
    }

    /**
     * Line up where the pad reads health, endurance and XP: shows what it sees on the top screen
     * with guides drawn over it, and buttons to move the guides.
     */
    private fun showVitalsLineUp() {
        val panel = panel("Line up health and XP")
        panel.addView(
            info(
                "Keep GW2's own health orb and XP bar visible: the pad reads them and draws its own. " +
                    "With full health, press \"Find the orb\". Then nudge until the red circle sits on the " +
                    "orb, the gold ring on the endurance ring, and the blue line on the XP bar.",
            ),
        )
        val preview = object : View(context) {
            private val img = Paint(Paint.FILTER_BITMAP_FLAG)
            private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat() }
            private val dst = RectF()
            override fun onDraw(canvas: Canvas) {
                canvas.drawColor(Color.rgb(10, 9, 7))
                val bmp = vitalsReader.lastCapture
                val area = vitalsReader.lastCaptureArea
                val (sw, sh) = vitalsReader.lastSurfaceSize
                if (bmp == null || area == null || sw == 0) {
                    guide.color = MUTED
                    return
                }
                val k = minOf(width.toFloat() / area.width(), height.toFloat() / area.height())
                val ox = (width - area.width() * k) / 2
                val oy = (height - area.height() * k) / 2
                dst.set(ox, oy, ox + area.width() * k, oy + area.height() * k)
                canvas.drawBitmap(bmp, null as Rect?, dst, img)
                fun sx(x: Float) = ox + (x - area.left) * k
                fun sy(y: Float) = oy + (y - area.top) * k
                val cx = sx(vitalsLayout.orbX * sw)
                val cy = sy(vitalsLayout.orbY * sh)
                val rr = vitalsLayout.orbR * sh * k
                guide.color = Color.rgb(255, 80, 70)
                canvas.drawCircle(cx, cy, rr, guide)
                guide.color = Color.rgb(255, 210, 90)
                canvas.drawCircle(cx, cy, rr * 1.15f, guide)
                guide.color = Color.rgb(110, 190, 255)
                val y = sy(vitalsLayout.xpY * sh)
                canvas.drawLine(sx((0.5f - vitalsLayout.xpHalfWidth) * sw), y, sx((0.5f + vitalsLayout.xpHalfWidth) * sw), y, guide)
            }
        }
        panel.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)).apply { bottomMargin = dp(6) })
        val readout = info("")
        panel.addView(readout)
        val ticker = object : Runnable {
            override fun run() {
                if (!preview.isAttachedToWindow) return
                val v = latestVitals
                fun pct(f: Float?) = f?.let { "${(it * 100).toInt()}%" } ?: "\u2014"
                (readout as TextView).text = "Reading now:  health ${pct(v.health)}  \u00b7  " +
                    (if (vitalsReader.learnedRing) "dodge 1 ${pct(v.enduranceLeft)}  \u00b7  dodge 2 ${pct(v.enduranceRight)}"
                    else "endurance: dodge twice to teach it") + "  \u00b7  XP ${pct(v.xp)}"
                preview.invalidate()
                preview.postDelayed(this, 250)
            }
        }
        preview.post(ticker)

        fun nudgeRow(vararg items: Pair<String, () -> Unit>): View = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            items.forEach { (label, action) ->
                addView(
                    TextView(context).apply {
                        text = label
                        gravity = Gravity.CENTER
                        setTextColor(PARCHMENT)
                        typeface = SERIF_BOLD
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        background = panelFrame(STONE, BRONZE_DIM)
                        setOnClickListener {
                            action()
                            vitalsReader.relearn()
                            preview.invalidate()
                        }
                    },
                    LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) },
                )
            }
        }
        val step = 0.003f
        panel.addView(
            actionButton("Find the orb (have full health)") {
                status.text = "Looking for the health orb\u2026"
                vitalsReader.findOrb { ok ->
                    status.text = if (ok) "Found the orb. Check the guides." else "Couldn't find it. Is GW2's HUD showing? Nudge it by hand."
                    preview.invalidate()
                }
            },
        )
        val who = latestMumble?.characterName?.takeIf { it.isNotBlank() }
        if (who != null) {
            val maxNow = vitalsLayout.maxHealth(who)
            panel.addView(
                actionButton(
                    if (maxNow > 0) "Max health for $who: ${String.format(java.util.Locale.US, "%,d", maxNow)} (change)"
                    else "Set max health for $who (shows real numbers)",
                ) {
                    showNumberPad("Max health for $who", maxNow, "Open GW2's Hero panel (H) and copy the Health number.") { v ->
                        vitalsLayout.setMaxHealth(who, v)
                        orbView?.maxHealth = v
                        showVitalsLineUp()
                    }
                },
            )
            val lvNow = vitalsLayout.level(who)
            panel.addView(
                actionButton(if (lvNow > 0) "Level for $who: $lvNow (change)" else "Set level for $who") {
                    showNumberPad("Level for $who", lvNow, "It goes up by itself each time the XP bar fills.") { v ->
                        val lv = v.coerceIn(1, 80)
                        vitalsLayout.setLevel(who, lv)
                        characterLevel = lv
                        xpView?.level = lv
                        showVitalsLineUp()
                    }
                },
            )
        } else {
            panel.addView(info("Log in to a character to set its max health and level."))
        }
        panel.addView(sectionLabel("HEALTH ORB"))
        panel.addView(
            nudgeRow(
                "\u2190" to { vitalsLayout.orbX -= step },
                "\u2192" to { vitalsLayout.orbX += step },
                "\u2191" to { vitalsLayout.orbY -= step },
                "\u2193" to { vitalsLayout.orbY += step },
                "Smaller" to { vitalsLayout.orbR = (vitalsLayout.orbR - 0.002f).coerceAtLeast(0.01f) },
                "Bigger" to { vitalsLayout.orbR = (vitalsLayout.orbR + 0.002f).coerceAtMost(0.2f) },
            ),
        )
        panel.addView(sectionLabel("XP BAR"))
        panel.addView(
            nudgeRow(
                "\u2191" to { vitalsLayout.xpY = (vitalsLayout.xpY - 0.002f).coerceAtLeast(0.5f) },
                "\u2193" to { vitalsLayout.xpY = (vitalsLayout.xpY + 0.002f).coerceAtMost(0.999f) },
                "Narrower" to { vitalsLayout.xpHalfWidth = (vitalsLayout.xpHalfWidth - 0.004f).coerceAtLeast(0.05f) },
                "Wider" to { vitalsLayout.xpHalfWidth = (vitalsLayout.xpHalfWidth + 0.004f).coerceAtMost(0.5f) },
            ),
        )
        panel.addView(
            actionButton("Reset guides") {
                vitalsLayout.reset()
                vitalsReader.relearn()
                preview.invalidate()
            },
        )
        panel.addView(actionButton("Done") { hideOverlay() })
        showOverlay(panel)
    }

    /** A big-button number pad for typing a value on the pad itself. */
    private fun showNumberPad(title: String, initial: Int, hint: String, onSave: (Int) -> Unit) {
        var value = if (initial > 0) initial.toString() else ""
        val panel = panel(title)
        panel.addView(info(hint))
        val display = TextView(context).apply {
            setTextColor(GOLD_TEXT)
            typeface = SERIF_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(8))
        }
        fun show() {
            display.text = if (value.isEmpty()) "\u2014" else String.format(java.util.Locale.US, "%,d", value.toLong())
        }
        panel.addView(display)
        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("Clear", "0", "\u232b")).forEach { keys ->
            panel.addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    keys.forEach { k ->
                        addView(
                            TextView(context).apply {
                                text = k
                                gravity = Gravity.CENTER
                                setTextColor(PARCHMENT)
                                typeface = SERIF_BOLD
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                                background = panelFrame(STONE, BRONZE_DIM)
                                setOnClickListener {
                                    value = when (k) {
                                        "Clear" -> ""
                                        "\u232b" -> value.dropLast(1)
                                        else -> if (value.length < 7) (value + k).trimStart('0') else value
                                    }
                                    show()
                                }
                            },
                            LinearLayout.LayoutParams(0, dp(50), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) },
                        )
                    }
                },
            )
        }
        panel.addView(View(context), LinearLayout.LayoutParams(1, dp(6)))
        panel.addView(
            actionButton("Save") {
                val v = value.toIntOrNull() ?: 0
                if (v > 0) onSave(v) else hideOverlay()
            },
        )
        panel.addView(actionButton("Cancel") { showVitalsLineUp() })
        show()
        showOverlay(panel)
    }

    private fun showActionPicker(button: Gw2PadButton) {
        val panel = panel("${button.label}: choose an action")
        val now = store.customCombo(button)?.let { "your custom key ${it.describe()}" }
            ?: (store.actionFor(button) + (store.comboFor(button)?.let { "  ·  ${it.describe()}" } ?: ""))
        panel.addView(info("Now: $now"))
        panel.addView(actionButton("Set exact keys for this button\u2026") { showKeyEditor(button) })
        panel.addView(
            actionButton("Reset to default (${button.action})") {
                store.setOverride(button, null)
                store.setCustomCombo(button, null)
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

    /**
     * Pick the exact keys a button sends: Ctrl / Shift / Alt toggles plus one key.
     * Saved on the device and used before anything from a binds file.
     */
    private fun showKeyEditor(button: Gw2PadButton) {
        val start = store.customCombo(button) ?: store.comboFor(button)
        var ctrl = start?.ctrl ?: false
        var shift = start?.shift ?: false
        var alt = start?.alt ?: false
        var key: com.winlator.xserver.XKeycode? = start?.key

        val panel = panel("${button.label}: exact keys")
        val preview = TextView(context).apply {
            setTextColor(GOLD_TEXT)
            typeface = SERIF_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(10))
        }
        val modViews = mutableListOf<Pair<TextView, () -> Boolean>>()
        val keyViews = mutableListOf<Pair<TextView, com.winlator.xserver.XKeycode>>()

        fun refresh() {
            val k = key
            preview.text = if (k == null) "Pick a key" else Gw2KeyCombo(k, shift = shift, ctrl = ctrl, alt = alt).describe()
            modViews.forEach { (v, on) -> v.background = panelFrame(if (on()) Color.rgb(74, 58, 30) else STONE, if (on()) GOLD else BRONZE_DIM) }
            keyViews.forEach { (v, kc) -> v.background = panelFrame(if (kc == key) Color.rgb(74, 58, 30) else STONE, if (kc == key) GOLD else BRONZE_DIM) }
        }

        fun chip(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
            text = label
            setTextColor(PARCHMENT)
            typeface = SERIF_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            minHeight = dp(42)
            setOnClickListener { onClick(); refresh() }
        }

        fun chipRow(chips: List<TextView>): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            chips.forEach { addView(it, LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }
            // Pad short rows so every chip keeps the same width.
            repeat(KEYS_PER_ROW - chips.size) { addView(View(context), LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }
        }

        panel.addView(preview)
        val mods = listOf(
            chip("Ctrl") { ctrl = !ctrl } to { ctrl },
            chip("Shift") { shift = !shift } to { shift },
            chip("Alt") { alt = !alt } to { alt },
        )
        modViews += mods
        panel.addView(chipRow(mods.map { it.first }))

        EDITOR_KEYS.chunked(KEYS_PER_ROW).forEach { rowKeys ->
            val chips = rowKeys.map { (label, kc) -> chip(label) { key = kc }.also { keyViews += it to kc } }
            panel.addView(chipRow(chips))
        }

        panel.addView(View(context), LinearLayout.LayoutParams(1, dp(8)))
        panel.addView(
            actionButton("Save") {
                val k = key ?: return@actionButton
                val combo = Gw2KeyCombo(k, shift = shift, ctrl = ctrl, alt = alt)
                store.setCustomCombo(button, combo)
                status.text = "${button.label} now sends ${combo.describe()}"
                hideOverlay()
                refreshAll()
            },
        )
        panel.addView(
            actionButton("Remove custom key") {
                store.setCustomCombo(button, null)
                status.text = "${button.label} uses its binds-file key again"
                hideOverlay()
                refreshAll()
            },
        )
        panel.addView(actionButton("Cancel") { hideOverlay() })
        refresh()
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
        private const val MOUNT_CHECK_MS = 1800L
        private const val KEYS_PER_ROW = 8
        private val EDITOR_KEYS: List<Pair<String, com.winlator.xserver.XKeycode>> = buildList {
            fun k(label: String, name: String) = add(label to com.winlator.xserver.XKeycode.valueOf(name))
            (1..12).forEach { k("F$it", "KEY_F$it") }
            (1..9).forEach { k("$it", "KEY_$it") }
            k("0", "KEY_0")
            ('A'..'Z').forEach { k("$it", "KEY_$it") }
            k("Space", "KEY_SPACE"); k("Tab", "KEY_TAB"); k("Enter", "KEY_ENTER"); k("Esc", "KEY_ESC")
            k("Bksp", "KEY_BKSP"); k("Del", "KEY_DEL"); k("Ins", "KEY_INSERT"); k("Home", "KEY_HOME")
            k("End", "KEY_END"); k("PgUp", "KEY_PRIOR"); k("PgDn", "KEY_NEXT"); k("\u2191", "KEY_UP")
            k("\u2193", "KEY_DOWN"); k("\u2190", "KEY_LEFT"); k("\u2192", "KEY_RIGHT"); k("`", "KEY_GRAVE")
            k("-", "KEY_MINUS"); k("=", "KEY_EQUAL"); k("[", "KEY_BRACKET_LEFT"); k("]", "KEY_BRACKET_RIGHT")
            k(";", "KEY_SEMICOLON"); k("'", "KEY_APOSTROPHE"); k(",", "KEY_COMMA"); k(".", "KEY_PERIOD")
            k("/", "KEY_SLASH"); k("\\", "KEY_BACKSLASH"); k("Num 0", "KEY_KP_0"); k("Num 1", "KEY_KP_1")
            k("Num 2", "KEY_KP_2"); k("Num 3", "KEY_KP_3"); k("Num 4", "KEY_KP_4"); k("Num 5", "KEY_KP_5")
            k("Num 6", "KEY_KP_6"); k("Num 7", "KEY_KP_7"); k("Num 8", "KEY_KP_8"); k("Num 9", "KEY_KP_9")
            k("PrtSc", "KEY_PRTSCN")
        }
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
