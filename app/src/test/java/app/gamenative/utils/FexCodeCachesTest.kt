package app.gamenative.utils

import com.winlator.container.Container
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FexCodeCachesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val build = "2611-gn-13/0b8d41b0fd9502cc"

    private fun container(): Container = Container("STEAM_2187220").apply { rootDir = tmp.newFolder("home") }

    private fun state(container: Container, vararg images: Pair<String, Int>): JSONObject {
        val maps = File(container.rootDir, ".wine/drive_c/users/xuser/AppData/Local/fex-emu/gamenative/maps").apply { mkdirs() }
        val entries = JSONObject()
        for ((key, blocks) in images) {
            File(maps, "$key.bin").writeBytes(ByteArray(12))
            entries.put(key, JSONObject().put("name", "$key.dll").put("bits", 64).put("blocks", blocks))
        }
        return JSONObject().put("build", build).put("images", entries)
    }

    private fun selected(container: Container, state: JSONObject) = FexCodeCaches.selectImages(container, state, log = false).images.map { it.first }

    @Test
    fun `an image marked not cacheable is skipped by both builds even after its map grows`() {
        val container = container()
        val state = state(container, "62830b5a420e6c65" to 61518, "4f6e7b588015cccf" to 1060)
        state.getJSONObject("images").getJSONObject("62830b5a420e6c65").put("uncacheableBlocks", 61518).put("blocks", 70000)
        assertEquals(listOf("4f6e7b588015cccf"), selected(container, state))
    }

    @Test
    fun `the other images still compile, smallest first`() {
        val container = container()
        val state = state(container, "62830b5a420e6c65" to 61518, "4f6e7b588015cccf" to 1060, "6623d8bc646d3f73" to 396)
        assertEquals(listOf("6623d8bc646d3f73", "4f6e7b588015cccf", "62830b5a420e6c65"), selected(container, state))
        state.getJSONObject("images").getJSONObject("4f6e7b588015cccf").put("uncacheableBlocks", 1060)
        assertEquals(listOf("6623d8bc646d3f73", "62830b5a420e6c65"), selected(container, state))
    }

    @Test
    fun `a new FEX build or setting clears the mark`() {
        val container = container()
        val state = state(container, "62830b5a420e6c65" to 61518)
        val entry = state.getJSONObject("images").getJSONObject("62830b5a420e6c65").put("uncacheableBlocks", 61518)
        assertFalse(FexCodeCaches.invalidateIfBuildChanged(container, state, build))
        assertEquals(emptyList<String>(), selected(container, state))
        assertTrue(FexCodeCaches.invalidateIfBuildChanged(container, state, "2612-gn-1/0b8d41b0fd9502cc"))
        assertFalse(entry.has("uncacheableBlocks"))
        assertEquals(listOf("62830b5a420e6c65"), selected(container, state))
    }

    @Test
    fun `a compile stopped by a launch or Skip is not judged`() {
        assertNull(FexCodeCaches.stuckReason(61518, 216_500, "E D4 Some other error\n"))
        assertNull(FexCodeCaches.stuckReason(327_000, 590_000, ""))
        val few = (1..10).joinToString("\n") { "E D4 Invalid instruction in entry block: %X".format(0x101FFDE30 + it) }
        assertNull(FexCodeCaches.stuckReason(61518, 30_000, few))
    }

    @Test
    fun `a compile that hits many invalid entry blocks is judged stuck`() {
        // Every address is logged twice; only distinct entries count.
        val output = (1..70).flatMap {
            val line = "E D4 Invalid instruction in entry block: %X".format(0x102120000 + it * 16)
            listOf(line, line)
        }.joinToString("\n")
        assertNotNull(FexCodeCaches.stuckReason(61518, 30_000, output))
        assertNull(FexCodeCaches.stuckReason(100_000, 30_000, output))
    }

    @Test
    fun `a compile that spends its whole time budget is judged stuck`() {
        val budget = FexCodeCaches.imageBudgetMs(61518)
        assertTrue(budget in 216_500 until 423_600)
        assertNull(FexCodeCaches.stuckReason(61518, budget - 1, ""))
        assertNotNull(FexCodeCaches.stuckReason(61518, budget, ""))
    }
}
