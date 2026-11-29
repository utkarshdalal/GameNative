package app.gamenative.optimize

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Which of a lever's served candidates led to the file it wrote, as reported in the outcome's files entry. */
class OptimizeFoundCandidateTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var roots: PathRoots
    private lateinit var local: File

    @Before
    fun setUp() {
        val prefix = File(tmp.root, "xuser-1/.wine").also { it.mkdirs() }
        val home = File(prefix, "drive_c/users/xuser").also { it.mkdirs() }
        local = File(home, "AppData/Local").also { it.mkdirs() }
        roots = PathRoots(File(tmp.root, "games/Arena").also { it.mkdirs() }, prefix, home)
    }

    private fun file(path: File, mtime: Long? = null): File = path.also {
        it.parentFile?.mkdirs()
        it.writeText("[S]\nk=3\n")
        if (mtime != null) it.setLastModified(mtime)
    }

    private fun lever(path: String, vararg alternatives: String, create: Boolean = false, pickNewest: Boolean = false) = Lever.EngineFile(
        path, "ini", "default", create, listOf(FileOp("set", "S", "k", "1")),
        pathAlternatives = alternatives.toList(), pickNewest = pickNewest,
    )

    private fun entry(index: Int, lever: Lever.EngineFile, dirs: MutableMap<Int, File> = mutableMapOf()): JSONObject {
        val count = OptimizeApplier.OpCount()
        OptimizeApplier.applyFile(index, lever, roots, tmp.newFolder(), false, count, dirs)
        return count.files.getJSONObject(0)
    }

    @Test
    fun theFirstExistingCandidate() {
        file(File(local, "Arena/b.ini"))
        file(File(local, "Arena/c.ini"))
        val lever = lever("{localAppDataPath}/Arena/a.ini", "{localAppDataPath}/Arena/b.ini", "{localAppDataPath}/Arena/c.ini")
        assertEquals(1, OptimizeApplier.leverTarget(roots, lever)?.candidate)
        val f = entry(0, lever)
        assertTrue(f.getBoolean("found"))
        assertEquals(1, f.getInt("candidate"))
    }

    @Test
    fun theRememberedCandidateToCreate() {
        File(local, "Arena/Saved").mkdirs()
        File(local, "Arena/Other").mkdirs()
        val lever = lever(
            "{localAppDataPath}/Missing/a.ini", "{localAppDataPath}/Arena/Saved/a.ini", "{localAppDataPath}/Arena/Other/a.ini",
            create = true,
        )
        val f = entry(0, lever)
        assertTrue(f.getBoolean("created"))
        assertEquals(1, f.getInt("candidate"))
        assertTrue(File(local, "Arena/Saved/a.ini").isFile)
    }

    @Test
    fun anExistingLaterCandidateOverTheRememberedOneToCreate() {
        File(local, "Arena/Saved").mkdirs()
        file(File(local, "Arena/Other/a.ini"))
        val lever = lever("{localAppDataPath}/Arena/Saved/a.ini", "{localAppDataPath}/Arena/Other/a.ini", create = true)
        val f = entry(0, lever)
        assertTrue(f.getBoolean("found"))
        assertEquals(1, f.getInt("candidate"))
        assertFalse(File(local, "Arena/Saved/a.ini").exists())
    }

    @Test
    fun theNewestCandidate() {
        file(File(local, "Arena/Windows/a.ini"), 1_000_000L)
        file(File(local, "Arena/WinGDK/a.ini"), 2_000_000L)
        val paths = arrayOf("{localAppDataPath}/Arena/Windows/a.ini", "{localAppDataPath}/Arena/Missing/a.ini", "{localAppDataPath}/Arena/WinGDK/a.ini")
        assertEquals(2, entry(0, lever(paths[0], paths[1], paths[2], pickNewest = true)).getInt("candidate"))
        File(local, "Arena/WinGDK/a.ini").setLastModified(2_000_000L)
        File(local, "Arena/Windows/a.ini").setLastModified(3_000_000L)
        assertEquals(0, entry(0, lever(paths[0], paths[1], paths[2], pickNewest = true)).getInt("candidate"))
    }

    @Test
    fun aCandidateNextToAnEarlierLever() {
        file(File(local, "Arena/Saved/Config/Windows/GameUserSettings.ini"))
        val dirs = mutableMapOf<Int, File>()
        val first = entry(0, lever("{localAppDataPath}/Arena/Saved/Config/**/GameUserSettings.ini"), dirs)
        assertEquals(0, first.getInt("candidate"))
        val engine = lever("{localAppDataPath}/Missing/Engine.ini", "{dirOf:0}/Engine.ini", create = true)
        val created = entry(1, engine, dirs)
        assertTrue(created.getBoolean("created"))
        assertEquals(1, created.getInt("candidate"))
        val found = entry(1, engine, dirs)
        assertTrue(found.getBoolean("found"))
        assertEquals(1, found.getInt("candidate"))
    }

    @Test
    fun noFileNoCandidate() {
        val f = entry(0, lever("{localAppDataPath}/Missing/a.ini", "{localAppDataPath}/Gone/a.ini"))
        assertFalse(f.getBoolean("found"))
        assertFalse(f.has("candidate"))
        val count = OptimizeApplier.OpCount()
        count.file(3, found = true, created = false, applied = 1, skipped = 0)
        assertFalse(count.files.getJSONObject(0).has("candidate"))
    }

    private fun served(path: String, vararg alternatives: String) = Lever.parse(
        JSONObject()
            .put("lever_type", "engine_file")
            .put(
                "payload",
                JSONObject()
                    .put("path", path)
                    .put("path_alternatives", JSONArray(alternatives.toList()))
                    .put("format", "ini")
                    .put("create_if_missing", true)
                    .put("ops", JSONArray().put(JSONObject().put("op", "set").put("section", "S").put("key", "k").put("value", "1"))),
            ),
    ) as Lever.EngineFile

    private fun strings(value: Any?): List<String> = when (value) {
        is JSONObject -> value.keys().asSequence().flatMap { strings(value.get(it)) + it }.toList()
        is JSONArray -> (0 until value.length()).flatMap { strings(value.get(it)) }
        is String -> listOf(value)
        else -> emptyList()
    }

    private fun assertNoDevicePath(json: JSONObject) {
        val all = strings(json)
        assertTrue(all.isNotEmpty())
        assertTrue(all.none { it.contains(tmp.root.absolutePath) || it.contains(tmp.root.canonicalPath) || it.contains("Saved/Config/Windows") })
    }

    @Test
    fun theServedPathsComeBackVerbatim() {
        file(File(local, "Arena/Saved/Config/Windows/GameUserSettings.ini"))
        val dirs = mutableMapOf<Int, File>()
        val wildcard = "{localAppDataPath}/Arena/Saved/Config/*/GameUserSettings.ini"
        val main = served("{localAppDataPath}/Missing/GameUserSettings.ini", wildcard)
        val count = OptimizeApplier.OpCount()
        OptimizeApplier.applyFile(0, main, roots, tmp.newFolder(), false, count, dirs)!!
        val nextTo = "{dirOf:0}/Engine.ini"
        val engine = served("{localAppDataPath}/Gone/Engine.ini", nextTo)
        OptimizeApplier.applyFile(1, engine, roots, tmp.newFolder(), false, count, dirs)!!
        OptimizeApplier.applyFile(2, served("{documentsPath}/None/**/a.ini"), roots, tmp.newFolder(), false, count, dirs)

        val first = count.files.getJSONObject(0)
        assertEquals("{localAppDataPath}/Missing/GameUserSettings.ini", first.getString("path"))
        assertEquals(wildcard, first.getString("found_path"))
        assertEquals(1, first.getInt("candidate"))
        val second = count.files.getJSONObject(1)
        assertEquals("{localAppDataPath}/Gone/Engine.ini", second.getString("path"))
        assertEquals(nextTo, second.getString("found_path"))
        assertTrue(second.getBoolean("created"))
        val missing = count.files.getJSONObject(2)
        assertEquals("{documentsPath}/None/**/a.ini", missing.getString("path"))
        assertFalse(missing.has("found_path"))
        assertFalse(missing.has("candidate"))

        assertNoDevicePath(count.detail()!!)
    }
}
