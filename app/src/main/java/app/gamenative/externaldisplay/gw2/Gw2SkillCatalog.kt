package app.gamenative.externaldisplay.gw2

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.sqrt

/** Which part of GW2's bars a skill belongs to. */
enum class Gw2SkillGroup { WEAPON_1, WEAPON_2, WEAPON_3, WEAPON_4, WEAPON_5, HEAL, UTILITY, ELITE, PROF_1, PROF_2, PROF_3, PROF_4, PROF_5 }

/**
 * Names the skills shown on the player's bars.
 *
 * For the current profession (from MumbleLink), it loads every skill the profession can
 * have from the public GW2 API (no API key), with official names and icons. Each icon gets
 * a small colour fingerprint. The live icon copied from a slot on the top screen is then
 * matched against the candidates for that slot, so the name follows weapon swaps, kits,
 * attunements and utility changes without reading game memory.
 */
class Gw2SkillCatalog(context: Context) {

    private class Candidate(val id: Int, val name: String, val fingerprint: FloatArray)

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "gw2pad-skills").apply { isDaemon = true } }
    private val iconDir = File(context.cacheDir, "gw2pad_skill_icons").apply { mkdirs() }

    private var loadedProfession = 0
    private var loading = false
    @Volatile private var candidates: Map<Gw2SkillGroup, List<Candidate>> = emptyMap()

    /** Called on the main thread once a profession's skills are ready. */
    var onReady: (() -> Unit)? = null

    val isReady: Boolean get() = candidates.isNotEmpty()

    fun shutdown() = pool.shutdownNow()

    /** Load the skill list for [profession] (MumbleLink profession number) if it isn't loaded yet. */
    fun ensure(profession: Int) {
        if (profession == loadedProfession || loading || pool.isShutdown) return
        val name = PROFESSIONS.getOrNull(profession - 1) ?: return
        loading = true
        candidates = emptyMap()
        pool.execute {
            val result = try {
                load(name)
            } catch (e: Exception) {
                Timber.w(e, "GW2 pad: could not load %s skills", name)
                null
            }
            main.post {
                loading = false
                if (result != null) {
                    candidates = result
                    loadedProfession = profession
                    onReady?.invoke()
                }
            }
        }
    }

    private fun load(profession: String): Map<Gw2SkillGroup, List<Candidate>> {
        val prof = JSONObject(get("https://api.guildwars2.com/v2/professions/$profession?v=2019-12-19T00:00:00.000Z"))

        // Skill id -> group, from the profession's weapon list and its own skills.
        val groups = HashMap<Int, Gw2SkillGroup>()
        prof.optJSONObject("weapons")?.let { weapons ->
            weapons.keys().forEach { weaponName ->
                val skills = weapons.optJSONObject(weaponName)?.optJSONArray("skills") ?: return@forEach
                for (i in 0 until skills.length()) {
                    val s = skills.optJSONObject(i) ?: continue
                    groupForSlot(s.optString("slot"))?.let { groups[s.getInt("id")] = it }
                }
            }
        }
        prof.optJSONArray("skills")?.let { skills ->
            for (i in 0 until skills.length()) {
                val s = skills.optJSONObject(i) ?: continue
                groupForSlot(s.optString("slot"))?.let { groups[s.getInt("id")] = it }
            }
        }

        // Fetch details; then follow chains, flips and kit/transform skills one level deeper.
        val details = HashMap<Int, JSONObject>()
        fetchSkills(groups.keys, details)
        val extra = HashSet<Int>()
        details.values.forEach { d ->
            listOf("flip_skill", "next_chain", "prev_chain", "transform_skill", "bundle_skill", "toolbelt_skill")
                .forEach { key -> d.optInt(key, 0).takeIf { it != 0 && it !in details }?.let(extra::add) }
        }
        fetchSkills(extra, details)

        val out = HashMap<Gw2SkillGroup, MutableList<Candidate>>()
        val fingerprintJobs = details.values.mapNotNull { d ->
            val id = d.getInt("id")
            val group = groupForSlot(d.optString("slot")) ?: groups[id] ?: return@mapNotNull null
            val icon = d.optString("icon").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            pool.submit<Pair<Gw2SkillGroup, Candidate>?> {
                val bmp = iconBitmap(id, icon) ?: return@submit null
                val fp = fingerprint(bmp, Rect(0, 0, bmp.width, bmp.height))
                bmp.recycle()
                group to Candidate(id, d.optString("name", "?"), fp)
            }
        }
        fingerprintJobs.forEach { job ->
            runCatching { job.get() }.getOrNull()?.let { (group, c) -> out.getOrPut(group) { mutableListOf() } += c }
        }
        return out
    }

    private fun fetchSkills(ids: Collection<Int>, into: MutableMap<Int, JSONObject>) {
        ids.chunked(150).forEach { chunk ->
            val arr = JSONArray(get("https://api.guildwars2.com/v2/skills?ids=${chunk.joinToString(",")}"))
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { into[it.getInt("id")] = it }
        }
    }

    private fun iconBitmap(id: Int, url: String): Bitmap? {
        val file = File(iconDir, "$id.png")
        return try {
            if (!file.isFile || file.length() == 0L) file.writeBytes(getBytes(url))
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (e: Exception) {
            file.delete()
            null
        }
    }

    // ---------- matching ----------

    private class Track(var candidateId: Int = 0, var streak: Int = 0, var shownName: String? = null)
    private val tracks = HashMap<String, Track>()

    /**
     * Recognise the skill in [rect] of [frame] for the slot [key] (e.g. "weapon3"). Returns the
     * name to show, which only changes after the same skill wins twice in a row.
     */
    fun recognise(key: String, group: Gw2SkillGroup, frame: Bitmap, rect: Rect): String? {
        val list = candidates[group]
        val track = tracks.getOrPut(key) { Track() }
        if (list.isNullOrEmpty() || rect.width() < 6 || rect.height() < 6) return track.shownName
        val fp = fingerprint(frame, rect)
        var best: Candidate? = null
        var bestScore = -1f
        for (c in list) {
            val score = dot(fp, c.fingerprint)
            if (score > bestScore) {
                bestScore = score
                best = c
            }
        }
        if (best == null || bestScore < MATCH_THRESHOLD) {
            track.streak = 0
            return track.shownName
        }
        if (best.id == track.candidateId) {
            track.streak++
        } else {
            track.candidateId = best.id
            track.streak = 1
        }
        if (track.streak >= 2) track.shownName = best.name
        return track.shownName
    }

    fun forgetNames() = tracks.clear()

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    private fun get(url: String): String = String(getBytes(url), Charsets.UTF_8)

    private fun getBytes(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("User-Agent", "GameNative-GW2-pad")
        try {
            if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode} for $url")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private val PROFESSIONS = listOf(
            "Guardian", "Warrior", "Engineer", "Ranger", "Thief", "Elementalist", "Mesmer", "Necromancer", "Revenant",
        )
        private const val GRID = 12
        private const val MATCH_THRESHOLD = 0.55f

        fun groupForSlot(slot: String): Gw2SkillGroup? = when (slot) {
            "Weapon_1" -> Gw2SkillGroup.WEAPON_1
            "Weapon_2" -> Gw2SkillGroup.WEAPON_2
            "Weapon_3" -> Gw2SkillGroup.WEAPON_3
            "Weapon_4" -> Gw2SkillGroup.WEAPON_4
            "Weapon_5" -> Gw2SkillGroup.WEAPON_5
            "Heal" -> Gw2SkillGroup.HEAL
            "Utility" -> Gw2SkillGroup.UTILITY
            "Elite" -> Gw2SkillGroup.ELITE
            "Profession_1" -> Gw2SkillGroup.PROF_1
            "Profession_2" -> Gw2SkillGroup.PROF_2
            "Profession_3" -> Gw2SkillGroup.PROF_3
            "Profession_4" -> Gw2SkillGroup.PROF_4
            "Profession_5" -> Gw2SkillGroup.PROF_5
            else -> null
        }

        /**
         * A 12x12 colour thumbnail of the middle 70% of the icon (skipping frames and keybind
         * text), with brightness removed per channel and scaled to length 1. Matching two of
         * these with a dot product tolerates the darkening of a cooldown overlay.
         */
        fun fingerprint(src: Bitmap, rect: Rect): FloatArray {
            val w = rect.width()
            val h = rect.height()
            val x0 = rect.left + w * 0.15f
            val y0 = rect.top + h * 0.15f
            val cw = w * 0.7f
            val ch = h * 0.7f
            val out = FloatArray(GRID * GRID * 3)
            for (gy in 0 until GRID) {
                for (gx in 0 until GRID) {
                    val px = (x0 + (gx + 0.5f) * cw / GRID).toInt().coerceIn(0, src.width - 1)
                    val py = (y0 + (gy + 0.5f) * ch / GRID).toInt().coerceIn(0, src.height - 1)
                    val p = src.getPixel(px, py)
                    val i = (gy * GRID + gx) * 3
                    out[i] = ((p shr 16) and 0xFF).toFloat()
                    out[i + 1] = ((p shr 8) and 0xFF).toFloat()
                    out[i + 2] = (p and 0xFF).toFloat()
                }
            }
            for (c in 0 until 3) {
                var mean = 0f
                var i = c
                while (i < out.size) { mean += out[i]; i += 3 }
                mean /= GRID * GRID
                i = c
                while (i < out.size) { out[i] -= mean; i += 3 }
            }
            var norm = 0f
            for (v in out) norm += v * v
            norm = sqrt(norm)
            if (norm > 0f) for (i in out.indices) out[i] /= norm
            return out
        }
    }
}
