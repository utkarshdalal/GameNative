package app.gamenative.optimize

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OptimizeSkipReasonsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var home: File
    private lateinit var roots: PathRoots

    @Before
    fun setUp() {
        home = tmp.newFolder("home")
        roots = PathRoots(null, null, home)
    }

    private fun file(name: String, text: String): File = File(home, "Documents/$name").apply {
        parentFile!!.mkdirs()
        writeText(text)
    }

    private fun lever(name: String, format: String, vararg ops: FileOp, create: Boolean = false) =
        Lever.EngineFile("{documentsPath}/$name", format, "default", create, ops.toList())

    private fun step(section: String, key: String, value: String, vararg ladder: String, down: Int? = null, default: String? = null, onlyExisting: Boolean = false) =
        FileOp("set", section, key, value, ladder.toList(), "less", onlyExisting, down, default = default)

    private fun reasonsOf(count: OptimizeApplier.OpCount): Map<String, String> =
        (0 until count.skippedKeys.length()).map { count.skippedKeys.getJSONObject(it) }.associate { it.getString("key") to it.getString("reason") }

    @Test
    fun everySkippedKeyHasOneReasonWhereItWasDecided() {
        val ini = file("game.ini", "[Video]\nShadows=1\nGrass=3\nFog=high\nLod=0\nTrees=3\n")
        val count = OptimizeApplier.OpCount()
        val ops = arrayOf(
            step("Video", "Shadows", "2", "0", "1", "2", "3"),
            step("Video", "Missing", "1", "0", "1", "2", "3", onlyExisting = true),
            step("Video", "Lod", "0", "0", "1", "2", "3", down = 1),
            step("Video", "Grass", "1", "0", "1", "2", "3"),
            FileOp("set", "Video", "Trees", " 1", listOf("0", "1", "2", "3"), "less"),
        )
        OptimizeApplier.applyFile(0, lever("game.ini", "ini", *ops), roots, tmp.newFolder(), true, count)
        assertEquals(1, count.applied)
        assertEquals(4, count.skipped)
        assertEquals(
            mapOf(
                "Shadows" to OptimizeApplier.SKIP_NOT_LOWER,
                "Missing" to OptimizeApplier.SKIP_ABSENT,
                "Lod" to OptimizeApplier.SKIP_AT_FLOOR,
                "Trees" to OptimizeApplier.SKIP_UNWRITABLE,
            ),
            reasonsOf(count),
        )
        assertEquals(count.skipped, count.reasons.values.sum())
        val f = count.files.getJSONObject(0)
        assertEquals(0, f.getInt("lever"))
        assertTrue(f.getBoolean("found"))
        assertFalse(f.getBoolean("created"))
        assertEquals(1, f.getInt("applied"))
        assertEquals(4, f.getInt("skipped"))
        assertEquals("Grass=1", ini.readLines()[2])
    }

    @Test
    fun anEntryTheFileHoldsButCannotPlaceIsUnreadable() {
        file("s.json", "{\"o\": [{\"name\": \"Upscaler\", \"value\": \"Auto\", \"index\": 0}]}")
        val count = OptimizeApplier.OpCount()
        val op = step("", "**[name=Upscaler].value|values|index", "0", "0", "1", onlyExisting = true)
        assertNull(OptimizeApplier.applyFile(0, lever("s.json", "json", op), roots, tmp.newFolder(), true, count))
        assertEquals(mapOf(OptimizeApplier.SKIP_UNREADABLE to 1), count.reasons.toMap())
    }

    @Test
    fun aMissingFileSkipsEveryOpAsNoFile() {
        val count = OptimizeApplier.OpCount()
        val ops = Array(70) { step("S", "k$it", "1", "0", "1") }
        assertNull(OptimizeApplier.applyFile(2, lever("none.ini", "ini", *ops), roots, tmp.newFolder(), true, count))
        assertEquals(1, count.missing)
        assertEquals(70, count.skipped)
        assertEquals(mapOf(OptimizeApplier.SKIP_NO_FILE to 70), count.reasons.toMap())
        assertEquals(OptimizeApplier.MAX_SKIPPED_KEYS, count.skippedKeys.length())
        val f = count.files.getJSONObject(0)
        assertEquals(2, f.getInt("lever"))
        assertFalse(f.getBoolean("found"))
        val detail = count.detail()!!
        assertEquals(70, detail.getJSONObject("skipped_reasons").getInt(OptimizeApplier.SKIP_NO_FILE))
        assertFalse(detail.toString().contains(home.absolutePath))
    }

    @Test
    fun nothingSkippedSaysNothing() {
        assertNull(OptimizeApplier.OpCount().detail())
    }

    @Test
    fun anAbsentKeyComparesAgainstItsDefaultAndIsAdded() {
        val ini = file("game.ini", "[Video]\nShadows=3\n")
        val count = OptimizeApplier.OpCount()
        OptimizeApplier.applyFile(
            0,
            lever(
                "game.ini", "ini",
                step("Video", "Grass", "1", "0", "1", "2", "3", default = "3"),
                step("Video", "Fog", "2", "0", "1", "2", "3", default = "1"),
                step("Effects", "Bloom", "0", "0", "1", default = "1"),
            ),
            roots, tmp.newFolder(), true, count,
        )
        assertEquals(mapOf(OptimizeApplier.SKIP_NOT_LOWER to 1), count.reasons.toMap())
        val text = ini.readText()
        assertEquals("1", IniFormat.read(text, FileOp("set", "Video", "Grass", "")))
        assertNull(IniFormat.read(text, FileOp("set", "Video", "Fog", "")))
        assertEquals("0", IniFormat.read(text, FileOp("set", "Effects", "Bloom", "")))
    }

    @Test
    fun aJsonKeyIsAddedOnlyWhenTheOpMayCreateIt() {
        val json = file("s.json", "{\n  \"video\": {\n    \"shadows\": 3\n  }\n}\n")
        val count = OptimizeApplier.OpCount()
        OptimizeApplier.applyFile(
            0,
            lever(
                "s.json", "json",
                step("", "video.grass", "1", "0", "1", "2", "3", default = "3").copy(create = true),
                step("", "video.fog", "1", "0", "1", "2", "3", default = "3"),
            ),
            roots, tmp.newFolder(), true, count,
        )
        assertEquals(mapOf(OptimizeApplier.SKIP_ABSENT to 1), count.reasons.toMap())
        assertEquals("1", JsonFormat.read(json.readText(), FileOp("set", "", "video.grass", "")))
        assertNull(JsonFormat.read(json.readText(), FileOp("set", "", "video.fog", "")))
    }

    @Test
    fun theServedDefaultIsReadFromTheOp() {
        val op = FileOp.fromJson(JSONObject("{\"op\":\"set\",\"section\":\"S\",\"key\":\"k\",\"value\":\"1\",\"default\":2}"))!!
        assertEquals("2", op.default)
        assertNull(FileOp.fromJson(JSONObject("{\"op\":\"set\",\"key\":\"k\",\"value\":\"1\"}"))!!.default)
    }

    @Test
    fun aQuotedIniValueIsComparedAndWrittenInItsQuotes() {
        // The settings file a GameMaker game wrote on a device, trimmed to its last sections.
        val body = "[effects]\r\nvibrations=\"1.000000\"\r\n[graphics]\r\nfilter=\"0.000000\"\r\nvsync=\"0.000000\"\r\n" +
            "resolution=\"4.000000\"\r\n[audio]\r\nmusic=\"10.000000\"\r\n"
        val ini = file("config.ini", body)
        val count = OptimizeApplier.OpCount()
        val written = lever(
            "config.ini", "ini",
            step("graphics", "resolution", "2.000000", "1.000000", "2.000000", "4.000000"),
            step("graphics", "filter", "1.000000", "0.000000", "1.000000"),
        )
        val record = OptimizeApplier.applyFile(0, written, roots, tmp.newFolder(), true, count)!!
        assertEquals(body.replace("resolution=\"4.000000\"", "resolution=\"2.000000\""), ini.readText())
        assertEquals(mapOf(OptimizeApplier.SKIP_NOT_LOWER to 1), count.reasons.toMap())
        // The kept step reads its quoted value back as written, not as reset by the game.
        assertEquals(0, OptimizeApplier.reverifyFile(record, written)!!.reset)
    }

    @Test
    fun anOpThatCarriesItsOwnQuotesIsWrittenAsItIs() {
        val ini = file("config.ini", "[Graphics]\nResolutionPercent = \"80\"\n")
        OptimizeApplier.applyFile(
            0, lever("config.ini", "ini", step("Graphics", "ResolutionPercent", "\"50\"", "\"50\"", "\"80\"", "\"100\"")),
            roots, tmp.newFolder(), true, OptimizeApplier.OpCount(),
        )
        assertEquals("[Graphics]\nResolutionPercent = \"50\"\n", ini.readText())
    }
}
