package app.gamenative.utils

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeCaptureTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val sha = "0123456789abcdef".repeat(4)

    @Test
    fun `recorder urls are fixed`() {
        assertEquals("https://downloads.gamenative.app/runtime-recorders/$sha/mono-profiler-gnmethods.dll", RuntimeCapture.recorderUrl(sha))
        assertEquals("https://downloads.gamenative.app/runtime-recorders/dotnet/gn-clr-recorder.dll", RuntimeCapture.recorderUrl(null))
    }

    @Test
    fun `reads sha256 files`() {
        assertEquals(sha, RuntimeCapture.parseSha256File("$sha\n"))
        assertEquals(sha, RuntimeCapture.parseSha256File("${sha.uppercase()}  gn-clr-recorder.dll"))
        assertNull(RuntimeCapture.parseSha256File(""))
        assertNull(RuntimeCapture.parseSha256File("not a hash"))
    }

    @Test
    fun `never overwrites an existing file`() {
        val dir = tmp.newFolder("game")
        assertEquals(File(dir, "mono-profiler-gnmethods.dll"), RuntimeCapture.recorderTarget(dir))
        File(dir, "Mono-Profiler-GNMethods.DLL").writeText("game file")
        assertNull(RuntimeCapture.recorderTarget(dir))
    }

    @Test
    fun `finds a Unity runtime and the folder of its executable`() {
        val game = tmp.newFolder("Game")
        val runtime = File(File(game, "MonoBleedingEdge/EmbedRuntime").apply { mkdirs() }, "mono-2.0-bdwgc.dll").apply { writeText("x") }
        assertEquals(runtime, RuntimeCapture.findRuntime(game))
        assertEquals(game, RuntimeCapture.exeDir(game, "", runtime))

        File(game, "bin").mkdirs()
        File(game, "bin/Game.exe").writeText("x")
        assertEquals(File(game, "bin"), RuntimeCapture.exeDir(game, "bin\\game.exe", runtime))
    }

    @Test
    fun `finds a dotnet runtime`() {
        val game = tmp.newFolder("Net")
        val runtime = File(game, "CoreCLR.dll").apply { writeText("x") }
        assertEquals(runtime, RuntimeCapture.findRuntime(game))
        assertNull(RuntimeCapture.findRuntime(tmp.newFolder("Empty")))
    }

    @Test
    fun `recorders write into the code map directory with forward slashes`() {
        val dir = "C:/users/xuser/AppData/Local/fex-emu/codemap/new"
        assertEquals("gnmethods:$dir", RuntimeCapture.MONO_ENV["MONO_PROFILE"])
        assertEquals(dir, RuntimeCapture.DOTNET_ENV["GN_RUNTIME_CAPTURE_OUTPUT"])
        for (prefix in listOf("CORECLR_", "DOTNET_")) {
            assertEquals("1", RuntimeCapture.DOTNET_ENV["${prefix}ENABLE_PROFILING"])
            assertEquals("{6E1D5A9C-3B7F-4C2E-9A41-7D0B8F52C3E6}", RuntimeCapture.DOTNET_ENV["${prefix}PROFILER"])
            assertEquals("C:/users/xuser/AppData/Local/gamenative/runtime-capture/gn-clr-recorder.dll", RuntimeCapture.DOTNET_ENV["${prefix}PROFILER_PATH_64"])
        }
        assertFalse((RuntimeCapture.MONO_ENV + RuntimeCapture.DOTNET_ENV).values.any { it.contains('\\') })
    }

    @Test
    fun `anti-cheat markers are found in the install directory`() {
        val game = tmp.newFolder("Plain")
        File(game, "Game.exe").writeText("x")
        assertFalse(RuntimeCapture.hasAnticheatMarkers(game))
        File(game, "EasyAntiCheat").mkdirs()
        assertTrue(RuntimeCapture.hasAnticheatMarkers(game))
        val be = tmp.newFolder("Be")
        File(be, "Bin").mkdirs()
        File(be, "Bin/Game_BE.exe").writeText("x")
        assertTrue(RuntimeCapture.hasAnticheatMarkers(be))
        val guarded = tmp.newFolder("Protected")
        File(guarded, "start_protected_game.exe").writeText("x")
        assertTrue(RuntimeCapture.hasAnticheatMarkers(guarded))
    }
}
