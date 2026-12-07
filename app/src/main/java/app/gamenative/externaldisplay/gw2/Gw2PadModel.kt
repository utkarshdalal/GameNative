package app.gamenative.externaldisplay.gw2

import android.content.Context
import com.winlator.xserver.XKeycode
import com.winlator.xserver.XServer
import timber.log.Timber
import java.io.File

enum class Gw2PadStyle { GOLD, TEAL, GRAY, ELITE, HEAL }

/** A button on the pad. [action] is the GW2 action name exactly as it appears in the binds file. */
data class Gw2PadButton(
    val id: String,
    val label: String,
    val action: String,
    val style: Gw2PadStyle,
)

object Gw2PadLayouts {
    /** Mount names in Ctrl+Alt+1..9 order. */
    val MOUNT_ORDER = listOf("Raptor", "Springer", "Skimmer", "Jackal", "Griffon", "Roller Beetle", "Warclaw", "Skyscale", "Siege Turtle")

    private fun b(id: String, label: String, action: String, style: Gw2PadStyle) =
        Gw2PadButton(id, label, action, style)

    val profession = (1..5).map { b("prof$it", "F$it", "Profession Skill $it", Gw2PadStyle.TEAL) }
    val weapon = (1..5).map { b("weapon$it", "Skill $it", "Weapon Skill $it", Gw2PadStyle.GOLD) }

    val heal = b("heal", "Heal", "Healing Skill", Gw2PadStyle.HEAL)
    val utilities = (1..3).map { b("utility$it", "Utility $it", "Utility Skill $it", Gw2PadStyle.GOLD) }
    val elite = b("elite", "Elite", "Elite Skill", Gw2PadStyle.ELITE)

    val dodge = b("dodge", "Dodge", "Dodge", Gw2PadStyle.GRAY)
    val swap = b("swap", "Swap", "Swap Weapons", Gw2PadStyle.GRAY)
    val special = b("special", "Special", "Special Action", Gw2PadStyle.GRAY)
    val nearestEnemy = b("enemy", "Enemy", "Nearest Enemy", Gw2PadStyle.GRAY)
    val nearestAlly = b("ally", "Nearest ally", "Nearest Ally", Gw2PadStyle.GRAY)
    val aboutFace = b("aboutface", "About face", "About Face", Gw2PadStyle.GRAY)
    val fullMap = b("fullmap", "Full map", "Map", Gw2PadStyle.GOLD)
    val interact = b("maininteract", "Interact", "Interact", Gw2PadStyle.GRAY)
    val actionCam = b("mainactioncam", "Action cam", "Toggle Action Camera", Gw2PadStyle.TEAL)
    val inventory = b("maininventory", "Inventory", "Inventory Dialog", Gw2PadStyle.GOLD)
    val hero = b("mainhero", "Hero", "Hero Dialog", Gw2PadStyle.GOLD)
    val autorun = b("autorun", "Autorun", "Autorun", Gw2PadStyle.GRAY)
    val mount = b("mainmount", "Mount", "Mount/Dismount", Gw2PadStyle.TEAL)

    /** Extra combat and camera controls on the Skills tab. */
    /** Menu tab: GW2's windows and panels, grouped. */
    val menu: List<Pair<String, List<Gw2PadButton>>> = listOf(
        "CHARACTER" to listOf(
            b("menu_hero", "Hero", "Hero Dialog", Gw2PadStyle.GOLD),
            b("menu_inventory", "Inventory", "Inventory Dialog", Gw2PadStyle.GOLD),
            b("menu_vault", "Wizard's Vault", "Wizard's Vault Dialog", Gw2PadStyle.GOLD),
            b("menu_pet", "Pet", "Pet Dialog", Gw2PadStyle.GOLD),
        ),
        "SOCIAL" to listOf(
            b("menu_contacts", "Contacts", "Contacts Dialog", Gw2PadStyle.TEAL),
            b("menu_party", "Party", "Party Dialog", Gw2PadStyle.TEAL),
            b("menu_guild", "Guild", "Guild Dialog", Gw2PadStyle.TEAL),
            b("menu_mail", "Mail", "Mail Dialog", Gw2PadStyle.TEAL),
        ),
        "TRADE AND MODES" to listOf(
            b("menu_trading", "Black Lion Trading", "Black Lion Trading Dialog", Gw2PadStyle.GOLD),
            b("menu_map", "Full map", "Map", Gw2PadStyle.GOLD),
            b("menu_wvw", "WvW / Scores", "Scoreboard", Gw2PadStyle.GOLD),
            b("menu_pvp", "PvP panel", "PvP Panel", Gw2PadStyle.GOLD),
        ),
        "SYSTEM" to listOf(
            b("menu_options", "Game options", "Options Dialog", Gw2PadStyle.GRAY),
            b("hideui", "Hide UI", "Toggle UI", Gw2PadStyle.GRAY),
            b("menu_chat", "Show/hide chat", "Chat Show/Hide", Gw2PadStyle.GRAY),
            b("menu_logout", "Log out", "Log Out", Gw2PadStyle.GRAY),
        ),
        "CAPTURE" to listOf(
            b("screenshot", "Screenshot", "Screenshot", Gw2PadStyle.GRAY),
        ),
    )

