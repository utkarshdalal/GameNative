package app.gamenative.utils

import com.winlator.container.Container
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
        assertNull(FexCodeCaches.stuckReason(61518, 216_500, 0))
        assertNull(FexCodeCaches.stuckReason(327_000, 590_000, 0))
        assertNull(FexCodeCaches.stuckReason(61518, 30_000, 10))
    }

    @Test
    fun `a compile that hits many invalid entry blocks is judged stuck`() {
        assertEquals(61, FexCodeCaches.invalidEntryLimit(61518))
        assertEquals(32, FexCodeCaches.invalidEntryLimit(1060))
        assertNotNull(FexCodeCaches.stuckReason(61518, 2_000, 61))
        assertNull(FexCodeCaches.stuckReason(61518, 2_000, 60))
        assertNull(FexCodeCaches.stuckReason(100_000, 30_000, 70))
    }

    @Test
    fun `invalid entry blocks are read from the compiler output by address`() {
        assertEquals("102120A10", FexCodeCaches.invalidEntryAddress("E D4 Invalid instruction in entry block: 102120a10"))
        assertNull(FexCodeCaches.invalidEntryAddress("E D4 Some other error"))
    }

    @Test
    fun `a compile that spends its whole time budget is judged stuck`() {
        val budget = FexCodeCaches.imageBudgetMs(61518)
        assertTrue(budget in 216_500 until 423_600)
        assertNull(FexCodeCaches.stuckReason(61518, budget - 1, 0))
        assertNotNull(FexCodeCaches.stuckReason(61518, budget, 0))
    }

    private val x64Id = "0fb881bbfb5cc8f5"
    private val x86Id = "0fb9e1bbfb5cc8e2"
    private val x64Launcher = pe(0x6b1be1af, 0xc5000)
    private val x86Launcher = pe(0x6b1be1b8, 0xd3000)
    private val prefix = ".wine/drive_c"

    private fun pe(timeDateStamp: Int, sizeOfImage: Int): ByteArray {
        val buf = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0, 0x5a4d).putInt(0x3c, 0x80)
        buf.putInt(0x80, 0x4550).putInt(0x88, timeDateStamp).putInt(0x80 + 24 + 56, sizeOfImage)
        return buf.array()
    }

    private fun launcherState(container: Container): JSONObject {
        val state = state(container, x64Id to 67, x86Id to 311)
        val path = "\\??\\c:\\game\\launcher.exe".toByteArray()
        for (key in listOf(x64Id, x86Id)) {
            File(container.rootDir, "$prefix/users/xuser/AppData/Local/fex-emu/gamenative/maps/$key.bin").writeBytes(ByteArray(20) + path + 0)
        }
        for (bits in listOf(32, 64)) {
            File(container.rootDir, "$prefix/windows/system32/FEXOfflineCompiler$bits.exe").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(1)) }
        }
        return state
    }

    private fun placeLauncher(container: Container, bytes: ByteArray) =
        File(container.rootDir, "$prefix/Game/Launcher.exe").apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    private fun placeCache(container: Container, state: JSONObject, key: String, modified: Long): File {
        val cache = File(container.rootDir, "$prefix/users/xuser/AppData/Local/fex-emu/cache/launcher.exe-$key-0000000000000000")
        cache.parentFile!!.mkdirs()
        cache.writeBytes(ByteArray(8))
        cache.setLastModified(modified)
        val entry = state.getJSONObject("images").getJSONObject(key)
        entry.put("cacheName", cache.name).put("cacheSize", 8).put("builtBlocks", entry.getInt("blocks"))
        return cache
    }

    private fun toBuild(container: Container, state: JSONObject) =
        FexCodeCaches.withCompiler(container, FexCodeCaches.selectImages(container, state, log = false).images, log = false).map { it.first }

    @Test
    fun `the image id is the one FEX gives the file`() {
        val file = tmp.newFile().apply { writeBytes(x64Launcher) }
        assertEquals(x64Id, "%016x".format(FexImageId.of(file, "Launcher.exe")))
        file.writeBytes(x86Launcher)
        assertEquals(x86Id, "%016x".format(FexImageId.of(file, "launcher.exe")))
        file.writeBytes(ByteArray(512))
        assertNull(FexImageId.of(file, "launcher.exe"))
        file.writeBytes(ByteArray(10))
        assertNull(FexImageId.of(file, "launcher.exe"))
    }

    @Test
    fun `the name hash is XXH3 for every supported length`() {
        val expected = mapOf(
            4 to "6497a96f53a89890", 7 to "5a40dc3fd44c052f", 8 to "6f45a76842a96483", 9 to "e0dde4fc174590a0",
            16 to "3d3ccac9af14d8a8", 17 to "ca7f3571df47cacf", 32 to "721f9b13256c3123", 33 to "058046b5385c21f9",
            64 to "101fc40ce7f1f785", 65 to "1035caa3cab1636f", 97 to "997d5af28f0816ff", 128 to "3e99edc6c76f21c6",
        )
        for ((length, hash) in expected) {
            assertEquals(hash, "%016x".format(FexImageId.xxh3(ByteArray(length) { ('a' + it % 26).code.toByte() })))
        }
        assertNull(FexImageId.xxh3(ByteArray(3)))
        assertNull(FexImageId.xxh3(ByteArray(129)))
    }

    @Test
    fun `of two images at one path only the one the file is now gets compiled`() {
        val container = container()
        val state = launcherState(container)
        placeLauncher(container, x64Launcher)
        assertEquals(listOf(x64Id), toBuild(container, state))
        placeLauncher(container, x86Launcher)
        assertEquals(listOf(x86Id), toBuild(container, state))
        assertFalse(state.getJSONObject("images").getJSONObject(x64Id).has("uncacheableBlocks"))
        File(container.rootDir, "$prefix/Game/Launcher.exe").delete()
        assertEquals(emptyList<String>(), toBuild(container, state))
    }

    @Test
    fun `an app file recorded under Z with its host path is found`() {
        val container = container()
        val state = launcherState(container)
        val launcher = File(tmp.newFolder("helpers"), "launcher.exe").apply { writeBytes(x64Launcher) }
        File(container.rootDir, "$prefix/users/xuser/AppData/Local/fex-emu/gamenative/maps/$x64Id.bin")
            .writeBytes(ByteArray(20) + "\\??\\z:${launcher.canonicalPath.replace('/', '\\')}".toByteArray() + 0)
        assertEquals(listOf(x64Id), toBuild(container, state))
    }

    @Test
    fun `an unchecked cache is dropped when its file is another image or changed after it`() {
        val container = container()
        val state = launcherState(container)
        placeLauncher(container, x64Launcher).setLastModified(1_000_000L)
        val x64 = placeCache(container, state, x64Id, System.currentTimeMillis() - 60_000)
        val x86 = placeCache(container, state, x86Id, System.currentTimeMillis() + 60_000)
        assertTrue(FexCodeCaches.dropUnverifiedCaches(container, state))
        assertFalse(x64.exists())
        assertFalse(x86.exists())
        assertEquals(listOf(x64Id), toBuild(container, state))
        assertFalse(FexCodeCaches.dropUnverifiedCaches(container, state))
    }

    @Test
    fun `an unchecked cache is kept when its file is unchanged since`() {
        val container = container()
        val state = launcherState(container)
        placeLauncher(container, x64Launcher)
        val cache = placeCache(container, state, x64Id, System.currentTimeMillis() + 60_000)
        assertTrue(FexCodeCaches.dropUnverifiedCaches(container, state))
        assertTrue(cache.exists())
        assertFalse(FexCodeCaches.dropUnverifiedCaches(container, state))
    }

    @Test
    fun `checked caches of both images survive the file changing back and forth`() {
        val container = container()
        val state = launcherState(container)
        val caches = listOf(x64Id, x86Id).map { key ->
            placeCache(container, state, key, 1_000_000L).also { state.getJSONObject("images").getJSONObject(key).put("verified", true) }
        }
        for (launcher in listOf(x64Launcher, x86Launcher, x64Launcher)) {
            placeLauncher(container, launcher)
            assertFalse(FexCodeCaches.dropUnverifiedCaches(container, state))
            assertEquals(emptyList<String>(), toBuild(container, state))
        }
        assertTrue(caches.all { it.exists() })
    }
}
