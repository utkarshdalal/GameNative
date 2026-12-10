package app.gamenative.utils

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DotNetCoreDetectorTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun touch(path: String) = File(tmp.root, path).apply { parentFile?.mkdirs(); writeText("") }

    @Test
    fun runtimeConfigInRootIsFound() {
        touch("Game.exe")
        touch("Game.runtimeconfig.json")
        assertTrue(DotNetCoreDetector.isDotNetCore(tmp.root))
    }

    @Test
    fun runtimeFilesOneLevelDownAreFound() {
        touch("start.bat")
        touch("bin/Game.RuntimeConfig.json")
        assertTrue(DotNetCoreDetector.isDotNetCore(tmp.root))
    }

    @Test
    fun coreclrOneLevelDownIsFound() {
        touch("runtime/coreclr.dll")
        assertTrue(DotNetCoreDetector.isDotNetCore(tmp.root))
    }

    @Test
    fun gameWithoutMarkersIsNotDotNetCore() {
        touch("Game.exe")
        touch("Game.exe.config")
        touch("Data/mono.dll")
        assertFalse(DotNetCoreDetector.isDotNetCore(tmp.root))
    }

    @Test
    fun markersDeeperThanOneSubfolderAreIgnored() {
        touch("a/b/Game.runtimeconfig.json")
        touch("a/b/hostfxr.dll")
        assertFalse(DotNetCoreDetector.isDotNetCore(tmp.root))
    }

    @Test
    fun missingDirectoryIsNotDotNetCore() {
        assertFalse(DotNetCoreDetector.isDotNetCore(File(tmp.root, "missing")))
    }

    @Test
    fun aFolderNamedLikeAMarkerDoesNotCount() {
        File(tmp.root, "coreclr.dll").mkdirs()
        assertFalse(DotNetCoreDetector.isDotNetCore(tmp.root))
    }
}