    /** World tab row for targeting and the camera (moved from the old Skills tab). */
    val targeting: List<Gw2PadButton> by lazy {
        listOf(
            b("nextenemy", "Next enemy", "Next Enemy", Gw2PadStyle.GRAY),
            b("prevenemy", "Prev enemy", "Previous Enemy", Gw2PadStyle.GRAY),
            nearestAlly,
            aboutFace,
            b("zoomin", "Zoom in", "Zoom In", Gw2PadStyle.GRAY),
            b("zoomout", "Zoom out", "Zoom Out", Gw2PadStyle.GRAY),
        )
    }

    val mounts: List<List<Gw2PadButton>> = listOf(
        listOf("Raptor", "Springer", "Skimmer", "Jackal", "Griffon")
            .map { b("mount_${it.lowercase()}", it, "Mount: $it", Gw2PadStyle.TEAL) },
        listOf("Roller Beetle", "Warclaw", "Skyscale", "Siege Turtle")
            .map { b("mount_${it.lowercase().replace(' ', '_')}", it, "Mount: $it", Gw2PadStyle.TEAL) } +
            listOf(b("mount_toggle", "Mount / dismount", "Mount/Dismount", Gw2PadStyle.GOLD)),
    )

    val squadMarkers: List<Gw2PadButton> = listOf("Arrow", "Circle", "Heart", "Square", "Star", "Spiral", "Triangle", "X")
        .map { b("marker_${it.lowercase()}", it, "Location Marker: $it", Gw2PadStyle.GRAY) }

    val world: List<List<Gw2PadButton>> = listOf(
        listOf(
            b("mount", "Mount", "Mount/Dismount", Gw2PadStyle.TEAL),
            b("skyscale", "Skyscale leap", "Skyscale Leap", Gw2PadStyle.TEAL),
            b("doorway", "Doorway", "Conjured Doorway", Gw2PadStyle.TEAL),
            b("interact", "Interact", "Interact", Gw2PadStyle.GRAY),
            b("jump", "Jump", "Jump", Gw2PadStyle.GRAY),
        ),
        listOf(
            b("fishing", "Fishing", "Start Fishing", Gw2PadStyle.TEAL),
            b("skiff", "Skiff", "Summon Skiff", Gw2PadStyle.TEAL),
            b("jadebot", "Jade bot", "Set Jade Bot Waypoint", Gw2PadStyle.TEAL),
            b("rift", "Scan rift", "Scan for Rift", Gw2PadStyle.TEAL),
            b("walk", "Walk", "Walk", Gw2PadStyle.GRAY),
        ),
    )

