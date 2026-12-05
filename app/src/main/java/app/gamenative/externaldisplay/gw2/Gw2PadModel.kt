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
    val nearestAlly = b("ally", "Ally", "Nearest Ally", Gw2PadStyle.GRAY)
    val aboutFace = b("aboutface", "About face", "About Face", Gw2PadStyle.GRAY)
    val fullMap = b("fullmap", "Full map", "Map", Gw2PadStyle.GOLD)
    val interact = b("maininteract", "Interact", "Interact", Gw2PadStyle.GRAY)
    val inventory = b("maininventory", "Inventory", "Inventory Dialog", Gw2PadStyle.GOLD)
    val hero = b("mainhero", "Hero", "Hero Dialog", Gw2PadStyle.GOLD)
    val autorun = b("autorun", "Autorun", "Autorun", Gw2PadStyle.GRAY)
    val mount = b("mainmount", "Mount", "Mount/Dismount", Gw2PadStyle.TEAL)

    /** Extra combat and camera controls on the Skills tab. */
    val skillsExtra = listOf(
        b("nextenemy", "Next enemy", "Next Enemy", Gw2PadStyle.GRAY),
        b("prevenemy", "Prev enemy", "Previous Enemy", Gw2PadStyle.GRAY),
        b("zoomin", "Zoom in", "Zoom In", Gw2PadStyle.GRAY),
        b("zoomout", "Zoom out", "Zoom Out", Gw2PadStyle.GRAY),
        b("hideui", "Hide UI", "Toggle UI", Gw2PadStyle.GRAY),
        b("screenshot", "Screenshot", "Screenshot", Gw2PadStyle.GRAY),
    )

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
        listOf(
            b("inventory", "Inventory", "Inventory Dialog", Gw2PadStyle.GOLD),
            b("hero", "Hero", "Hero Dialog", Gw2PadStyle.GOLD),
            b("mail", "Mail", "Mail Dialog", Gw2PadStyle.GOLD),
            b("worldmap", "Full map", "Map", Gw2PadStyle.GOLD),
            b("actioncam", "Action cam", "Toggle Action Camera", Gw2PadStyle.GRAY),
        ),
    )

    /** Position of a button's skill on GW2's skill bar (0-4 weapon, 5 heal, 6-8 utility, 9 elite), or -1. */
    fun slotIndexOf(button: Gw2PadButton): Int = when (button.id) {
        "weapon1" -> 0
        "weapon2" -> 1
        "weapon3" -> 2
        "weapon4" -> 3
        "weapon5" -> 4
        "heal" -> 5
        "utility1" -> 6
        "utility2" -> 7
        "utility3" -> 8
        "elite" -> 9
        "prof1" -> 10
        "prof2" -> 11
        "prof3" -> 12
        "prof4" -> 13
        "prof5" -> 14
        else -> -1
    }

    /** Which list of candidate skills a slot (from [slotIndexOf]) is recognised against. */
    fun groupOfSlot(slot: Int): Gw2SkillGroup? = when (slot) {
        0 -> Gw2SkillGroup.WEAPON_1
        1 -> Gw2SkillGroup.WEAPON_2
        2 -> Gw2SkillGroup.WEAPON_3
        3 -> Gw2SkillGroup.WEAPON_4
        4 -> Gw2SkillGroup.WEAPON_5
        5 -> Gw2SkillGroup.HEAL
        6, 7, 8 -> Gw2SkillGroup.UTILITY
        9 -> Gw2SkillGroup.ELITE
        10 -> Gw2SkillGroup.PROF_1
        11 -> Gw2SkillGroup.PROF_2
        12 -> Gw2SkillGroup.PROF_3
        13 -> Gw2SkillGroup.PROF_4
        14 -> Gw2SkillGroup.PROF_5
        else -> null
    }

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
    }

    private fun digit(n: Int): XKeycode = when (n) {
        1 -> XKeycode.KEY_1
        2 -> XKeycode.KEY_2
        3 -> XKeycode.KEY_3
        4 -> XKeycode.KEY_4
        else -> XKeycode.KEY_5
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

    init {
        load()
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

    fun actionFor(button: Gw2PadButton): String =
        prefs.getString(KEY_OVERRIDE_PREFIX + button.id, null) ?: button.action

    fun isOverridden(button: Gw2PadButton): Boolean =
        prefs.contains(KEY_OVERRIDE_PREFIX + button.id)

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
        prefs.all.keys.filter { it.startsWith(KEY_OVERRIDE_PREFIX) }.forEach { editor.remove(it) }
        editor.apply()
    }

    fun comboFor(button: Gw2PadButton): Gw2KeyCombo? {
        val action = actionFor(button)
        return binds[action] ?: Gw2PadLayouts.fallbacks[action]
    }

    fun allActionNames(): List<String> =
        (binds.keys + Gw2PadLayouts.fallbacks.keys).distinct().sortedBy { it.lowercase() }

    /** True when the action comes from GW2's defaults rather than the loaded binds file. */
    fun isFallback(button: Gw2PadButton): Boolean = !binds.containsKey(actionFor(button))

    // ---------- live HUD ----------

    /** Area of the top screen holding GW2's skill bar (skill 1 to elite, orb in the middle), as fractions of the game view. */
    data class HudArea(val left: Float, val top: Float, val right: Float, val bottom: Float)

    /** Skill buttons show their live slot from the game (icon, cooldown sweep and seconds). */
    var liveSkillIcons: Boolean
        get() = prefs.getBoolean("live_skill_icons", true)
        set(v) = prefs.edit().putBoolean("live_skill_icons", v).apply()

    var hudArea: HudArea
        get() = HudArea(
            prefs.getFloat("hud_left", DEFAULT_HUD.left),
            prefs.getFloat("hud_top", DEFAULT_HUD.top),
            prefs.getFloat("hud_right", DEFAULT_HUD.right),
            prefs.getFloat("hud_bottom", DEFAULT_HUD.bottom),
        )
        set(v) = prefs.edit()
            .putFloat("hud_left", v.left).putFloat("hud_top", v.top)
            .putFloat("hud_right", v.right).putFloat("hud_bottom", v.bottom)
            .apply()

    /** Width of the health orb's gap in the middle of the skill bar, as a fraction of the HUD area's width. */
    var hudOrbGap: Float
        get() = prefs.getFloat("hud_orb_gap", 0.14f)
        set(v) = prefs.edit().putFloat("hud_orb_gap", v).apply()

    fun resetHudArea() {
        hudArea = DEFAULT_HUD
        hudOrbGap = 0.14f
    }

    /** Area holding the profession skills (F1 to the last F skill), above the skill bar. */
    var profArea: HudArea
        get() = HudArea(
            prefs.getFloat("prof_left", DEFAULT_PROF.left),
            prefs.getFloat("prof_top", DEFAULT_PROF.top),
            prefs.getFloat("prof_right", DEFAULT_PROF.right),
            prefs.getFloat("prof_bottom", DEFAULT_PROF.bottom),
        )
        set(v) = prefs.edit()
            .putFloat("prof_left", v.left).putFloat("prof_top", v.top)
            .putFloat("prof_right", v.right).putFloat("prof_bottom", v.bottom)
            .apply()

    fun resetProfArea() {
        profArea = DEFAULT_PROF
        prefs.edit().remove("prof_count").apply()
    }

    /** How many F skills the bar shows; 0 = use the profession's usual count. */
    var profSlotCountSetting: Int
        get() = prefs.getInt("prof_count", 0)
        set(v) = prefs.edit().putInt("prof_count", v).apply()

    fun profSlotCount(profession: Int): Int =
        profSlotCountSetting.takeIf { it in 1..5 } ?: DEFAULT_PROF_COUNTS.getOrNull(profession - 1) ?: 3

    /** Show the recognised skill name on skill and F buttons. */
    var showSkillNames: Boolean
        get() = prefs.getBoolean("skill_names", true)
        set(v) = prefs.edit().putBoolean("skill_names", v).apply()

    companion object {
        /** Starting guess for GW2's "Normal" interface size; adjusted on the device in pad settings. */
        val DEFAULT_HUD = HudArea(left = 0.315f, top = 0.87f, right = 0.685f, bottom = 0.985f)
        /** Starting guess for the profession bar, centred just above the skill bar. */
        val DEFAULT_PROF = HudArea(left = 0.42f, top = 0.815f, right = 0.58f, bottom = 0.865f)
        /** Usual number of F skills: Guardian, Warrior, Engineer, Ranger, Thief, Elementalist, Mesmer, Necromancer, Revenant. */
        private val DEFAULT_PROF_COUNTS = listOf(3, 1, 4, 3, 1, 4, 4, 1, 2)
        private const val BUILT_IN_ASSET = "gw2/default_keybinds.xml"
        private const val KEY_SOURCE_PATH = "binds_source_path"
        private const val KEY_OVERRIDE_PREFIX = "override_"
    }
}

