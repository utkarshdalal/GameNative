package app.gamenative.neuralscale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeuralscaleOverridesTest {

    private val names = listOf("nvngx", "_nvngx", "nvapi64", "libxess")

    private fun entries(out: String): List<String> = out.split(";").filter { it.isNotBlank() }

    private fun nameOf(entry: String): String =
        entry.substringBefore('=').replace('\\', '/').lowercase().removeSuffix(".dll").substringAfterLast('/')

    @Test
    fun installsTheNvapiShimOnlyWhileADlssGameIsBeingSpoofed() {
        val spoofed = NeuralscaleSettings.mergeOverrides("", names, NeuralscaleSettings.SPOOF_DLSS)
        assertTrue("the DLSS tier needs the shim to answer NvAPI queries", spoofed.contains("nvapi64=n,b"))

        listOf(NeuralscaleSettings.SPOOF_OFF, NeuralscaleSettings.SPOOF_RDNA4).forEach { tier ->
            val out = NeuralscaleSettings.mergeOverrides("", names, tier)
            assertFalse("'$tier' must not put the shim in front of Steam", out.contains("nvapi64"))
        }
    }

    @Test
    fun stripsNvapi64ThatSomebodyElseDeclared() {
        listOf(NeuralscaleSettings.SPOOF_OFF, NeuralscaleSettings.SPOOF_RDNA4).forEach { tier ->
            val out = NeuralscaleSettings.mergeOverrides("nvapi64=b,n;winmm=n,b", names, tier)
            assertFalse("'$tier' kept a stale shim override", out.contains("nvapi64"))
            assertTrue("unrelated entries survive", out.contains("winmm=n,b"))
        }
    }

    @Test
    fun stripsNvapi64UnderAnySpellingOfTheName() {
        listOf(
            "nvapi64=b,n",
            "NVAPI64=n,b",
            "C:\\windows\\system32\\nvapi64.dll=b,n",
        ).forEach { entry ->
            val out = NeuralscaleSettings.mergeOverrides(entry, names, NeuralscaleSettings.SPOOF_OFF)
            assertFalse("'$entry' survived", out.contains("nvapi64", ignoreCase = true))
        }
    }

    @Test
    fun keepsEveryBridgeItDoesInstall() {
        val out = NeuralscaleSettings.mergeOverrides("", names, NeuralscaleSettings.SPOOF_DLSS)
        val present = entries(out).map { nameOf(it) }.toSet()
        names.forEach { assertTrue("$it is missing", it in present) }
        assertTrue(entries(out).all { it.endsWith("=b,n") || it.endsWith("=n,b") })
    }

    @Test
    fun theNgxTrioPrefersANativeCopySoTheShimStaysPassive() {
        val out = NeuralscaleSettings.mergeOverrides("", names, NeuralscaleSettings.SPOOF_DLSS)
        val byName = entries(out).associateBy { nameOf(it) }

        listOf("nvngx", "_nvngx", "nvapi64").forEach {
            assertEquals("$it must defer to a native copy", "$it=n,b", byName[it])
        }
        assertEquals("libxess must win over the game's own copy", "libxess=b,n", byName["libxess"])
    }

    @Test
    fun neverPresentsTheFacadeUnderTheDlssPluginsOwnName() {
        val out = NeuralscaleSettings.mergeOverrides("", names, NeuralscaleSettings.SPOOF_DLSS)
        listOf("nvngx_dlss", "nvngx_dlssg", "nvngx_dlssd").forEach {
            assertFalse("$it must stay native so the facade is never loaded as the plugin", out.contains("$it="))
        }
    }

    @Test
    fun stripsAPluginAliasSomebodyElseOverrode() {
        val out = NeuralscaleSettings.mergeOverrides("nvngx_dlss=b,n;winmm=n,b", names, NeuralscaleSettings.SPOOF_DLSS)
        assertFalse("a forced alias would load the facade as the plugin", out.contains("nvngx_dlss"))
        assertTrue("unrelated entries survive", out.contains("winmm=n,b"))
    }

    @Test
    fun replacesAnExistingBridgeEntryRatherThanDuplicatingIt() {
        val out = NeuralscaleSettings.mergeOverrides("nvngx=b,n;libxess=n,b", names, NeuralscaleSettings.SPOOF_DLSS)
        assertEquals("exactly one nvngx entry", listOf("nvngx=n,b"), entries(out).filter { nameOf(it) == "nvngx" })
        assertEquals("exactly one libxess entry", listOf("libxess=b,n"), entries(out).filter { nameOf(it) == "libxess" })
    }
}