    /**
     * Guild Wars 2 default keys, used only when the loaded binds file has no entry
     * for an action. Kept to defaults we are confident about.
     */
    val fallbacks: Map<String, Gw2KeyCombo> = buildMap {
        (1..5).forEach { put("Weapon Skill $it", Gw2KeyCombo(digit(it))) }
        put("Healing Skill", Gw2KeyCombo(XKeycode.KEY_6))
        put("Utility Skill 1", Gw2KeyCombo(XKeycode.KEY_7))
        put("Utility Skill 2", Gw2KeyCombo(XKeycode.KEY_8))
        put("Utility Skill 3", Gw2KeyCombo(XKeycode.KEY_9))
        put("Elite Skill", Gw2KeyCombo(XKeycode.KEY_0))
        put("Profession Skill 1", Gw2KeyCombo(XKeycode.KEY_F1))
        put("Profession Skill 2", Gw2KeyCombo(XKeycode.KEY_F2))
        put("Profession Skill 3", Gw2KeyCombo(XKeycode.KEY_F3))
        put("Profession Skill 4", Gw2KeyCombo(XKeycode.KEY_F4))
        put("Profession Skill 5", Gw2KeyCombo(XKeycode.KEY_F5))
        put("Dodge", Gw2KeyCombo(XKeycode.KEY_V))
        put("Swap Weapons", Gw2KeyCombo(XKeycode.KEY_GRAVE))
        put("Interact", Gw2KeyCombo(XKeycode.KEY_F))
        put("Jump", Gw2KeyCombo(XKeycode.KEY_SPACE))
        put("Map", Gw2KeyCombo(XKeycode.KEY_M))
        put("Inventory Dialog", Gw2KeyCombo(XKeycode.KEY_I))
        put("Hero Dialog", Gw2KeyCombo(XKeycode.KEY_H))
        put("Mount/Dismount", Gw2KeyCombo(XKeycode.KEY_X))
        put("Autorun", Gw2KeyCombo(XKeycode.KEY_R))
        put("Next Enemy", Gw2KeyCombo(XKeycode.KEY_TAB))
        put("Toggle UI", Gw2KeyCombo(XKeycode.KEY_H, shift = true, ctrl = true))
        put("Screenshot", Gw2KeyCombo(XKeycode.KEY_PRTSCN))
        // GW2's default keys for its windows, used when your binds file doesn't list them.
        put("Hero Dialog", Gw2KeyCombo(XKeycode.KEY_H))
        put("Inventory Dialog", Gw2KeyCombo(XKeycode.KEY_I))
        put("Wizard's Vault Dialog", Gw2KeyCombo(XKeycode.KEY_H, shift = true))
        put("Pet Dialog", Gw2KeyCombo(XKeycode.KEY_K))
        put("Contacts Dialog", Gw2KeyCombo(XKeycode.KEY_Y))
        put("Party Dialog", Gw2KeyCombo(XKeycode.KEY_P))
        put("Guild Dialog", Gw2KeyCombo(XKeycode.KEY_G))
        put("Black Lion Trading Dialog", Gw2KeyCombo(XKeycode.KEY_O))
        put("Scoreboard", Gw2KeyCombo(XKeycode.KEY_B))
        put("Options Dialog", Gw2KeyCombo(XKeycode.KEY_F11))
        put("Chat Show/Hide", Gw2KeyCombo(XKeycode.KEY_BACKSLASH))
        put("Log Out", Gw2KeyCombo(XKeycode.KEY_F12))
        // GW2's per-mount keys are unbound by default. The pad uses Ctrl+Alt+1-9; bind each one in
        // GW2 by clicking the mount's key slot and tapping the matching button on the pad.
        MOUNT_ORDER.forEachIndexed { i, name ->
            put("Mount: $name", Gw2KeyCombo(digit(i + 1), ctrl = true, alt = true))
        }
    }

    /** MumbleLink mountIndex for each mount button. */
    val MOUNT_INDEX = mapOf(
        "mount_jackal" to 1, "mount_griffon" to 2, "mount_springer" to 3, "mount_skimmer" to 4,
        "mount_raptor" to 5, "mount_roller_beetle" to 6, "mount_warclaw" to 7, "mount_skyscale" to 8,
        "mount_siege_turtle" to 10,
    )

    private fun digit(n: Int): XKeycode = when (n) {
        1 -> XKeycode.KEY_1
        2 -> XKeycode.KEY_2
        3 -> XKeycode.KEY_3
        4 -> XKeycode.KEY_4
        5 -> XKeycode.KEY_5
        6 -> XKeycode.KEY_6
        7 -> XKeycode.KEY_7
        8 -> XKeycode.KEY_8
        else -> XKeycode.KEY_9
    }
}

