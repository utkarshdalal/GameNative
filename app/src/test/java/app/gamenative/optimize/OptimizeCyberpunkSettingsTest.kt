package app.gamenative.optimize

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A relative step with only_existing ops on entries of a real UserSettings.json, one of each entry shape. */
class OptimizeCyberpunkSettingsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun key(name: String) = "**[name=$name].value|values|index"

    private val lever = Lever.EngineFile(
        "{localAppDataPath}/CD Projekt Red/Cyberpunk 2077/UserSettings.json", "json", "UTF8UnixLF", false,
        listOf("CrowdDensity" to "0", "CascadedShadowsRange" to "0", "Vignette" to "0", "FieldOfView" to "75.0").map { (name, value) ->
            FileOp("set", "", key(name), value, listOf("0", "1", "2", "3"), "less", onlyExisting = true)
        },
    )

    private val fixture = javaClass.getResourceAsStream("/optimize/cyberpunk_usersettings.json")!!.bufferedReader().use { it.readText() }

    /** The fixture with every entry at the game's default: values[default_index], else default_value. */
    private fun defaults(): String {
        val root = JSONObject(fixture)
        val groups = root.getJSONArray("data")
        for (g in 0 until groups.length()) {
            val options = groups.getJSONObject(g).getJSONArray("options")
            for (o in 0 until options.length()) {
                val e = options.getJSONObject(o)
                val values = e.optJSONArray("values")
                if (values != null) {
                    e.put("index", e.getInt("default_index")).put("value", values.get(e.getInt("default_index")))
                } else {
                    e.put("value", e.get("default_value"))
                }
            }
        }
        return root.toString(4)
    }

    private fun run(text: String): Pair<String, OptimizeApplier.OpCount> {
        val home = tmp.newFolder()
        val file = File(home, "AppData/Local/CD Projekt Red/Cyberpunk 2077/UserSettings.json").apply { parentFile!!.mkdirs() }
        file.writeText(text)
        val count = OptimizeApplier.OpCount()
        OptimizeApplier.applyFile(0, lever, PathRoots(null, null, home), tmp.newFolder(), true, count)
        return file.readText() to count
    }

    /** The first entry named [name] as (value, index). */
    private fun entry(text: String, name: String): Pair<Any?, Any?> {
        val groups = JSONObject(text).getJSONArray("data")
        for (g in 0 until groups.length()) {
            val options = groups.getJSONObject(g).getJSONArray("options")
            for (o in 0 until options.length()) {
                val e = options.getJSONObject(o)
                if (e.getString("name") == name) return e.opt("value") to e.opt("index")
            }
        }
        error("no $name")
    }

    @Test
    fun theDevicesFileTakesEachShapeAndSkipsWhatIsAlreadyLow() {
        val (after, count) = run(fixture)
        assertEquals("Low" to 0, entry(after, "CascadedShadowsRange"))
        assertEquals(false to null, entry(after, "Vignette"))
        assertEquals(75.0, (entry(after, "FieldOfView").first as Number).toDouble(), 0.0)
        assertEquals("Low" to 0, entry(after, "CrowdDensity"))
        assertEquals(3, count.applied)
        assertEquals(mapOf(OptimizeApplier.SKIP_NOT_LOWER to 1), count.reasons.toMap())
        // Only the values changed: "Medium" became "Low" and true became false; every other byte is kept.
        assertEquals(fixture.length - 2, after.length)
    }

    @Test
    fun atTheGamesDefaultsAListEntryMovesValueAndIndexTogether() {
        val (after, count) = run(defaults())
        assertEquals("Low" to 0, entry(after, "CrowdDensity"))
        assertEquals("Low" to 0, entry(after, "CascadedShadowsRange"))
        assertEquals(4, count.applied)
        assertEquals(0, count.skipped)
    }
}
