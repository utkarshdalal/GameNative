package app.gamenative.service.ubisoft

import android.content.Context
import app.gamenative.service.SteamService
import app.gamenative.utils.ContainerUtils
import com.winlator.container.Container
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.File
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

    @Before
    fun setUp() {
        mockkObject(ContainerUtils)
        containerUtilsMocked = true
        try {
            mockkObject(SteamService.Companion)
            steamServiceCompanionMocked = true
            every { SteamService.getAppInfoOf(any<Int>()) } returns null
        } catch (failure: Throwable) {
            tearDown()
            throw failure
        }
    }

    @After
    fun tearDown() {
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
    fun `headless mode restored after Bionic run still handles Ubisoft status`() {
        val context = RuntimeEnvironment.getApplication() as Context
        val containerRoot = temporary.newFolder("container")
        val installDir = temporary.newFolder("game")
        File(installDir, "Binaries/Win32/uplay_r1_loader.dll").apply {
            parentFile?.mkdirs()
            writeText("loader")
        }
        File(installDir, "__Installer/installerdata.xml").apply {
            parentFile?.mkdirs()
            writeText("<installer/>")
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