/** Holds the loaded keybinds and the user's per-button changes. */
class Gw2BindingStore(
    context: Context,
    private val containerRootProvider: () -> File?,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("gw2_pad", Context.MODE_PRIVATE)

    var binds: Map<String, Gw2KeyCombo> = emptyMap()
        private set
    var sourceLabel: String = ""
        private set

    var editMode: Boolean = false

    // ---------- vibration ----------

    /** 0 off, 1 light, 2 medium, 3 strong. */
    var vibration: Int
        get() = prefs.getInt("vibration", 2)
        set(v) = prefs.edit().putInt("vibration", v.coerceIn(0, 3)).apply()


    init {
        load()
        installBindsFileForGame()
    }

    /**
     * Put the built-in binds file into GW2's InputBinds folder in this container, so it shows up
     * in GW2 under Options > Control Options > Load. GW2 keeps keybinds per installation, so a
     * fresh install starts on default keys until this file is loaded once in-game.
     */
    private fun installBindsFileForGame() {
        try {
            val root = containerRootProvider() ?: return
            val users = File(root, ".wine/drive_c/users").listFiles() ?: return
            users.filter { it.isDirectory && File(it, "Documents").isDirectory }.forEach { user ->
                val dir = File(user, "Documents/Guild Wars 2/InputBinds")
                val target = File(dir, GAME_BINDS_FILE_NAME)
                val wanted = appContext.assets.open(BUILT_IN_ASSET).use { it.readBytes() }
                // Keep the pad's own file up to date when a new version of the app changes it.
                if (target.isFile && target.readBytes().contentEquals(wanted)) return@forEach
                dir.mkdirs()
                target.writeBytes(wanted)
            }
        } catch (e: Exception) {
            Timber.w(e, "GW2 pad: could not place the binds file for GW2")
        }
    }

    private fun load() {
        val savedPath = prefs.getString(KEY_SOURCE_PATH, null)
        if (savedPath != null) {
            val file = File(savedPath)
            if (file.isFile && loadFile(file)) return
        }
        loadBuiltIn()
    }

    private fun loadFile(file: File): Boolean = try {
        val parsed = file.inputStream().use { Gw2Keybinds.parse(it) }
        if (parsed.isEmpty()) {
            false
        } else {
            binds = parsed
            sourceLabel = file.name
            true
        }
    } catch (e: Exception) {
        Timber.w(e, "GW2 pad: could not read binds file %s", file)
        false
    }

    private fun loadBuiltIn() {
        binds = try {
            appContext.assets.open(BUILT_IN_ASSET).use { Gw2Keybinds.parse(it) }
        } catch (e: Exception) {
            Timber.w(e, "GW2 pad: could not read built-in binds")
            emptyMap()
        }
        sourceLabel = "Built-in (your v4 controller binds)"
    }

    fun useBuiltIn(): String {
        prefs.edit().remove(KEY_SOURCE_PATH).apply()
        loadBuiltIn()
        return "Using built-in binds: ${binds.size} actions"
    }

    /** Finds the newest .xml in the game's Documents/Guild Wars 2/InputBinds folder. */
    fun loadNewestFromGame(): String {
        val files = findInputBindsFiles()
        if (files.isEmpty()) {
            return "No saved binds found. In GW2, open Options > Control Options and save your binds first."
        }
        for (file in files) {
            if (loadFile(file)) {
                prefs.edit().putString(KEY_SOURCE_PATH, file.absolutePath).apply()
                return "Loaded ${binds.size} actions from ${file.name}"
            }
        }
        return "Found binds files but could not read them. Still using: $sourceLabel"
    }

    /**
     * Copies the newest GW2 keybind file (.xml) from the phone's Download folder into GW2's
     * InputBinds folder in the container, and switches the pad to it. After this, load it in GW2
     * with Options > Control Options > Load.
     */
    fun installFromDownloads(): String {
        val downloads = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        val candidates = (downloads.listFiles { f -> f.isFile && f.name.endsWith(".xml", ignoreCase = true) } ?: emptyArray())
            .filter { f -> runCatching { f.bufferedReader().use { r -> r.readText().contains("<InputBindings") } }.getOrDefault(false) }
            .sortedByDescending { it.lastModified() }
        val source = candidates.firstOrNull()
            ?: return "No GW2 keybind file found in Download. Put the .xml there first (and allow GameNative GW2 to access files)."
        val root = containerRootProvider() ?: return "Start GW2 once first so its folders exist."
        val users = File(root, ".wine/drive_c/users").listFiles()?.filter { it.isDirectory && File(it, "Documents").isDirectory }.orEmpty()
        if (users.isEmpty()) return "Start GW2 once first so its folders exist."
        var installed: File? = null
        return try {
            users.forEach { user ->
                val dir = File(user, "Documents/Guild Wars 2/InputBinds").apply { mkdirs() }
                val target = File(dir, source.name)
                source.copyTo(target, overwrite = true)
                installed = target
            }
            val file = installed!!
            if (loadFile(file)) prefs.edit().putString(KEY_SOURCE_PATH, file.absolutePath).apply()
            "Installed ${source.name}. In GW2: Options > Control Options > Load, then pick it."
        } catch (e: Exception) {
            Timber.w(e, "GW2 pad: installing binds from Download failed")
            "Couldn't copy ${source.name}: ${e.message}"
        }
    }

    private fun findInputBindsFiles(): List<File> {
        val root = containerRootProvider() ?: return emptyList()
        val users = File(root, ".wine/drive_c/users").listFiles() ?: return emptyList()
        return users.flatMap { user ->
            File(user, "Documents/Guild Wars 2/InputBinds")
                .listFiles { f -> f.isFile && f.name.endsWith(".xml", ignoreCase = true) }
                ?.toList()
                .orEmpty()
        }.sortedByDescending { it.lastModified() }
    }

    /** Folder (under the phone's storage) where the pad saves two-screen screenshots. */
    var screenshotFolder: String
        get() = prefs.getString("screenshot_folder", null)?.takeIf { it in Gw2Screenshot.FOLDERS } ?: Gw2Screenshot.FOLDERS[0]
        set(v) = prefs.edit().putString("screenshot_folder", v).apply()

    fun actionFor(button: Gw2PadButton): String =
        prefs.getString(KEY_OVERRIDE_PREFIX + button.id, null) ?: button.action

    fun isOverridden(button: Gw2PadButton): Boolean =
        prefs.contains(KEY_OVERRIDE_PREFIX + button.id) || prefs.contains(KEY_CUSTOM_PREFIX + button.id)

    fun setOverride(button: Gw2PadButton, action: String?) {
        prefs.edit().apply {
            if (action == null || action == button.action) {
                remove(KEY_OVERRIDE_PREFIX + button.id)
            } else {
                putString(KEY_OVERRIDE_PREFIX + button.id, action)
            }
        }.apply()
    }

    fun clearOverrides() {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(KEY_OVERRIDE_PREFIX) || it.startsWith(KEY_CUSTOM_PREFIX) }.forEach { editor.remove(it) }
        editor.apply()
    }

    fun comboFor(button: Gw2PadButton): Gw2KeyCombo? {
        customCombo(button)?.let { return it }
        val action = actionFor(button)
        return binds[action] ?: Gw2PadLayouts.fallbacks[action]
    }

    /** Where [comboFor] got its key, for the status line. */
    fun comboSource(button: Gw2PadButton): String {
        if (customCombo(button) != null) return "your custom key"
        val action = actionFor(button)
        return when {
            binds[action] != null -> "\"$action\" in $sourceLabel"
            Gw2PadLayouts.fallbacks[action] != null -> "pad default for \"$action\""
            else -> "not bound"
        }
    }

    // ---------- custom keys (set on the pad, win over everything) ----------

    fun customCombo(button: Gw2PadButton): Gw2KeyCombo? {
        val raw = prefs.getString(KEY_CUSTOM_PREFIX + button.id, null) ?: return null
        val parts = raw.split(",")
        if (parts.size != 4) return null
        val key = runCatching { XKeycode.valueOf(parts[3]) }.getOrNull() ?: return null
        return Gw2KeyCombo(key, shift = parts[1] == "1", ctrl = parts[0] == "1", alt = parts[2] == "1")
    }

    fun setCustomCombo(button: Gw2PadButton, combo: Gw2KeyCombo?) {
        val editor = prefs.edit()
        if (combo == null) {
            editor.remove(KEY_CUSTOM_PREFIX + button.id)
        } else {
            fun b(v: Boolean) = if (v) "1" else "0"
            editor.putString(KEY_CUSTOM_PREFIX + button.id, "${b(combo.ctrl)},${b(combo.shift)},${b(combo.alt)},${combo.key.name}")
        }
        editor.apply()
    }

    // ---------- mounts that didn't come out ----------

    fun isMountLocked(buttonId: String): Boolean = prefs.getBoolean("locked_$buttonId", false)

    fun setMountLocked(buttonId: String, locked: Boolean) {
        prefs.edit().putBoolean("locked_$buttonId", locked).apply()
    }

    fun allActionNames(): List<String> =
        (binds.keys + Gw2PadLayouts.fallbacks.keys).distinct().sortedBy { it.lowercase() }

    /** True when the action comes from GW2's defaults rather than the loaded binds file. */
    fun isFallback(button: Gw2PadButton): Boolean = !binds.containsKey(actionFor(button))

    companion object {
        private const val BUILT_IN_ASSET = "gw2/default_keybinds.xml"
        /** Name the binds file gets in GW2's Load list. */
        const val GAME_BINDS_FILE_NAME = "AYN Thor GW2 Controller (v4).xml"
        private const val KEY_SOURCE_PATH = "binds_source_path"
        private const val KEY_OVERRIDE_PREFIX = "override_"
        private const val KEY_CUSTOM_PREFIX = "custom_combo_"
    }
}

