package com.winlator.xenvironment.components

import com.winlator.container.Container
import com.winlator.core.envvars.EnvVars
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
class LinuxFexHybridLaunchTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun launchEnv() = EnvVars(
        "LD_PRELOAD=/i/usr/lib/libandroid-sysvshm.so HOME=/i/home/xuser DISPLAY=:0 WINEESYNC=1 WINEFSYNC=1 " +
            "VK_ICD_FILENAMES=/i/usr/share/vulkan/icd.d/wrapper_icd.aarch64.json",
    )

    private fun container() = Container("STEAM_1").apply { drives = "A:/storage/emulated/0/Games/Tropics" }

    private fun applyLaunch(container: Container, env: EnvVars): EnvVars? {
        val files = tmp.newFolder()
        val layout = LinuxFexHybrid.layout(files, tmp.newFolder(), "0123456789")
        return LinuxFexHybrid.applyLaunch(container, env, layout, files, tmp.newFolder(), "/x11", "/prefix", mutableListOf())
    }

    @Test
    fun `a container with the switch off launches with an unchanged environment`() {
        val container = container()
        val env = launchEnv()
        val before = env.toString()

        assertFalse(LinuxFexHybrid.isEnabled(container))
        assertNull(applyLaunch(container, env))
        assertEquals(before, env.toString())
        assertFalse(env.any { it.startsWith("WINE_HYBRID_") })
        assertEquals("1", env.get("WINEESYNC"))
        assertEquals("1", env.get("WINEFSYNC"))
        assertFalse(env.has("PROTON_NO_NTSYNC"))
    }

    @Test
    fun `a container saved without the switch loads with it off`() {
        val container = Container("STEAM_1")
        container.loadData(JSONObject().put("launchRealSteam", false).put("launchBionicSteam", true))
        assertFalse(container.isAnticheatEnabled)
        assertFalse(container.isLaunchRealSteam)
        assertTrue(container.isLaunchBionicSteam)
    }

    @Test
    fun `the switch adds the routing variables and the Steam client for the launch only`() {
        val container = container().apply {
            isLaunchBionicSteam = true
            isEnableAnticheat = true
            setAnticheatAccepted()
        }
        val env = launchEnv()

        assertNotNull(applyLaunch(container, env))
        assertEquals("A:\\;C:\\Program Files (x86)\\Steam\\steamapps\\common\\Tropics\\", env.get("WINE_HYBRID_X64_EXES"))
        assertEquals("0", env.get("WINEESYNC"))
        assertEquals("0", env.get("WINEFSYNC"))
        assertFalse(env.has("PROTON_NO_NTSYNC"))
        assertEquals("1", env.get("PROTON_NO_KERNEL_NTSYNC"))

        assertTrue(container.isLaunchRealSteam)
        assertFalse(container.isLaunchBionicSteam)
        assertFalse(container.isLaunchRealSteamSetting)
        assertTrue(container.isLaunchBionicSteamSetting)
    }

    @Test
    fun `a switch without the accepted warning changes nothing for the launch`() {
        val container = container().apply {
            isLaunchBionicSteam = true
            isEnableAnticheat = true
        }
        val env = launchEnv()

        assertTrue(container.isEnableAnticheat)
        assertFalse(LinuxFexHybrid.isEnabled(container))
        assertNull(applyLaunch(container, env))
        assertFalse(container.isLaunchRealSteam)
        assertTrue(container.isLaunchBionicSteam)
    }

    @Test
    fun `the user's choice survives a save and a load`() {
        val data = JSONObject().put("enableAnticheat", true).put("anticheatUserSet", true)
        val loaded = Container("STEAM_1").apply { loadData(data) }
        assertTrue(loaded.isEnableAnticheat)
        assertTrue(loaded.isAnticheatUserSet)
        assertFalse(loaded.isAnticheatEnabled)
    }
}
