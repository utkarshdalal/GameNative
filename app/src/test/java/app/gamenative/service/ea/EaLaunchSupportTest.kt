package app.gamenative.service.ea

import app.gamenative.data.GameSource
import app.gamenative.service.SteamService
import com.winlator.container.Container
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.File
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EaLaunchSupportTest {
    @get:Rule val temporary = TemporaryFolder()

    @Before
    fun setUp() {
        mockkObject(SteamService.Companion)
        every { SteamService.getAppInfoOf(any<Int>()) } returns null
    }

    @After
    fun tearDown() {
        unmockkObject(SteamService.Companion)
    }

    @Test
    fun `headless EA launch is recognized`() {
        val container = mockk<Container>(relaxed = true)
        every { container.isLaunchHeadlessSteam } returns true
        every { container.isLaunchBionicSteam } returns false

        assertTrue(EaLaunchSupport.isHeadlessEaLaunch(container, GameSource.STEAM, 123, eaGameDir()))
    }

    @Test
    fun `Bionic takes precedence when both Bionic and headless flags are set`() {
        val container = mockk<Container>(relaxed = true)
        every { container.isLaunchHeadlessSteam } returns true
        every { container.isLaunchBionicSteam } returns true

        assertFalse(EaLaunchSupport.isHeadlessEaLaunch(container, GameSource.STEAM, 123, eaGameDir()))
    }

    @Test
    fun `absolute executable keeps EA from taking launch ownership`() {
        val container = mockk<Container>(relaxed = true)
        every { container.isLaunchHeadlessSteam } returns true
        every { container.isLaunchBionicSteam } returns false
        every { container.executablePath } returns "C:\\Games\\game.exe"

        assertFalse(EaLaunchSupport.isHeadlessEaLaunch(container, GameSource.STEAM, 123, eaGameDir()))
    }

    private fun eaGameDir(): File = temporary.newFolder().apply {
        File(this, "__Installer/installerdata.xml").apply {
            parentFile?.mkdirs()
            writeText("<installer/>")
        }
    }
}
