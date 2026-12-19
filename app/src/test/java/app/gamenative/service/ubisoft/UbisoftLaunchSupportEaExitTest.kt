package app.gamenative.service.ubisoft

import android.content.Context
import app.gamenative.service.SteamService
import app.gamenative.utils.ContainerUtils
import com.winlator.container.Container
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class UbisoftLaunchSupportEaExitTest {
    @get:Rule val temporary = TemporaryFolder()
    private var containerUtilsMocked = false
    private var steamServiceCompanionMocked = false
    private var cloudSavesManagerMocked = false

    @Before
    fun setUp() {
        mockkObject(ContainerUtils)
        containerUtilsMocked = true
        try {
            mockkObject(SteamService.Companion)
            steamServiceCompanionMocked = true
            mockkObject(UbisoftCloudSavesManager)
            cloudSavesManagerMocked = true
            every { SteamService.getAppInfoOf(any<Int>()) } returns null
        } catch (failure: Throwable) {
            tearDown()
            throw failure
        }
    }

    @After
    fun tearDown() {
        if (cloudSavesManagerMocked) {
            unmockkObject(UbisoftCloudSavesManager)
            cloudSavesManagerMocked = false
        }
        if (steamServiceCompanionMocked) {
            unmockkObject(SteamService.Companion)
            steamServiceCompanionMocked = false
        }
        if (containerUtilsMocked) {
            unmockkObject(ContainerUtils)
            containerUtilsMocked = false
        }
    }

    @Test
    fun `headless Ubisoft launch handles status`() {
        val context = RuntimeEnvironment.getApplication() as Context
        val containerRoot = temporary.newFolder("container")
        val installDir = temporary.newFolder("game")
        File(installDir, "Binaries/Win32/uplay_r1_loader.dll").apply {
            parentFile?.mkdirs()
            writeText("loader")
        }
        val container = mockk<Container>(relaxed = true)
        every { container.rootDir } returns containerRoot
        every { container.isLaunchHeadlessSteam } returns true
        every { container.isLaunchBionicSteam } returns false
        every { ContainerUtils.getContainer(context, "steam_4523119") } returns container
        every { SteamService.getAppDirPath(4523119) } returns installDir.absolutePath

        val statusFile = File(containerRoot, ".wine/drive_c/${UbisoftConstants.SESSION_DIR}/${UbisoftConstants.STATUS_FILE}")
        statusFile.parentFile?.mkdirs()
        statusFile.writeText("""{"status":"session_rejected","exitCode":3,"productId":987654321}""")

        assertEquals(
            UbisoftExitOutcome.SessionRejected,
            UbisoftLaunchSupport.takeExitOutcome(context, "steam_4523119", 4523119),
        )
        assertFalse("The processed status should be consumed", statusFile.exists())
        assertEquals(987654321L, UbisoftLaunchSupport.productId(context, 4523119))
    }

    @Test
    fun `headless EA launch still recovers an interrupted Ubisoft journal locally`() = runBlocking {
        val container = mockk<Container>(relaxed = true)
        val installDir = temporary.newFolder("ea-ubisoft-game")
        addUbisoftAndEaMarkers(installDir)
        every { container.isLaunchHeadlessSteam } returns true
        every { container.isLaunchBionicSteam } returns false
        coEvery { UbisoftCloudSavesManager.recoverPendingApply(container, 4523119) } returns false

        assertEquals(false, UbisoftLaunchSupport.recoverBeforeLaunch(container, 4523119, installDir))
        coVerify(exactly = 1) { UbisoftCloudSavesManager.recoverPendingApply(container, 4523119) }
    }

    @Test
    fun `absolute Ubisoft executable still recovers shared journal`() = runBlocking {
        val container = mockk<Container>(relaxed = true)
        val containerRoot = temporary.newFolder("absolute-container")
        every { container.rootDir } returns containerRoot
        val installDir = File(containerRoot, ".wine/drive_c/Games/UbisoftGame").apply { mkdirs() }
        addUbisoftMarker(installDir)
        File(installDir, "game.exe").writeText("exe")
        every { container.isLaunchHeadlessSteam } returns true
        every { container.isLaunchBionicSteam } returns false
        every { container.executablePath } returns "C:/Games/UbisoftGame/game.exe"
        coEvery { UbisoftCloudSavesManager.recoverPendingApply(container, 4523119) } returns false

        assertEquals(false, UbisoftLaunchSupport.recoverBeforeLaunch(container, 4523119, installDir))
        coVerify(exactly = 1) { UbisoftCloudSavesManager.recoverPendingApply(container, 4523119) }
    }

    @Test
    fun `missing absolute Ubisoft executable still recovers shared journal`() = runBlocking {
        val container = mockk<Container>(relaxed = true)
        val containerRoot = temporary.newFolder("missing-exe-container")
        every { container.rootDir } returns containerRoot
        val installDir = File(containerRoot, ".wine/drive_c/Games/UbisoftGame").apply { mkdirs() }
        addUbisoftMarker(installDir)
        every { container.isLaunchHeadlessSteam } returns true
        every { container.isLaunchBionicSteam } returns false
        every { container.executablePath } returns "C:\\Games\\UbisoftGame\\not-installed-yet.exe"
        coEvery { UbisoftCloudSavesManager.recoverPendingApply(container, 4523119) } returns false

        assertEquals(false, UbisoftLaunchSupport.recoverBeforeLaunch(container, 4523119, installDir))
        coVerify(exactly = 1) { UbisoftCloudSavesManager.recoverPendingApply(container, 4523119) }
    }

    @Test
    fun `unrelated absolute executable skips Ubisoft journal recovery`() = runBlocking {
        val container = mockk<Container>(relaxed = true)
        every { container.rootDir } returns temporary.newFolder("unrelated-container")
        val installDir = temporary.newFolder("unrelated-ubisoft-game")
        addUbisoftMarker(installDir)
        every { container.isLaunchHeadlessSteam } returns true
        every { container.isLaunchBionicSteam } returns false
        every { container.executablePath } returns "C:\\Windows\\Notepad.exe"

        assertEquals(true, UbisoftLaunchSupport.recoverBeforeLaunch(container, 4523119, installDir))
        coVerify(exactly = 0) { UbisoftCloudSavesManager.recoverPendingApply(container, 4523119) }
    }

    @Test
    fun `Bionic Ubisoft launch attempts journal recovery and propagates failure`() = runBlocking {
        val container = mockk<Container>(relaxed = true)
        val installDir = temporary.newFolder("bionic-ubisoft-game")
        addUbisoftAndEaMarkers(installDir)
        every { container.isLaunchHeadlessSteam } returns false
        every { container.isLaunchBionicSteam } returns true
        coEvery { UbisoftCloudSavesManager.recoverPendingApply(container, 4523119) } returns false

        assertEquals(false, UbisoftLaunchSupport.recoverBeforeLaunch(container, 4523119, installDir))
        coVerify(exactly = 1) { UbisoftCloudSavesManager.recoverPendingApply(container, 4523119) }
    }

    private fun addUbisoftAndEaMarkers(installDir: File) {
        addUbisoftMarker(installDir)
        File(installDir, "__Installer/installerdata.xml").apply {
            parentFile?.mkdirs()
            writeText("<installer/>")
        }
    }

    private fun addUbisoftMarker(installDir: File) {
        File(installDir, "Binaries/Win32/uplay_r1_loader.dll").apply {
            parentFile?.mkdirs()
            writeText("loader")
        }
    }

    @Test
    fun `EA launch clears a leftover Ubisoft status before running`() {
        val containerRoot = temporary.newFolder("container")
        val container = mockk<Container>(relaxed = true)
        every { container.rootDir } returns containerRoot
        val statusFile = File(containerRoot, ".wine/drive_c/${UbisoftConstants.SESSION_DIR}/${UbisoftConstants.STATUS_FILE}")
        statusFile.parentFile?.mkdirs()
        statusFile.writeText("stale")

        UbisoftLaunchSupport.discardPendingStatus(container)

        assertFalse(statusFile.exists())
    }
}
