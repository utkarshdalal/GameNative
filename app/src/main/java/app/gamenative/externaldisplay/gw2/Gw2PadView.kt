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
        MAIN("Main"), MENU("Menu"), MAP("Map"), WORLD("World"),
        MOUNTS("Mounts"), BOSSES("Bosses"), INPUT("Input"), WIKI("Wiki"),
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
        updateLoadingCover(state)
        if (currentTab == Tab.WIKI) post { wikiPanel?.refreshQuickLinks() }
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

    // ---------- loading cover ----------
    /** Shown until your character is in the world, and again on loading screens. */
    private val loadingCover = Gw2LoadingCover(
        context,
        mouseFactory = { mousePanel() },
        keyboardFactory = { ExternalOnScreenKeyboardView(context, xServer, keyHeightDp = 38) },
    )
    private var everInWorld = false
    private var coverDismissed = false
    private var lostWorldAt = 0L
    /** Set when you press the pad's Log out: the next blank stretch is character select, not travel. */
    private var loggingOut = false
    private val coverTicker = Runnable { updateLoadingCover(latestMumble) }

    private fun updateLoadingCover(state: Gw2MumbleState?) {
        removeCallbacks(coverTicker)
        if (state != null) {
            if (!everInWorld) status.text = "Binds: ${store.sourceLabel}"
            everInWorld = true
            coverDismissed = false
            loggingOut = false
            lostWorldAt = 0L
            if (loadingCover.visibility == View.VISIBLE) loadingCover.closeTools()
            loadingCover.visibility = View.GONE
            return
        }
        if (everInWorld && lostWorldAt == 0L) lostWorldAt = android.os.SystemClock.uptimeMillis()
        if (coverDismissed) {
            loadingCover.visibility = View.GONE
            return
        }
        // GW2 sends nothing on loading screens or at character select, so the pad goes by time:
        // a short gap is travel; a long one (or one right after the pad's Log out) is character select.
        val sinceLost = if (lostWorldAt == 0L) 0L else android.os.SystemClock.uptimeMillis() - lostWorldAt
        val atCharacterSelect = !everInWorld || loggingOut || sinceLost > CHARACTER_SELECT_AFTER_MS
        if (atCharacterSelect) {
            loadingCover.setText(
                "Waiting for your character",
                "Log in, then pick or create a character. Open Mouse or Keyboard below if you need them. " +
                    "The full pad opens once you're in the world.",
            )
        } else {
            loadingCover.setText("Travelling\u2026", "The pad comes back as soon as you arrive.")
            postDelayed(coverTicker, CHARACTER_SELECT_AFTER_MS - sinceLost + 50)
        }
        loadingCover.visibility = View.VISIBLE
        hideOverlay()
    }

    // ---------- mount pictures ----------
    private val mountIcons = Gw2MountIcons(context)
    private val mountKeys = mutableListOf<PadKey>()

    // ---------- vibration ----------
    private val vibrator: android.os.Vibrator? = try {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
        }
    } catch (e: Exception) {
        null
    }

    /** A short buzz for a tap, a firmer one when a hold kicks in. */
    private fun buzz(long: Boolean = false) {
        val level = store.vibration
        val v = vibrator ?: return
        if (level == 0 || !v.hasVibrator()) return
        val ms = (if (long) 28L else 12L) + level * 4L
        val amp = when (level) { 1 -> 70; 2 -> 150; else -> 255 }
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            v.vibrate(android.os.VibrationEffect.createOneShot(ms, if (v.hasAmplitudeControl()) amp else android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(ms)
        }
    }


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
                // Eight tabs share the width: shrink the text a little if a name doesn't fit.
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP)
                }
                setOnClickListener { showTab(tab) }
            }
            tabViews[tab] = view
            tabBar.addView(view, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(4) })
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

        addView(loadingCover, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        updateLoadingCover(null)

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
        wikiPanel?.destroy()
        wikiPanel = null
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
            Tab.MENU -> buildMenu()
            Tab.MAP -> buildMapPanel(compact = false)
            Tab.WORLD -> buildWorld()
            Tab.MOUNTS -> buildMounts()
            Tab.BOSSES -> buildBosses()
            Tab.INPUT -> buildInput()
            Tab.WIKI -> wiki()
        }
        content.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /**
     * Middle: weapon skills + dodge on the left, heal/utility/elite + swap on the right (both in
     * thumb reach), the live map filling the space between them with F1-F5 under it. Bottom: the
     * less-used buttons in a slim row.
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
                    buildMapPanel(compact = true),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f),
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
            row(
                listOf(
                    Gw2PadLayouts.actionCam, Gw2PadLayouts.mount, Gw2PadLayouts.autorun, Gw2PadLayouts.special, Gw2PadLayouts.interact,
                    Gw2PadLayouts.inventory, Gw2PadLayouts.hero, Gw2PadLayouts.fullMap,
                ),
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(6) },
        )
    }

    /** Menu tab: GW2's windows grouped by kind, each button showing the key it presses. */
    private fun buildMenu(): View = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                Gw2PadLayouts.menu.forEachIndexed { i, (title, items) ->
                    addView(
                        sectionHeader(title),
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = if (i == 0) 0 else dp(6) },
                    )
                    val padded = items + List(4 - items.size) { null }
                    addView(
                        LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            padded.forEachIndexed { k, item ->
                                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (k > 0) marginStart = dp(6) }
                                addView(if (item != null) PadKey(context, item) else View(context), lp)
                            }
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(74)).apply { topMargin = dp(3) },
                    )
                }
            },
        )
    }

    private fun buildWorld(): View = rows(
        *(
            Gw2PadLayouts.world.map { 1f to row(it) } +
                listOf(
                    1f to row(Gw2PadLayouts.targeting),
                    0.3f to sectionLabel("SQUAD MARKERS"),
                    0.8f to row(Gw2PadLayouts.squadMarkers),
                )
            ).toTypedArray(),
    )

    private fun buildMounts(): View = rows(
        *(Gw2PadLayouts.mounts.map { 1f to row(it) } + listOf(0.6f to row(listOf(Gw2PadLayouts.autorun)))).toTypedArray(),
    )

    // ---------- chat ----------

    private val chatPrefs = Gw2ChatPrefs(context)
    private val chatTyper = Gw2ChatTyper(xServer) { latestMumble }
    /** Index of the phrase being edited (-1 = a new one), or null when not editing. */
    private var editingPhrase: Int? = null
    private var editingText = ""
    private var phraseEditMode = false

    /** Input tab view: false = mouse, true = keyboard and chat. */
    private var chatKeyboard = false

    /**
     * Input tab, two views picked at the top:
     * - Mouse: a big trackpad and a big mouse (left/right click, scroll wheel).
     * - Keyboard and chat: chat channel, quick phrases in one sideways-scrolling row, and a
     *   compact keyboard. Editing a phrase swaps the channel and phrase rows for an edit box,
     *   and the keyboard then types into the phrase instead of the game.
     */
    private fun buildInput(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val editIdx = editingPhrase
        val showKeyboard = chatKeyboard || editIdx != null

        addView(
            segmented(listOf("Mouse", "Keyboard and chat"), if (showKeyboard) 1 else 0) { pick ->
                chatKeyboard = pick == 1
                if (pick == 0) editingPhrase = null
                refreshAll()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        if (!showKeyboard) {
            // ---- Mouse view: trackpad and mouse fill the tab ----
            addView(mousePanel(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
            // Cursor speed: - 1.0x +
            val speedLabel = TextView(context).apply {
                setTextColor(GOLD_TEXT)
                typeface = SERIF_BOLD
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                gravity = Gravity.CENTER
                text = speedText()
            }
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(sectionHeader("CURSOR SPEED"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(
                        smallChip("\u2212", false) {
                            chatPrefs.mouseSpeed = chatPrefs.mouseSpeed - 0.25f
                            speedLabel.text = speedText()
                        },
                        LinearLayout.LayoutParams(dp(52), dp(40)).apply { marginStart = dp(8) },
                    )
                    addView(speedLabel, LinearLayout.LayoutParams(dp(70), dp(40)))
                    addView(
                        smallChip("+", false) {
                            chatPrefs.mouseSpeed = chatPrefs.mouseSpeed + 0.25f
                            speedLabel.text = speedText()
                        },
                        LinearLayout.LayoutParams(dp(52), dp(40)),
                    )
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) },
            )
            return@apply
        }

        // ---- Keyboard and chat view ----
        val keyboard = ExternalOnScreenKeyboardView(context, xServer, keyHeightDp = 38)
        if (editIdx != null) {
            val box = TextView(context).apply {
                setTextColor(GOLD_TEXT)
                typeface = SERIF_BOLD
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, dp(10), 0)
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.START
                background = panelFrame(Color.rgb(15, 12, 8), GOLD)
                text = editingText + "\u258f"
            }
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(box, LinearLayout.LayoutParams(0, dp(40), 1f))
                    addView(smallChip("Save", true) { savePhrase() }, LinearLayout.LayoutParams(dp(62), dp(40)).apply { marginStart = dp(4) })
                    if (editIdx >= 0) {
                        addView(
                            smallChip("Delete", false) {
                                chatPrefs.phrases = chatPrefs.phrases.toMutableList().also { it.removeAt(editIdx) }
                                editingPhrase = null
                                refreshAll()
                            },
                            LinearLayout.LayoutParams(dp(62), dp(40)).apply { marginStart = dp(4) },
                        )
                    }
                    addView(
                        smallChip("Cancel", false) {
                            editingPhrase = null
                            refreshAll()
                        },
                        LinearLayout.LayoutParams(dp(62), dp(40)).apply { marginStart = dp(4) },
                    )
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) },
            )
            addView(info("Type the phrase below, then Save."))
            keyboard.localInput = { key ->
                when (key) {
                    is ExternalOnScreenKeyboardView.LocalKey.Text -> if (editingText.length < 120) editingText += key.text
                    ExternalOnScreenKeyboardView.LocalKey.Backspace -> editingText = editingText.dropLast(1)
                    ExternalOnScreenKeyboardView.LocalKey.Enter -> savePhrase()
                    ExternalOnScreenKeyboardView.LocalKey.Escape -> {
                        editingPhrase = null
                        refreshAll()
                    }
                }
                box.text = editingText + "\u258f"
            }
        } else {
            // Channel row.
            val channels = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            Gw2ChatPrefs.CHANNELS.forEach { (label, cmd) ->
                channels.addView(
                    smallChip(label, chatPrefs.channel == cmd) {
                        chatPrefs.channel = cmd
                        status.text = "Phrases go to: $label"
                        refreshAll()
                    },
                    LinearLayout.LayoutParams(0, dp(32), 1f).apply { setMargins(dp(2), 0, dp(2), 0) },
                )
            }
            addView(channels, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

            // Phrase header.
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(sectionHeader(if (phraseEditMode) "EDIT PHRASES" else "QUICK PHRASES"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(
                        smallChip("Send right away: " + if (chatPrefs.sendRightAway) "ON" else "OFF", chatPrefs.sendRightAway) {
                            chatPrefs.sendRightAway = !chatPrefs.sendRightAway
                            refreshAll()
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)).apply { marginStart = dp(6); marginEnd = dp(4) },
                    )
                    addView(
                        smallChip(if (phraseEditMode) "Done" else "Edit phrases", phraseEditMode) {
                            phraseEditMode = !phraseEditMode
                            status.text = if (phraseEditMode) "Tap a phrase to change it, or + New phrase" else "Phrases saved"
                            refreshAll()
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)),
                    )
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) },
            )

            // Phrases: one row, swipe sideways for more.
            val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            val items = chatPrefs.phrases.mapIndexed { i, p -> i to p } + if (phraseEditMode) listOf(-1 to "+ New phrase") else emptyList()
            items.forEach { (i, phrase) ->
                strip.addView(
                    phraseChip(if (phraseEditMode && i >= 0) "$phrase  \u270e" else phrase, phraseEditMode) {
                        if (phraseEditMode) {
                            editingPhrase = i
                            editingText = if (i >= 0) phrase else ""
                            status.text = "Type the phrase, then Save"
                            refreshAll()
                        } else {
                            postPhrase(phrase)
                        }
                    }.apply {
                        (this as TextView).maxLines = 1
                        setPadding(dp(14), 0, dp(14), 0)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply { marginEnd = dp(5) },
                )
            }
            addView(
                android.widget.HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(strip)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) },
            )
        }
        // Keyboard at the bottom; any spare space stays above it.
        addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        addView(keyboard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
    }

    /** Trackpad on the left, big mouse on the right. */
    private fun mousePanel(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(
            Gw2TrackpadView(context, xServer, { chatPrefs.mouseSpeed }) { status.text = it }.apply { background = panelFrame(Color.rgb(16, 13, 9), BRONZE_DIM, 8) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.55f),
        )
        addView(
            Gw2MouseView(context, xServer) { label -> status.text = label; buzz() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(8) },
        )
    }

    private fun speedText(): String =
        String.format(java.util.Locale.US, "%.2f", chatPrefs.mouseSpeed).trimEnd('0').trimEnd('.') + "\u00d7"

    private fun savePhrase() {
        val idx = editingPhrase ?: return
        val text = editingText.trim()
        val list = chatPrefs.phrases.toMutableList()
        if (text.isNotEmpty()) {
            if (idx >= 0 && idx < list.size) list[idx] = text else list += text
            chatPrefs.phrases = list
            status.text = "Saved phrase: $text"
        }
        editingPhrase = null
        refreshAll()
    }

    private fun postPhrase(phrase: String) {
        val cmd = chatPrefs.channel
        if (cmd == "/w") {
            // A whisper needs a name: type "/w , phrase" and leave the cursor after "/w ".
            status.text = "Opening chat\u2026"
            chatTyper.post("/w , $phrase", send = false, cursorAt = 3) { status.text = it }
            return
        }
        status.text = "Opening chat\u2026"
        chatTyper.post("$cmd $phrase", send = chatPrefs.sendRightAway) { status.text = it }
    }

    private fun smallChip(label: String, on: Boolean, onClick: () -> Unit): View = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(if (on) GOLD_TEXT else PARCHMENT)
        typeface = SERIF_BOLD
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setPadding(dp(8), 0, dp(8), 0)
        background = panelFrame(if (on) Color.rgb(74, 58, 30) else STONE, if (on) GOLD else BRONZE_DIM)
        setOnClickListener {
            buzz()
            onClick()
        }
    }

    private fun phraseChip(label: String, editing: Boolean, onClick: () -> Unit): View = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setTextColor(if (editing) Color.rgb(181, 212, 244) else Color.rgb(143, 209, 189))
        typeface = SERIF_BOLD
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setPadding(dp(4), 0, dp(4), 0)
        background = panelFrame(STONE, if (editing) EDIT_BLUE else Color.rgb(61, 107, 96))
        setOnClickListener {
            buzz()
            onClick()
        }
    }

    // ---------- wiki ----------

    private var wikiPanel: Gw2WikiPanel? = null

    private fun wiki(): View = wikiPanel ?: Gw2WikiPanel(context, xServer) { wikiQuickLinks() }.also { wikiPanel = it }.also { it.refreshQuickLinks() }

    /** Quick links that follow you in game: this map, this area, your profession, your mount. */
    private fun wikiQuickLinks(): List<Pair<String, String>> {
        val state = latestMumble ?: return listOf("Wiki home" to "Main Page")
        val links = mutableListOf<Pair<String, String>>()
        val map = mapData.mapInfo(state.mapId)
        if (map != null) {
            links += "This map: ${map.name}" to map.name
            val (x, y) = Gw2MapData.continentPosition(state, map)
            map.areaAt(x, y)?.let { links += "This area: $it" to it }
        }
        Gw2WikiPanel.professionName(state.profession)?.let { links += "My profession: $it" to it }
        Gw2WikiPanel.mountName(state.mountIndex)?.let { links += "My mount: $it" to it }
        return links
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

    /** Gold section title with a thin rule running to the right edge. */
    private fun sectionHeader(title: String): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2), dp(4), 0, dp(4))
        addView(
            TextView(context).apply {
                text = title
                setTextColor(GOLD)
                typeface = Typeface.SERIF
                letterSpacing = 0.12f
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            },
        )
        addView(
            View(context).apply { setBackgroundColor(Color.rgb(61, 47, 27)) },
            LinearLayout.LayoutParams(0, dp(1), 1f).apply { marginStart = dp(8) },
        )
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
        private val showKeyHint = Gw2PadLayouts.menu.any { (_, items) -> items.any { it.id == button.id } }
        private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
            color = MUTED
        }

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
            val label = when {
                store.isOverridden(button) -> "${button.label} *"
                else -> button.label
            }

            // Label: one line, shrunk to fit the button's width.
            labelPaint.color = labelColor
            labelPaint.textSize = 12f * sd
            val maxW = w - dp(8)
            while (labelPaint.measureText(label) > maxW && labelPaint.textSize > 8.5f * sd) labelPaint.textSize -= 0.5f * sd
            val shown = if (labelPaint.measureText(label) <= maxW) label else ellipsize(label, maxW)

            // Menu buttons also show the key they press, small, under the name.
            val keyHint = if (showKeyHint) {
                when (button.id) {
                    SCREENSHOT_ID -> "both screens"
                    else -> store.comboFor(button)?.describe() ?: "not bound"
                }
            } else {
                null
            }
            hintPaint.textSize = 9.5f * sd
            val hintH = if (keyHint != null) hintPaint.textSize * 1.3f else 0f

            val textH = labelPaint.textSize * 1.25f
            val gap = dp(3)
            val iconSide = minOf(w * 0.62f, h - textH - hintH - gap - dp(8)).coerceAtLeast(0f)
            val blockH = iconSide + gap + textH + hintH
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
            if (keyHint != null) {
                var hint = keyHint
                if (hintPaint.measureText(hint) > maxW) hint = ellipsize(hint, maxW)
                canvas.drawText(hint, cx, top + iconSide + gap + textH + hintPaint.textSize, hintPaint)
            }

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
                    buzz()
                    if (store.editMode) return true
                    if (button.id == SCREENSHOT_ID) return true
                    val combo = store.comboFor(button)
                    if (combo == null) {
                        status.text = "${button.label} isn't bound yet. See the gear menu."
                    } else {
                        sender.press(combo)
                        pressedCombo = combo
                        if (button.id == "menu_logout") loggingOut = true
                        status.text = "${button.label}  \u00b7  sent ${combo.describe()}  \u00b7  ${store.comboSource(button)}"
                        if (isMount) checkMountAfterTap()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isPressed = false
                    pressedCombo?.let { sender.release(it) }
                    pressedCombo = null
                    val up = event.actionMasked == MotionEvent.ACTION_UP
                    if (store.editMode && up) {
                        showActionPicker(button)
                    } else if (button.id == SCREENSHOT_ID && up) {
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

    /**
     * Settings page: a title bar with Close, then grouped cards (Keybinds, Buttons, Feel, Capture,
     * Help). Each row is a name, a short explanation, and its control on the right.
     */
    private fun showSettings() {
        // Rebuilding after a change keeps the page where it was instead of jumping to the top.
        val keepY = if (settingsShowing && overlay.visibility == View.VISIBLE) overlayScroll?.scrollY ?: 0 else 0
        val page = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        page.addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(
                    TextView(context).apply {
                        text = "Settings"
                        setTextColor(GOLD_TEXT)
                        typeface = SERIF_BOLD
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
                addView(settingsButton("Close") { hideOverlay() })
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) },
        )

        // Keybinds.
        page.addView(sectionHeader("KEYBINDS"))
        page.addView(
            settingsCard(
                settingsRow(
                    "Using: ${store.sourceLabel}",
                    "${store.binds.size} actions",
                    TextView(context).apply {
                        text = "\u25cf active"
                        setTextColor(Color.rgb(151, 196, 89))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    },
                ),
                settingsRow(
                    "Load the newest binds saved in GW2",
                    "Use this after changing keys in GW2's Control Options",
                    settingsButton("Load") {
                        status.text = store.loadNewestFromGame()
                        refreshAll()
                        showSettings()
                    },
                ),
                settingsRow(
                    "Install a keybind file from Download",
                    "Copies the newest GW2 .xml from your Download folder into GW2",
                    settingsButton("Install") {
                        status.text = store.installFromDownloads()
                        refreshAll()
                        showSettings()
                    },
                ),
                settingsRow(
                    "Go back to built-in binds",
                    "Your v4 controller file, built into the pad",
                    settingsButton("Use built-in") {
                        status.text = store.useBuiltIn()
                        refreshAll()
                        showSettings()
                    },
                ),
            ),
        )

        // Buttons.
        page.addView(sectionHeader("BUTTONS"))
        page.addView(
            settingsCard(
                settingsRow(
                    "Edit buttons",
                    "Tap any button to change its action or set exact keys",
                    switchView(store.editMode) {
                        store.editMode = it
                        status.text = if (it) "Edit mode: tap any button to change what it does" else "Edit mode off"
                        refreshAll()
                        if (it) hideOverlay() else showSettings()
                    },
                ),
                settingsRow(
                    "Reset all button changes",
                    "Puts every button back to its default action",
                    settingsButton("Reset", danger = true) {
                        store.clearOverrides()
                        status.text = "Button changes reset"
                        refreshAll()
                        showSettings()
                    },
                ),
            ),
        )

        // Feel.
        page.addView(sectionHeader("FEEL"))
        page.addView(
            settingsCard(
                settingsRow(
                    "Vibration",
                    null,
                    segmented(listOf("Off", "Light", "Medium", "Strong"), store.vibration) {
                        store.vibration = it
                        buzz()
                        showSettings()
                    },
                ),
            ),
        )

        // Capture.
        page.addView(sectionHeader("CAPTURE"))
        page.addView(
            settingsCard(
                settingsRow(
                    "Screenshot folder",
                    store.screenshotFolder,
                    settingsButton("Change") { showFolderPicker() },
                ),
            ),
        )

        // Help.
        page.addView(sectionHeader("HELP"))
        page.addView(
            settingsCard(
                helpItem(
                    "Using these binds in GW2",
                    "GW2 keeps keybinds per install. In GW2 open Options > Control Options, press Load, and pick " +
                        "\"${Gw2BindingStore.GAME_BINDS_FILE_NAME}\".",
                ),
                helpItem(
                    "Binding the mount buttons",
                    "Each mount sends Ctrl+Alt+1 to 9 (Raptor 1, Springer 2, Skimmer 3, Jackal 4, Griffon 5, " +
                        "Roller Beetle 6, Warclaw 7, Skyscale 8, Siege Turtle 9). In GW2's Control Options, click a " +
                        "mount's key slot, then tap that mount on the pad. A mount that doesn't come out is marked " +
                        "LOCKED until you ride it.",
                ),
                helpItem(
                    "A button sends the wrong thing",
                    "Turn on Edit buttons, tap the button, then \"Set exact keys\" and pick the keys GW2 shows for " +
                        "that action. Dimmed buttons have no key yet.",
                ),
                helpItem(
                    "Chat phrases don't type",
                    "The pad only types once GW2 says the chat box is open, so letters never trigger skills. " +
                        "Make sure Enter opens chat in GW2.",
                ),
            ),
        )
        showOverlay(page)
        settingsShowing = true
        overlayScroll?.let { sc -> sc.post { sc.scrollTo(0, keepY) } }
    }

    /** Pick where screenshots go; the current folder is ticked. */
    private fun showFolderPicker() {
        val page = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        page.addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(
                    TextView(context).apply {
                        text = "Screenshot folder"
                        setTextColor(GOLD_TEXT)
                        typeface = SERIF_BOLD
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
                addView(settingsButton("Back") { showSettings() })
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) },
        )
        val rows = Gw2Screenshot.FOLDERS.map { folder ->
            val on = folder == store.screenshotFolder
            settingsRow(
                folder,
                if (on) "Screenshots go here now" else null,
                TextView(context).apply {
                    text = if (on) "\u2714" else ""
                    setTextColor(GOLD_TEXT)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                },
            ).apply {
                setOnClickListener {
                    buzz()
                    store.screenshotFolder = folder
                    status.text = "Screenshots go to $folder"
                    showSettings()
                }
            }
        }
        page.addView(settingsCard(*rows.toTypedArray()))
        page.addView(
            info(
                "If Android won't let GameNative add files to that folder, screenshots go to " +
                    "Android/media/app.gamenative.gw2pad/GW2 Pad instead. They still show up in your gallery.",
            ),
        )
        showOverlay(page)
    }

    private fun settingsCard(vararg rows: View): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(2), dp(12), dp(2))
        background = panelFrame(STONE, Color.rgb(61, 47, 27), radiusDp = 8)
        rows.forEachIndexed { i, row ->
            if (i > 0) addView(View(context).apply { setBackgroundColor(Color.rgb(42, 33, 20)) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            addView(row)
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
    }

    private fun settingsRow(title: String, subtitle: String?, control: View?): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(9), 0, dp(9))
        addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = title
                        setTextColor(PARCHMENT)
                        typeface = Typeface.SERIF
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    },
                )
                if (subtitle != null) {
                    addView(
                        TextView(context).apply {
                            text = subtitle
                            setTextColor(MUTED)
                            typeface = Typeface.SERIF
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            setPadding(0, dp(2), 0, 0)
                        },
                    )
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (control != null) {
            addView(control, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        }
    }

    private fun settingsButton(label: String, danger: Boolean = false, onClick: () -> Unit): View = TextView(context).apply {
        text = label
        setTextColor(if (danger) Color.rgb(240, 149, 149) else PARCHMENT)
        typeface = SERIF_BOLD
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        gravity = Gravity.CENTER
        minWidth = dp(64)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = panelFrame(Color.rgb(34, 27, 17), if (danger) Color.rgb(163, 45, 45) else BRONZE_DIM, radiusDp = 6, strokeDp = 2)
        setOnClickListener {
            buzz()
            onClick()
        }
    }

    /** On/off switch drawn in the pad's bronze and gold. */
    private fun switchView(on: Boolean, onChange: (Boolean) -> Unit): View = object : View(context) {
        private val track = Paint(Paint.ANTI_ALIAS_FLAG)
        private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(dp(48), dp(28))
        override fun onDraw(canvas: Canvas) {
            val h = height.toFloat()
            track.color = if (on) Color.rgb(107, 82, 48) else Color.rgb(61, 47, 27)
            canvas.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, track)
            knob.color = if (on) GOLD_TEXT else MUTED
            val r = h / 2 - dp(3)
            canvas.drawCircle(if (on) width - h / 2 else h / 2, h / 2, r, knob)
        }
    }.apply {
        setOnClickListener {
            buzz()
            onChange(!on)
        }
    }

    /** A row of options where exactly one is picked. */
    private fun segmented(options: List<String>, selected: Int, onPick: (Int) -> Unit): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        background = panelFrame(Color.rgb(28, 25, 18), BRONZE_DIM, radiusDp = 6, strokeDp = 2)
        setPadding(dp(2), dp(2), dp(2), dp(2))
        options.forEachIndexed { i, label ->
            addView(
                TextView(context).apply {
                    text = label
                    setTextColor(if (i == selected) GOLD_TEXT else PARCHMENT)
                    typeface = if (i == selected) SERIF_BOLD else Typeface.SERIF
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    gravity = Gravity.CENTER
                    setPadding(dp(9), dp(6), dp(9), dp(6))
                    if (i == selected) background = panelFrame(Color.rgb(74, 58, 30), Color.rgb(74, 58, 30), radiusDp = 4)
                    setOnClickListener { onPick(i) }
                },
            )
        }
    }

    /** A help tip: tap the title to show or hide the text under it. */
    private fun helpItem(title: String, body: String): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(8), 0, dp(8))
        val text = TextView(context).apply {
            this.text = body
            setTextColor(Color.rgb(180, 178, 169))
            typeface = Typeface.SERIF
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(0f, 1.15f)
            setPadding(dp(14), dp(5), 0, 0)
            visibility = View.GONE
        }
        val head = TextView(context).apply {
            this.text = "\u25b8  $title"
            setTextColor(PARCHMENT)
            typeface = Typeface.SERIF
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setOnClickListener {
                val open = text.visibility != View.VISIBLE
                text.visibility = if (open) View.VISIBLE else View.GONE
                this.text = (if (open) "\u25be  " else "\u25b8  ") + title
            }
        }
        addView(head)
        addView(text)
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

    private var overlayScroll: ScrollView? = null
    private var settingsShowing = false

    private fun showOverlay(panel: LinearLayout) {
        settingsShowing = false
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
        overlayScroll = scroll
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
        /** A blank stretch longer than this is treated as character select rather than a loading screen. */
        private const val CHARACTER_SELECT_AFTER_MS = 25_000L
    }
}
