package com.winlator.fexcore

import com.winlator.core.envvars.EnvVars
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FEXCoreManagerTest {

    private val builtInPresets = listOf(
        FEXCorePreset.STABILITY,
        FEXCorePreset.COMPATIBILITY,
        FEXCorePreset.INTERMEDIATE,
        FEXCorePreset.PERFORMANCE,
        FEXCorePreset.EXTREME,
        FEXCorePreset.DENUVO,
    )

    private fun configOf(content: String): Map<String, String> {
        val config = JSONObject(content).getJSONObject("Config")
        return config.keys().asSequence().associateWith { config.getString(it) }
    }

    private fun envOf(envVars: EnvVars): Map<String, String> = envVars.associateWith { envVars.get(it) }

    private fun envName(option: String) = "FEX_" + option.uppercase()

    @Test
    fun `app config turns on vector and memcpy TSO and keeps the Steam client off code caches`() {
        val config = configOf(FEXCoreManager.APP_CONFIG_CONTENT)
        assertEquals(
            mapOf(
                "Multiblock" to "0",
                "X87ReducedPrecision" to "0",
                "TSOEnabled" to "1",
                "VectorTSOEnabled" to "1",
                "MemcpySetTSOEnabled" to "1",
                "HalfBarrierTSOEnabled" to "1",
                "MonoHacks" to "0",
                "EnableCodeCachingWIP" to "0",
                "EnableCodeMap" to "0",
                "CodeMapIndirectBranches" to "0",
                "CodeMapExtensions" to "0",
            ),
            config,
        )
    }

    @Test
    fun `with code map capture the helpers write code maps without code caching, browser helpers stay off`() {
        for (exe in listOf("steam.exe", "steamservice.exe", "RockstarService.exe", "RockstarSteamHelper.exe", "SocialClubHelper.exe")) {
            val config = configOf(FEXCoreManager.appConfigContent(exe, true, true, 127))
            assertEquals(exe, "0", config["EnableCodeCachingWIP"])
            assertEquals(exe, "1", config["EnableCodeMap"])
            assertEquals(exe, "1", config["CodeMapIndirectBranches"])
            assertEquals(exe, "127", config["CodeMapExtensions"])
            assertEquals(exe, "0", config["Multiblock"])
        }
        assertEquals("0", configOf(FEXCoreManager.appConfigContent("steam.exe", true, false, 0))["CodeMapIndirectBranches"])
        for (exe in listOf("steamwebhelper.exe", "UplayWebCore.exe")) {
            assertEquals(exe, FEXCoreManager.APP_CONFIG_CONTENT, FEXCoreManager.appConfigContent(exe, true, true, 127))
        }
        assertEquals(FEXCoreManager.APP_CONFIG_CONTENT, FEXCoreManager.appConfigContent("steam.exe", false, true, 127))
    }

    @Test
    fun `intermediate keeps its values, split between Config json and the environment`() {
        val env = FEXCorePresetManager.getEnvVars(null, FEXCorePreset.INTERMEDIATE)

        val taken = FEXCoreManager.takeAppConfigOptions(env)

        assertTrue(env.isEmpty)
        assertEquals(
            mapOf(
                "TSOEnabled" to "1",
                "VectorTSOEnabled" to "0",
                "MemcpySetTSOEnabled" to "0",
                "HalfBarrierTSOEnabled" to "1",
                "X87ReducedPrecision" to "1",
                "Multiblock" to "1",
            ),
            configOf(FEXCoreManager.containerConfigContent(taken)),
        )
    }

    @Test
    fun `no preset loses or changes an option`() {
        for (preset in builtInPresets) {
            val original = envOf(FEXCorePresetManager.getEnvVars(null, preset))
            val env = FEXCorePresetManager.getEnvVars(null, preset)

            val taken = FEXCoreManager.takeAppConfigOptions(env)
            val fromFile = configOf(FEXCoreManager.containerConfigContent(taken)).mapKeys { envName(it.key) }

            assertTrue(preset, fromFile.keys.none { env.has(it) })
            assertEquals(preset, original, envOf(env) + fromFile)
        }
    }

    @Test
    fun `assetto corsa launcher runs with the app config`() {
        assertEquals("AssettoCorsa.exe", FEXCoreManager.findAppConfigExeName("wine A:\\assettocorsa.exe"))
        assertEquals("steamwebhelper.exe", FEXCoreManager.findAppConfigExeName("C:\\Program Files (x86)\\Steam\\bin\\cef\\steamwebhelper.exe"))
        assertNull(FEXCoreManager.findAppConfigExeName("A:\\acs.exe"))
    }
}
