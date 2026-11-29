package app.gamenative.optimize

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A relative step with only_existing ops that takes every entry to the first item of its list (or off) on a real
 * UserSettings.json, trimmed to its graphics groups.
 */
class OptimizeCyberpunkSettingsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val names = listOf(
        "CrowdDensity", "TextureQuality", "ShadowMeshQuality", "LocalShadowsQuality", "CascadedShadowsRange", "VolumetricCloudsQuality",
        "MaxDynamicDecals", "ScreenSpaceReflectionsQuality", "SubsurfaceScatteringQuality", "AmbientOcclusion", "ColorPrecision",
        "GlobalIlluminationRange", "MirrorQuality", "LODPreset", "DepthOfField", "LensFlares", "ContactShadows", "FacialTangentUpdates",
        "Anisotropy", "RayTracing", "RayTracedReflections", "RayTracedSunShadows", "RayTracedLocalShadows", "RayTracedLighting",
        "MotionBlur", "FilmGrain", "ChromaticAberration", "Vignette", "RayTracedPathTracing", "RayTracedPathTracingForPhotoMode",
    )

    private fun key(name: String) = "**[name=$name].value|values|index"

    private val lever = Lever.EngineFile(
        "{localAppDataPath}/CD Projekt Red/Cyberpunk 2077/UserSettings.json", "json", "UTF8UnixLF", false,
        names.map { name -> FileOp("set", "", key(name), "0", listOf("0", "1", "2", "3"), "less", onlyExisting = true) },
    )

    private fun fixture(name: String): String =
        javaClass.getResourceAsStream("/optimize/$name")!!.bufferedReader(Charsets.UTF_8).use { it.readText() }

    private class Run(val before: String, val after: String, val count: OptimizeApplier.OpCount)

    private fun run(name: String): Run {
        val home = tmp.newFolder()
        val file = File(home, "AppData/Local/CD Projekt Red/Cyberpunk 2077/UserSettings.json").apply { parentFile!!.mkdirs() }
        val before = fixture(name)
        file.writeText(before)
        val count = OptimizeApplier.OpCount()
        OptimizeApplier.applyFile(0, lever, PathRoots(null, null, home), tmp.newFolder(), true, count)
        return Run(before, file.readText(), count)
    }

    /** name -> (value, index) of the first entry with that name, as the file holds them. */
    private fun options(text: String): Map<String, Pair<Any?, Any?>> {
        val out = LinkedHashMap<String, Pair<Any?, Any?>>()
        val data = JSONObject(text).getJSONArray("data")
        for (g in 0 until data.length()) {
            val options = data.getJSONObject(g).getJSONArray("options")
            for (o in 0 until options.length()) {
                val e = options.getJSONObject(o)
                out.putIfAbsent(e.getString("name"), e.opt("value") to e.opt("index"))
            }
        }
        return out
    }

    private fun written(run: Run): Set<String> {
        val before = options(run.before)
        val after = options(run.after)
        return before.keys.filter { before[it] != after[it] }.toSet()
    }

    private fun assertConsistent(text: String) {
        val data = JSONObject(text).getJSONArray("data")
        for (g in 0 until data.length()) {
            val options = data.getJSONObject(g).getJSONArray("options")
            for (o in 0 until options.length()) {
                val e = options.getJSONObject(o)
                val values = e.optJSONArray("values") ?: continue
                if (e.optInt("index", -1) < 0) continue
                assertEquals(e.getString("name"), values.get(e.getInt("index")), e.get("value"))
            }
        }
    }

    @Test
    fun theDevicesFileTakesEveryEntryAboveItsTargetWithValueAndIndexTogether() {
        val run = run("cyberpunk_usersettings.json")
        val expected = setOf(
            "LocalShadowsQuality", "CascadedShadowsRange", "VolumetricCloudsQuality", "ScreenSpaceReflectionsQuality", "AmbientOcclusion",
            "LensFlares", "ContactShadows", "FacialTangentUpdates", "Anisotropy", "Vignette",
        )
        assertEquals(expected, written(run))
        assertEquals(10, run.count.applied)
        assertEquals(mapOf(OptimizeApplier.SKIP_NOT_LOWER to 19, OptimizeApplier.SKIP_ABSENT to 1), run.count.reasons.toMap())
        assertConsistent(run.after)
        assertEquals("Low" to 0, options(run.after)["CascadedShadowsRange"])
        assertEquals("Off" to 0, options(run.after)["AmbientOcclusion"])
        assertEquals(false to null, options(run.after)["Vignette"])
        // Only the changed values differ: the rest of the file keeps its bytes.
        assertEquals(run.before.length - 2, run.after.length)
    }

    @Test
    fun atTheGamesDefaultsEveryEntryAboveItsTargetIsWritten() {
        val run = run("cyberpunk_usersettings_defaults.json")
        val expected = setOf(
            "CrowdDensity", "TextureQuality", "ShadowMeshQuality", "CascadedShadowsRange", "VolumetricCloudsQuality", "MaxDynamicDecals",
            "ScreenSpaceReflectionsQuality", "SubsurfaceScatteringQuality", "AmbientOcclusion", "LODPreset", "DepthOfField", "LensFlares",
            "ContactShadows", "FacialTangentUpdates", "MotionBlur", "FilmGrain", "ChromaticAberration", "Vignette",
        )
        assertEquals(expected, written(run))
        assertEquals(mapOf(OptimizeApplier.SKIP_NOT_LOWER to 11, OptimizeApplier.SKIP_ABSENT to 1), run.count.reasons.toMap())
        assertConsistent(run.after)
        assertEquals("Low" to 0, options(run.after)["CrowdDensity"])
        assertEquals(run.before.length - 13, run.after.length)
        val skipped = (0 until run.count.skippedKeys.length()).map { run.count.skippedKeys.getJSONObject(it) }
        assertTrue(skipped.any { it.getString("key") == key("GlobalIlluminationRange") && it.getString("reason") == OptimizeApplier.SKIP_ABSENT })
        assertTrue(skipped.all { it.getInt("lever") == 0 })
    }
}
