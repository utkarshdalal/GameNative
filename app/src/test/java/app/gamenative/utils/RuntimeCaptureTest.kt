package app.gamenative.utils

import java.io.File
import org.junit.Assert.assertEquals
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
    fun `recorder url is fixed per runtime hash`() {
        assertEquals(
            "https://downloads.gamenative.app/runtime-recorders/$sha/mono-profiler-aot.dll",
            RuntimeCapture.recorderUrl(sha),
        )
    }

    @Test
    fun `reads sha256 files`() {
        assertEquals(sha, RuntimeCapture.parseSha256File("$sha\n"))
        assertEquals(sha, RuntimeCapture.parseSha256File("${sha.uppercase()}  mono-profiler-aot.dll"))
        assertNull(RuntimeCapture.parseSha256File(""))
        assertNull(RuntimeCapture.parseSha256File("not a hash"))
    }

    @Test
    fun `never overwrites an existing file`() {
        val dir = tmp.newFolder("game")
        assertEquals(File(dir, "mono-profiler-aot.dll"), RuntimeCapture.recorderTarget(dir))
        File(dir, "Mono-Profiler-AOT.DLL").writeText("game file")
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
    fun `switches write to the fixed output files in the prefix`() {
        val windowsDir = "C:\\users\\xuser\\AppData\\Local\\gamenative\\runtime-capture"
        assertEquals("aot:output=$windowsDir\\mono.aotprofile", RuntimeCapture.MONO_ENV["MONO_PROFILE"])
        assertEquals("$windowsDir\\dotnet.nettrace", RuntimeCapture.DOTNET_ENV["DOTNET_EventPipeOutputPath"])
        assertEquals("1", RuntimeCapture.DOTNET_ENV["DOTNET_EnableEventPipe"])
        assertEquals(".wine/drive_c/users/xuser/AppData/Local/gamenative/runtime-capture", RuntimeCapture.OUTPUT_DIR)
        assertTrue((RuntimeCapture.MONO_ENV + RuntimeCapture.DOTNET_ENV).values.all { v -> v.all { it.code in 0x20..0x7e } })
    }
}
