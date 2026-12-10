package app.gamenative.utils

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class SteamUtilsBaseAppLibraryTest {

    private lateinit var tempDir: File
    private lateinit var steamappsDir: File
    private lateinit var commonDir: File
    private lateinit var baseInstall: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("base_app_library_").toFile()
        steamappsDir = File(tempDir, "steamapps")
        commonDir = File(steamappsDir, "common").apply { mkdirs() }
        baseInstall = File(tempDir, "install/Terraria").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `a dangling symlink is replaced`() {
        val link = File(commonDir, "Terraria").toPath()
        Files.createSymbolicLink(link, File(tempDir, "gone/Terraria").toPath())

        assertTrue(SteamUtils.linkAppDir(link, baseInstall.toPath()))
        assertEquals(baseInstall.toPath(), Files.readSymbolicLink(link))
    }

    @Test
    fun `a real folder is never replaced`() {
        val folder = File(commonDir, "Terraria").apply { mkdirs() }
        File(folder, "keep.txt").writeText("x")

        assertFalse(SteamUtils.linkAppDir(folder.toPath(), baseInstall.toPath()))
        assertFalse(Files.isSymbolicLink(folder.toPath()))
        assertTrue(File(folder, "keep.txt").isFile)
    }

    @Test
    fun `a linked base is recorded once`() {
        val write: (Int) -> String? = { id ->
            SteamUtils.linkAppDir(File(commonDir, "Terraria").toPath(), baseInstall.toPath())
            File(steamappsDir, "appmanifest_$id.acf").writeText("acf")
            "Terraria"
        }

        assertTrue(SteamUtils.syncBaseAppLibrary(steamappsDir, 1281930, "tModLoader", 105600, write))
        assertEquals(mapOf(105600 to "Terraria"), SteamUtils.readLinkedBaseApps(steamappsDir))
        assertFalse(SteamUtils.syncBaseAppLibrary(steamappsDir, 1281930, "tModLoader", 105600, write))
    }

    @Test
    fun `a base that no longer applies is removed`() {
        val link = File(commonDir, "Terraria").toPath()
        Files.createSymbolicLink(link, baseInstall.toPath())
        val manifest = File(steamappsDir, "appmanifest_105600.acf").apply { writeText("acf") }
        File(steamappsDir, ".gamenative_base_apps").writeText("105600\tTerraria\n")

        assertTrue(SteamUtils.syncBaseAppLibrary(steamappsDir, 1281930, "tModLoader", null) { null })

        assertFalse(manifest.exists())
        assertFalse(Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertTrue(baseInstall.isDirectory)
        assertTrue(SteamUtils.readLinkedBaseApps(steamappsDir).isEmpty())
    }

    @Test
    fun `cleanup leaves a real folder with the recorded name`() {
        val folder = File(commonDir, "Terraria").apply { mkdirs() }
        File(steamappsDir, ".gamenative_base_apps").writeText("105600\tTerraria\n")

        SteamUtils.syncBaseAppLibrary(steamappsDir, 1281930, "tModLoader", null) { null }

        assertTrue(folder.isDirectory)
    }

    @Test
    fun `base app paths are replaced in place and stay stable`() {
        val ini = "[app::dlcs]\nunlock_all=0\n\n[app::paths]\n1281930=./steamapps/common/tModLoader\n\n[app::cloud_save::general]\ncreate_default_dir=1\n"
        val line = "105600=C:\\Program Files (x86)\\Steam\\steamapps\\common\\Terraria"

        val withBase = SteamUtils.withBaseAppPaths(ini, listOf(line))
        assertEquals(
            "[app::dlcs]\nunlock_all=0\n\n[app::paths]\n1281930=./steamapps/common/tModLoader\n$line\n\n[app::cloud_save::general]\ncreate_default_dir=1\n",
            withBase,
        )
        assertEquals(withBase, SteamUtils.withBaseAppPaths(withBase, listOf(line)))
        assertEquals(ini, SteamUtils.withBaseAppPaths(withBase, emptyList()))
    }
}
