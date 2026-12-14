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
        assertEquals("https://downloads.gamenative.app/runtime-recorders/mono/mono-profiler-gnmethods.dll", RuntimeCapture.recorderUrl(true))
        assertEquals("https://downloads.gamenative.app/runtime-recorders/dotnet/gn-clr-recorder.dll", RuntimeCapture.recorderUrl(false))
    }

    @Test
    fun `the Wine Mono recorder is the x86 build of the Mono profiler`() {
        assertEquals("https://downloads.gamenative.app/runtime-recorders/mono/mono-profiler-gnmethods-x86.dll", RuntimeCapture.Kind.WINE_MONO_X86.url)
        assertEquals(RuntimeCapture.recorderUrl(true), RuntimeCapture.Kind.MONO.url)
        assertEquals(RuntimeCapture.recorderUrl(false), RuntimeCapture.Kind.DOTNET.url)
    }

    /** A minimal PE image: one section holding a CLR header with [corFlags] (null: no CLR header). */
    private fun pe(file: File, machine: Int = 0x14c, magic: Int = 0x10b, corFlags: Int? = 0x3): File {
        val b = java.nio.ByteBuffer.allocate(0x400).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.putShort(0, 0x5a4d); b.putInt(0x3c, 0x80)
        b.putInt(0x80, 0x00004550); b.putShort(0x84, machine.toShort()); b.putShort(0x86, 1); b.putShort(0x94, 0xe0)
        val opt = 0x98
        b.putShort(opt, magic.toShort())
        if (corFlags != null) { b.putInt(opt + 0x60 + 14 * 8, 0x2008); b.putInt(opt + 0x60 + 14 * 8 + 4, 0x48) }
        val sec = opt + 0xe0
        b.putInt(sec + 8, 0x1000); b.putInt(sec + 12, 0x2000); b.putInt(sec + 16, 0x200); b.putInt(sec + 20, 0x200)
        if (corFlags != null) { b.putInt(0x208, 0x48); b.putInt(0x208 + 16, corFlags) }
        file.parentFile?.mkdirs()
        file.writeBytes(b.array())
        return file
    }

    @Test
    fun `recognizes a 32-bit dotnet framework executable`() {
        val game = tmp.newFolder("Terraria")
        // Terraria.exe and Celeste.exe: i386, CLR flags ILONLY | 32BITREQUIRED
        val exe = pe(File(game, "Terraria.exe"))
        assertTrue(RuntimeCapture.isNetFramework32(exe))
        assertEquals(exe, RuntimeCapture.wineMonoExe(game, "terraria.exe"))
        assertTrue(RuntimeCapture.isNetFramework32(pe(File(game, "Pref.exe"), corFlags = 0x20001)))
        assertTrue(RuntimeCapture.isNetFramework32(pe(File(game, "Mixed.exe"), corFlags = 0x0)))
        // AnyCPU IL-only runs as a 64-bit process; native and 64-bit images are not .NET Framework x86
        assertFalse(RuntimeCapture.isNetFramework32(pe(File(game, "AnyCpu.exe"), corFlags = 0x1)))
        assertFalse(RuntimeCapture.isNetFramework32(pe(File(game, "Native.exe"), corFlags = null)))
        assertFalse(RuntimeCapture.isNetFramework32(pe(File(game, "Game64.exe"), machine = 0x8664, magic = 0x20b)))
        assertFalse(RuntimeCapture.isNetFramework32(File(game, "notes.txt").apply { writeText("MZ") }))
        assertNull(RuntimeCapture.wineMonoExe(game, "AnyCpu.exe"))
        assertNull(RuntimeCapture.wineMonoExe(game, null))
        assertNull(RuntimeCapture.wineMonoExe(game, "missing.exe"))
        assertEquals(exe, RuntimeCapture.wineMonoExe(game, "A:\\Terraria.exe"))
        assertEquals(exe, RuntimeCapture.wineMonoExe(game, "a:/terraria.exe"))
        assertNull(RuntimeCapture.wineMonoExe(game, "D:\\Terraria.exe"))
    }

    @Test
    fun `reads sha256 files`() {
        assertEquals(sha, RuntimeCapture.parseSha256File("$sha\n"))
        assertEquals(sha, RuntimeCapture.parseSha256File("${sha.uppercase()}  gn-clr-recorder.dll"))
        assertEquals(sha, RuntimeCapture.parseSha256File("$sha  mono-profiler-gnmethods.dll\n"))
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
    fun `recorder libraries are recognized by name`() {
        assertTrue(RuntimeCapture.isRecorder("C:\\Games\\G\\Mono-Profiler-GNMethods.dll"))
        assertTrue(RuntimeCapture.isRecorder("C:/users/xuser/AppData/Local/gamenative/runtime-capture/gn-clr-recorder.dll"))
        assertFalse(RuntimeCapture.isRecorder("C:\\Games\\G\\mono-2.0-bdwgc.dll"))
    }
}
