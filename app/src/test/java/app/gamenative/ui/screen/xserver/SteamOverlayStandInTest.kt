package app.gamenative.ui.screen.xserver

import com.winlator.container.Container
import com.winlator.core.envvars.EnvVars
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SteamOverlayStandInTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = temp.newFolder("opt", "steamhost-overlay")
    }

    private fun container(headless: Boolean = true) = Container("STEAM_10").apply {
        setLaunchRealSteam(true)
        setSteamType(if (headless) Container.STEAM_TYPE_HEADLESS else Container.STEAM_TYPE_NORMAL)
    }

    private fun apply(container: Container, envVars: EnvVars = EnvVars()) =
        envVars.also { addSteamOverlayStandIn(container, temp.root, it) }

    @Test
    fun `a headless Steam launch gets the directory`() {
        assertEquals(dir.path, apply(container()).get("WINEDLLPATH"))
    }

    @Test
    fun `the container's own path is kept`() {
        val envVars = EnvVars().apply { put("WINEDLLPATH", "/own") }
        assertEquals("${dir.path}:/own", apply(container(), envVars).get("WINEDLLPATH"))
    }

    @Test
    fun `a second call adds nothing`() {
        val container = container()
        assertEquals(dir.path, apply(container, apply(container)).get("WINEDLLPATH"))
    }

    @Test
    fun `the Steam GUI client gets nothing`() {
        assertFalse(apply(container(headless = false)).has("WINEDLLPATH"))
    }

    @Test
    fun `the x86-64 runtime gets nothing`() {
        val container = container().apply {
            setEnableAnticheat(true)
            setAnticheatAccepted()
        }
        assertFalse(apply(container).has("WINEDLLPATH"))
    }

    @Test
    fun `an archive without the directory gets nothing`() {
        dir.delete()
        assertFalse(apply(container()).has("WINEDLLPATH"))
    }
}
