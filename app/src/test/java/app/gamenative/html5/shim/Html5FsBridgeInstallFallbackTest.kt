package app.gamenative.html5.shim

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Steam NW.js: the sandbox is the cloud save dir, the game's own files stay in the install dir.
class Html5FsBridgeInstallFallbackTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val saves by lazy { tmp.newFolder("saves") }
    private val install by lazy { tmp.newFolder("install") }

    private fun bridge(installRoot: File? = install) =
        Html5FsBridge("STEAM_368340", saves, installRoot = installRoot)

    private fun write(f: File, text: String) {
        f.parentFile?.mkdirs()
        f.writeText(text)
    }

    private fun names(json: String): List<String> = JSONArray(json).let { a -> List(a.length()) { a.getString(it) } }

    @Test
    fun readdirFindsInstallOnlyDir() {
        File(install, "assets/extension/post-game").mkdirs()
        File(install, "assets/extension/fish-gear").mkdirs()
        assertEquals(listOf("fish-gear", "post-game"), names(bridge().readdir("assets/extension/")))
    }

    @Test
    fun readdirMergesBothRoots() {
        write(File(install, "data/global.json"), "{}")
        write(File(saves, "data/slot1.json"), "x")
        assertEquals(listOf("global.json", "slot1.json"), names(bridge().readdir("data")))
    }

    @Test
    fun readsFallBackToInstall() {
        write(File(install, "assets/extension/post-game/post-game.json"), "{\"a\":1}")
        val b = bridge()
        assertTrue(b.exists("assets/extension/post-game/post-game.json"))
        assertEquals("{\"a\":1}", b.readFile("assets/extension/post-game/post-game.json", "utf8"))
        assertTrue(JSONObject(b.stat("assets/extension/post-game")).getBoolean("isDirectory"))
    }

    @Test
    fun sandboxWinsOverInstall() {
        File(install, "cc.save").writeText("install")
        File(saves, "cc.save").writeText("save")
        assertEquals("save", bridge().readFile("cc.save", "utf8"))
    }

    @Test
    fun writesNeverLandInInstall() {
        File(install, "data").mkdirs()
        assertTrue(bridge().writeFile("data/new.json", "x", "utf8"))
        assertTrue(File(saves, "data/new.json").exists())
        assertFalse(File(install, "data/new.json").exists())
    }

    @Test
    fun sandboxFileHidesInstallDir() {
        write(File(saves, "data"), "x")
        write(File(install, "data/global.json"), "{}")
        val b = bridge()
        assertFalse(JSONObject(b.stat("data")).getBoolean("isDirectory"))
        assertEquals(emptyList<String>(), names(b.readdir("data")))
    }

    @Test
    fun readdirDropsInstallCaseAliasOfSandboxName() {
        write(File(saves, "data/Slot1.json"), "x")
        write(File(install, "data/slot1.json"), "{}")
        write(File(install, "data/global.json"), "{}")
        assertEquals(listOf("Slot1.json", "global.json"), names(bridge().readdir("data")))
    }

    @Test
    fun noFallbackWithoutInstallRoot() {
        File(install, "assets/extension/post-game").mkdirs()
        assertEquals(emptyList<String>(), names(bridge(installRoot = null).readdir("assets/extension/")))
    }

    @Test
    fun fallbackRejectsEscape() {
        File(tmp.root, "secret.txt").writeText("no")
        assertFalse(bridge().exists("../secret.txt"))
    }
}