/**
 * Sends key combos into Wine the way a person presses them: modifiers go down first, the
 * main key follows a moment later and is held long enough for the game to see it, then
 * everything is let go in reverse order.
 *
 * GW2 reads input once per frame. When Ctrl and F1 arrive in the same instant, or M goes down
 * and up inside one frame, the game can miss the combo. The controller never hits this because
 * a thumb on LT and then B is naturally tens of milliseconds apart, so the pad copies that.
 * Every injection runs on one timeline, so order is always kept. Modifiers are reference
 * counted so two buttons held at once don't release each other's Shift/Ctrl/Alt early.
 */
class Gw2KeySender(private val xServer: XServer) {
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val modifierCounts = HashMap<XKeycode, Int>()
    private val heldKeys = HashMap<XKeycode, Int>()
    private var nextFreeAt = 0L

    /** Run [block] on the timeline, then keep the timeline busy for [gapMs]. */
    private fun schedule(gapMs: Long, block: () -> Unit) {
        val now = android.os.SystemClock.uptimeMillis()
        val at = maxOf(now, nextFreeAt)
        nextFreeAt = at + gapMs
        if (at <= now) block() else handler.postAtTime({ block() }, at)
    }

    fun press(combo: Gw2KeyCombo) {
        modifiersOf(combo).forEach { holdModifier(it) }
        val count = heldKeys[combo.key] ?: 0
        heldKeys[combo.key] = count + 1
        if (count == 0) schedule(HOLD_MS) { xServer.injectKeyPress(combo.key) }
    }

