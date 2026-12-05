package app.gamenative.externaldisplay.gw2

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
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
 * left and right, and the live map in the middle with profession skills under it. Skill
 * buttons can show their slot live from the game (icon, cooldown sweep, seconds left).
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

    // ---------- live map ----------
    private val mapData = Gw2MapData(context)
    private var mapView: Gw2MapView? = null
    private var latestMumble: Gw2MumbleState? = null
    private val mumbleReader = Gw2MumbleReader(context) { state ->
        latestMumble = state
        mapView?.update(state)
        if (state != null && state.profession != 0) {
            if (state.profession != currentProfession) {
                currentProfession = state.profession
                skillCatalog.forgetNames()
                skillKeys.forEach { it.skillName = null; it.refreshLook() }
            }
            skillCatalog.ensure(state.profession)
        }
    }

    // ---------- skill names ----------
    private var currentProfession = 0
    private val skillCatalog = Gw2SkillCatalog(context).apply { onReady = { recogniseSkills() } }
    private val slotScratch = Rect()
    private val recogniseTick = object : Runnable {
        override fun run() {
            recogniseSkills()
            postDelayed(this, RECOGNISE_INTERVAL_MS)
        }
    }

    /** Match each skill button's live icon against the profession's skills and update its name. */
    private fun recogniseSkills() {
        val frame = latestSkillFrame ?: return
        if (!store.showSkillNames || !skillCatalog.isReady) return
        val profCount = store.profSlotCount(currentProfession)
        skillKeys.forEach { key ->
            val group = Gw2PadLayouts.groupOfSlot(key.slot) ?: return@forEach
            if (!Gw2HudCapture.slotInFrame(key.slot, frame, store.hudOrbGap, profCount, slotScratch)) return@forEach
            val name = skillCatalog.recognise(key.buttonId, group, frame.bitmap, slotScratch)
            if (name != key.skillName) {
                key.skillName = name
                key.invalidate()
            }
        }
    }

    // ---------- live skill icons ----------
    private var latestSkillFrame: Gw2HudFrame? = null
    private val skillKeys = mutableListOf<PadKey>()
    private var calibrationPreview: Gw2SkillBarPreview? = null
    private var lastHudProblem: String? = null
    private val hudCapture = Gw2HudCapture(
        sourceProvider = hudSourceProvider,
        store = store,
        onFrame = { frame ->
            val first = latestSkillFrame == null
            latestSkillFrame = frame
            if (first) skillKeys.forEach { it.refreshLook() }
            skillKeys.forEach { it.invalidate() }
            calibrationPreview?.showFrame(frame)
        },
        onProblem = { problem ->
            if (problem != null && latestSkillFrame != null) {
                latestSkillFrame = null
                skillKeys.forEach { it.refreshLook() }
            }
            lastHudProblem = problem
            calibrationPreview?.showMessage(problem)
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mumbleReader.start()
        updateHudCapture()
        post(recogniseTick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(recogniseTick)
        mumbleReader.stop()
        hudCapture.stop()
        mapData.shutdown()
        skillCatalog.shutdown()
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
        skillKeys.clear()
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
        updateHudCapture()
    }

    /** Copy the skill bar only while skill buttons that show it are on screen. */
    private fun updateHudCapture() {
        val wanted = store.liveSkillIcons && (skillKeys.isNotEmpty() || calibrationPreview != null) && isAttachedToWindow
        if (wanted) hudCapture.start() else hudCapture.stop()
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
                    Gw2PadLayouts.mount, Gw2PadLayouts.autorun, Gw2PadLayouts.special, Gw2PadLayouts.interact,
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
                LayoutParams(dp(110), dp(44), Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) },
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

    @SuppressLint("ClickableViewAccessibility")
    private inner class PadKey(ctx: Context, private val button: Gw2PadButton) : TextView(ctx) {
        private var pressedCombo: Gw2KeyCombo? = null
        val slot = Gw2PadLayouts.slotIndexOf(button)
        val buttonId: String get() = button.id
        /** Recognised name of the skill currently in this slot, if known. */
        var skillName: String? = null
        private val srcRect = Rect()
        private val dstRect = RectF()
        private val iconPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val nameBg = Paint().apply { color = Color.argb(190, 12, 10, 8) }
        private val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = PARCHMENT
            typeface = SERIF_BOLD
            textAlign = Paint.Align.CENTER
        }

        init {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = SERIF_BOLD
            maxLines = 2
            setPadding(dp(2), dp(2), dp(2), dp(2))
            if (slot >= 0) skillKeys += this
            refreshLook()
            setOnTouchListener { _, event -> handleTouch(event) }
        }

        private fun showsLiveIcon(): Boolean {
            val frame = latestSkillFrame ?: return false
            return slot >= 0 && store.liveSkillIcons &&
                Gw2HudCapture.slotInFrame(slot, frame, store.hudOrbGap, store.profSlotCount(currentProfession), srcRect)
        }

        fun refreshLook() {
            val (border, labelColor) = colorsFor(button.style)
            val bound = store.comboFor(button) != null
            background = slotFrame(if (store.editMode) EDIT_BLUE else border)
            setTextColor(labelColor)
            alpha = if (bound) 1f else 0.45f
            // With a live icon the game's own picture says what the skill is; no label needed.
            text = when {
                showsLiveIcon() && !store.editMode -> ""
                store.isOverridden(button) -> "${button.label} *"
                else -> button.label
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val frame = latestSkillFrame
            if (frame == null || store.editMode || !showsLiveIcon()) return
            // showsLiveIcon() filled srcRect with this slot's place in the copy.
            val inset = dp(5).toFloat()
            val side = minOf(width, height) - inset * 2
            val left = (width - side) / 2
            val top = (height - side) / 2
            dstRect.set(left, top, left + side, top + side)
            canvas.drawBitmap(frame.bitmap, srcRect, dstRect, iconPaint)

            val name = skillName
            if (name != null && store.showSkillNames) {
                // Name strip across the bottom of the button, shrunk to fit on one line.
                val sd = resources.displayMetrics.scaledDensity
                namePaint.textSize = 11f * sd
                val maxW = width - dp(6).toFloat()
                while (namePaint.measureText(name) > maxW && namePaint.textSize > 8f * sd) {
                    namePaint.textSize -= 0.5f * sd
                }
                val shown = if (namePaint.measureText(name) <= maxW) name else ellipsize(name, maxW)
                val stripH = namePaint.textSize * 1.5f
                canvas.drawRect(dp(3).toFloat(), height - dp(3) - stripH, width - dp(3).toFloat(), height - dp(3).toFloat(), nameBg)
                canvas.drawText(shown, width / 2f, height - dp(3) - stripH * 0.3f, namePaint)
            }
        }

        private fun ellipsize(text: String, maxW: Float): String {
            var end = text.length
            while (end > 1 && namePaint.measureText(text, 0, end) + namePaint.measureText("…") > maxW) end--
            return text.substring(0, end) + "…"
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
            actionButton(if (store.liveSkillIcons) "Live skill icons and cooldowns: ON" else "Live skill icons and cooldowns: OFF") {
                store.liveSkillIcons = !store.liveSkillIcons
                latestSkillFrame = null
                refreshAll()
                showSettings()
            },
        )
        panel.addView(
            actionButton(if (store.showSkillNames) "Skill names on buttons: ON" else "Skill names on buttons: OFF") {
                store.showSkillNames = !store.showSkillNames
                refreshAll()
                showSettings()
            },
        )
        panel.addView(actionButton("Line up skill bar (skills 1 to elite)") { showSkillBarCalibration(profBar = false) })
        panel.addView(actionButton("Line up profession skills (F1 to F5)") { showSkillBarCalibration(profBar = true) })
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

    /** Nudge the area the skill icons are copied from until each blue box sits on one skill. */
    private fun showSkillBarCalibration(profBar: Boolean) {
        store.liveSkillIcons = true
        val panel = panel(if (profBar) "Line up profession skills" else "Line up skill bar")
        panel.addView(
            info(
                if (profBar) {
                    "Keep GW2's HUD visible. Move the edges until the box covers your F skills, from the left " +
                        "edge of F1 to the right edge of the last one. Then set how many F skills you have."
                } else {
                    "Keep GW2's skill bar visible. Move the edges until the picture starts at the left edge of " +
                        "skill 1 and ends at the right edge of the elite skill, with the health orb in the middle. " +
                        "Then change the orb gap until each blue box sits on one skill."
                },
            ),
        )
        val preview = Gw2SkillBarPreview(context, store) { store.profSlotCount(currentProfession) }
        lastHudProblem?.let { preview.showMessage(it) }
        latestSkillFrame?.let { preview.showFrame(it) }
        calibrationPreview = preview
        panel.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120)).apply { bottomMargin = dp(8) })
        val readout = TextView(context).apply {
            setTextColor(MUTED)
            typeface = Typeface.SERIF
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(8))
        }
        fun area() = if (profBar) store.profArea else store.hudArea
        fun refreshReadout() {
            val a = area()
            val extra = if (profBar) "F skills ${store.profSlotCount(currentProfession)}" else "Orb gap ${pct(store.hudOrbGap)}"
            readout.text = "Left ${pct(a.left)}  ·  Right ${pct(a.right)}  ·  Top ${pct(a.top)}  ·  " +
                "Bottom ${pct(a.bottom)}  ·  $extra"
            preview.invalidate()
            skillCatalog.forgetNames()
        }
        fun nudge(change: (Gw2BindingStore.HudArea) -> Gw2BindingStore.HudArea) {
            val next = change(area())
            if (next.right - next.left >= 0.02f && next.bottom - next.top >= 0.02f &&
                next.left >= 0f && next.top >= 0f && next.right <= 1f && next.bottom <= 1f
            ) {
                if (profBar) store.profArea = next else store.hudArea = next
            }
            refreshReadout()
        }
        val step = 0.003f
        panel.addView(nudgeRow("Left edge", { nudge { it.copy(left = it.left - step) } }, { nudge { it.copy(left = it.left + step) } }))
        panel.addView(nudgeRow("Right edge", { nudge { it.copy(right = it.right - step) } }, { nudge { it.copy(right = it.right + step) } }))
        panel.addView(nudgeRow("Top edge", { nudge { it.copy(top = it.top - step) } }, { nudge { it.copy(top = it.top + step) } }))
        panel.addView(nudgeRow("Bottom edge", { nudge { it.copy(bottom = it.bottom - step) } }, { nudge { it.copy(bottom = it.bottom + step) } }))
        if (profBar) {
            panel.addView(
                nudgeRow(
                    "Number of F skills",
                    {
                        store.profSlotCountSetting = (store.profSlotCount(currentProfession) - 1).coerceAtLeast(1)
                        refreshReadout()
                    },
                    {
                        store.profSlotCountSetting = (store.profSlotCount(currentProfession) + 1).coerceAtMost(5)
                        refreshReadout()
                    },
                ),
            )
        } else {
            panel.addView(
                nudgeRow(
                    "Orb gap",
                    { store.hudOrbGap = (store.hudOrbGap - 0.005f).coerceAtLeast(0f); refreshReadout() },
                    { store.hudOrbGap = (store.hudOrbGap + 0.005f).coerceAtMost(0.5f); refreshReadout() },
                ),
            )
        }
        panel.addView(readout)
        refreshReadout()
        panel.addView(
            actionButton("Reset to default") {
                if (profBar) store.resetProfArea() else store.resetHudArea()
                refreshReadout()
            },
        )
        panel.addView(
            actionButton("Done") {
                calibrationPreview = null
                hideOverlay()
                refreshAll()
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
        listOf("−" to onLess, "+" to onMore).forEach { (symbol, action) ->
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
        if (calibrationPreview != null) {
            calibrationPreview = null
            updateHudCapture()
        }
    }

    private fun refreshAll() = showTab(currentTab)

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
        private const val RECOGNISE_INTERVAL_MS = 500L
    }
}
