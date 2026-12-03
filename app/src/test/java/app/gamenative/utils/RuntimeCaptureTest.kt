package app.gamenative.utils

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeCaptureTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val sha = "a".repeat(64)

    private fun recipeJson(
        name: String = "capture.dll",
        url: String = "https://example.com/capture.dll",
        place: String = "runtime",
        outputPath: String = "C:\\users\\xuser\\AppData\\Local\\capture\\%GAMEID%.txt",
        env: String = """{"DOTNET_JITSTDOUTFILE":"C:\\users\\xuser\\out.txt","MONO_ENV_OPTIONS":"--trace=N:none"}""",
    ) = """{"id":"mono-1","files":[{"name":"$name","url":"$url","sha256":"$sha","placeNextTo":"$place"}],
        |"env":$env,"outputs":[{"path":"${outputPath.replace("\\", "\\\\")}","kind":"jit-methods"}]}""".trimMargin()

    @Test
    fun `env allowlist takes runtime prefixes with short printable values`() {
        assertTrue(RuntimeCapture.isEnvAllowed("MONO_ENV_OPTIONS", "--aot"))
        assertTrue(RuntimeCapture.isEnvAllowed("DOTNET_JITSTDOUTFILE", "C:\\out.txt"))
        assertTrue(RuntimeCapture.isEnvAllowed("COMPlus_JITDUMP", "1"))
        assertFalse(RuntimeCapture.isEnvAllowed("LD_PRELOAD", "x.so"))
        assertFalse(RuntimeCapture.isEnvAllowed("FEX_CODEMAP", "1"))
        assertFalse(RuntimeCapture.isEnvAllowed("MONO_", "1"))
        assertFalse(RuntimeCapture.isEnvAllowed("mono_env_options", "1"))
        assertFalse(RuntimeCapture.isEnvAllowed("COMPLUS_JITDUMP", "1"))
        assertFalse(RuntimeCapture.isEnvAllowed("MONO_ENV_OPTIONS", ""))
        assertFalse(RuntimeCapture.isEnvAllowed("MONO_ENV_OPTIONS", "a\nb"))
        assertFalse(RuntimeCapture.isEnvAllowed("MONO_ENV_OPTIONS", "x".repeat(261)))
    }

    @Test
    fun `filterEnv drops names outside the allowlist`() {
        val env = RuntimeCapture.filterEnv(mapOf("MONO_LOG_LEVEL" to "debug", "PATH" to "/bin", "DOTNET_X" to "é"))
        assertEquals(mapOf("MONO_LOG_LEVEL" to "debug"), env)
    }

    @Test
    fun `parses a recipe and filters its env`() {
        val recipe = RuntimeCapture.parseRecipe(
            recipeJson(env = """{"MONO_ENV_OPTIONS":"--trace=N:none","LD_PRELOAD":"evil.so"}"""),
        )!!
        assertEquals("mono-1", recipe.id)
        assertEquals(1, recipe.files.size)
        assertEquals("capture.dll", recipe.files[0].name)
        assertEquals("runtime", recipe.files[0].placeNextTo)
        assertEquals(mapOf("MONO_ENV_OPTIONS" to "--trace=N:none"), recipe.env)
        assertEquals("jit-methods", recipe.outputs[0].kind)
        assertEquals("C:\\users\\xuser\\AppData\\Local\\capture\\%GAMEID%.txt", recipe.outputs[0].path)
    }

    @Test
    fun `rejects malformed recipes`() {
        assertNull(RuntimeCapture.parseRecipe("not json"))
        assertNull(RuntimeCapture.parseRecipe(recipeJson(name = "..\\\\evil.dll")))
        assertNull(RuntimeCapture.parseRecipe(recipeJson(name = "sub/evil.dll")))
        assertNull(RuntimeCapture.parseRecipe(recipeJson(url = "http://example.com/capture.dll")))
        assertNull(RuntimeCapture.parseRecipe(recipeJson(place = "system32")))
        assertNull(RuntimeCapture.parseRecipe("""{"id":"x","files":[],"env":{},"outputs":[]}"""))
        assertNull(RuntimeCapture.parseRecipe("""{"id":"bad id","files":[],"env":{},"outputs":[{"path":"C:\\users\\a\\b","kind":"k"}]}"""))
    }

    @Test
    fun `never overwrites an existing file`() {
        val recipe = RuntimeCapture.parseRecipe(recipeJson())!!
        val runtimeDir = tmp.newFolder("game", "MonoBleedingEdge", "EmbedRuntime")
        val placed = RuntimeCapture.placements(recipe, null, runtimeDir)!!
        assertEquals(File(runtimeDir, "capture.dll"), placed.single().second)

        File(runtimeDir, "Capture.DLL").writeText("game file")
        assertNull(RuntimeCapture.placements(recipe, null, runtimeDir))
    }

    @Test
    fun `an exe placement without a known exe directory is skipped`() {
        val recipe = RuntimeCapture.parseRecipe(recipeJson(place = "exe"))!!
        assertNull(RuntimeCapture.placements(recipe, null, tmp.newFolder("rt")))
        val exeDir = tmp.newFolder("exe")
        assertEquals(File(exeDir, "capture.dll"), RuntimeCapture.placements(recipe, exeDir, tmp.root)!!.single().second)
    }

    @Test
    fun `exe directory of a Unity runtime is the folder holding MonoBleedingEdge`() {
        val game = tmp.newFolder("Game")
        val embed = File(game, "MonoBleedingEdge/EmbedRuntime").apply { mkdirs() }
        val runtime = File(embed, "mono-2.0-bdwgc.dll").apply { writeText("x") }
        assertEquals(game, RuntimeCapture.exeDir(game, "", runtime))
        assertEquals(listOf(runtime), RuntimeCapture.findRuntimes(game))
    }

    @Test
    fun `maps output paths under the prefix users folder`() {
        val root = tmp.newFolder("container")
        File(root, ".wine/drive_c/users/xuser").mkdirs()
        val file = RuntimeCapture.outputFile(root, "C:\\users\\xuser\\capture\\%GAMEID%.txt", "1234")
        assertNotNull(file)
        assertEquals(File(root, ".wine/drive_c/users/xuser/capture/1234.txt"), file)
        assertEquals(file, RuntimeCapture.outputFile(root, "c:/Users/xuser/capture/1234.txt", "0"))

        assertNull(RuntimeCapture.outputFile(root, "C:\\windows\\system32\\kernel32.dll", "1"))
        assertNull(RuntimeCapture.outputFile(root, "D:\\users\\xuser\\a.txt", "1"))
        assertNull(RuntimeCapture.outputFile(root, "C:\\users\\xuser\\..\\..\\windows\\a.txt", "1"))
        assertNull(RuntimeCapture.outputFile(root, "C:\\users\\a.txt", "1"))
        assertNull(RuntimeCapture.outputFile(root, "relative\\a.txt", "1"))
    }
}