    fun release(combo: Gw2KeyCombo) {
        val count = heldKeys[combo.key] ?: 0
        if (count <= 1) {
            heldKeys.remove(combo.key)
            if (count == 1) schedule(STEP_MS) { xServer.injectKeyRelease(combo.key) }
        } else {
            heldKeys[combo.key] = count - 1
        }
        modifiersOf(combo).forEach { releaseModifier(it) }
    }

    fun releaseAll() {
        handler.removeCallbacksAndMessages(null)
        nextFreeAt = 0L
        heldKeys.keys.toList().forEach { xServer.injectKeyRelease(it) }
        heldKeys.clear()
        modifierCounts.keys.toList().forEach { xServer.injectKeyRelease(it) }
        modifierCounts.clear()
    }

    private fun modifiersOf(combo: Gw2KeyCombo): List<XKeycode> = buildList {
        if (combo.ctrl) add(XKeycode.KEY_CTRL_L)
        if (combo.shift) add(XKeycode.KEY_SHIFT_L)
        if (combo.alt) add(XKeycode.KEY_ALT_L)
    }

    private fun holdModifier(key: XKeycode) {
        val count = modifierCounts[key] ?: 0
        modifierCounts[key] = count + 1
        if (count == 0) schedule(STEP_MS) { xServer.injectKeyPress(key) }
    }

    private fun releaseModifier(key: XKeycode) {
        val count = modifierCounts[key] ?: return
        if (count <= 1) {
            modifierCounts.remove(key)
            schedule(0L) { xServer.injectKeyRelease(key) }
        } else {
            modifierCounts[key] = count - 1
        }
    }

    companion object {
        /** Gap after a modifier goes down or the main key comes up. About two frames at 60 fps. */
        private const val STEP_MS = 35L
        /** Shortest time the main key stays down, so even a very quick tap lasts a few frames. */
        private const val HOLD_MS = 90L
    }
}