/**
 * Sends key combos into Wine. Modifiers are reference counted so two buttons held
 * at once don't release each other's Shift/Ctrl/Alt early.
 */
class Gw2KeySender(private val xServer: XServer) {
    private val modifierCounts = HashMap<XKeycode, Int>()
    private val heldKeys = HashMap<XKeycode, Int>()

    fun press(combo: Gw2KeyCombo) {
        modifiersOf(combo).forEach { holdModifier(it) }
        val count = heldKeys[combo.key] ?: 0
        if (count == 0) xServer.injectKeyPress(combo.key)
        heldKeys[combo.key] = count + 1
    }

    fun release(combo: Gw2KeyCombo) {
        val count = heldKeys[combo.key] ?: 0
        if (count <= 1) {
            heldKeys.remove(combo.key)
            if (count == 1) xServer.injectKeyRelease(combo.key)
        } else {
            heldKeys[combo.key] = count - 1
        }
        modifiersOf(combo).forEach { releaseModifier(it) }
    }

    fun releaseAll() {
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
        if (count == 0) xServer.injectKeyPress(key)
        modifierCounts[key] = count + 1
    }

    private fun releaseModifier(key: XKeycode) {
        val count = modifierCounts[key] ?: return
        if (count <= 1) {
            modifierCounts.remove(key)
            xServer.injectKeyRelease(key)
        } else {
            modifierCounts[key] = count - 1
        }
    }
}
