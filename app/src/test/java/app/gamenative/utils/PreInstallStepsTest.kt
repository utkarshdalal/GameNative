package app.gamenative.utils

import app.gamenative.data.GameSource
import app.gamenative.enums.Marker
import com.winlator.container.Container
import com.winlator.core.ProcessHelper
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
class PreInstallStepsTest {
    private lateinit var container: Container
    private lateinit var gameDir: File

    private data class FakeStep(
        override val marker: Marker,
        val applies: Boolean,
        val command: String?,
    ) : PreInstallStep {
        override fun appliesTo(container: Container, gameSource: GameSource, gameDirPath: String): Boolean = applies

        override fun buildCommand(
            container: Container,
            appId: String,
            gameSource: GameSource,
            gameDir: File,
            gameDirPath: String,
        ): String? = command
    }

    @Before
    fun setUp() {
        container = mockk(relaxed = true)
        gameDir = createTempDirectory(prefix = "preinstall-steps-test").toFile()
        every { container.drives } returns "A:${gameDir.absolutePath}"
        every { container.containerVariant } returns Container.BIONIC
    }

    @After
    fun tearDown() {
        PreInstallSteps.setStepsProviderForTests(null)
        gameDir.deleteRecursively()
    }

    @Test
    fun getPreInstallCommands_returnsEmpty_whenNoADriveExists() {
        every { container.drives } returns "D:/tmp"

        val result = PreInstallSteps.getPreInstallCommands(
            container = container,
            appId = "STEAM_400",
            gameSource = GameSource.STEAM,
            screenInfo = "1280x720",
            containerVariantChanged = false,
        )

        assertTrue(result.isEmpty())
    }

    @Test
    fun getPreInstallCommands_buildsWrappedGuestCommand_forDetectedInstallerStep() {
        File(gameDir, "UbisoftConnectInstaller.exe").writeText("dummy")

        val result = PreInstallSteps.getPreInstallCommands(
            container = container,
            appId = "STEAM_400",
            gameSource = GameSource.STEAM,
            screenInfo = "1280x720",
            containerVariantChanged = false,
        )

        assertEquals(1, result.size)
        assertEquals(Marker.UBISOFT_CONNECT_INSTALLED, result.first().marker)
        assertEquals(
            "wine explorer /desktop=shell,1280x720 " +
                "winhandler.exe cmd /c \"A:\\_CommonRedist\\UbisoftConnect\\UbisoftConnectInstaller.exe /S " +
                "& taskkill /F /IM explorer.exe & wineserver -k\"",
            result.first().executable,
        )
    }

    @Test
    fun getPreInstallCommands_resetsMarkers_whenContainerVariantChanged() {
        File(gameDir, "UbisoftConnectInstaller.exe").writeText("dummy")
        MarkerUtils.addMarker(gameDir.absolutePath, Marker.UBISOFT_CONNECT_INSTALLED)

        val withoutReset = PreInstallSteps.getPreInstallCommands(
            container = container,
            appId = "STEAM_400",
            gameSource = GameSource.STEAM,
            screenInfo = "1280x720",
            containerVariantChanged = false,
        )
        assertTrue(withoutReset.isEmpty())

        val withReset = PreInstallSteps.getPreInstallCommands(
            container = container,
            appId = "STEAM_400",
            gameSource = GameSource.STEAM,
            screenInfo = "1280x720",
            containerVariantChanged = true,
        )
        assertEquals(1, withReset.size)
        assertEquals(Marker.UBISOFT_CONNECT_INSTALLED, withReset.first().marker)
    }

    @Test
    fun markStepDone_createsSelectedMarkerFile() {
        PreInstallSteps.markStepDone(container, Marker.OPENAL_INSTALLED)

        assertTrue(File(gameDir, Marker.OPENAL_INSTALLED.fileName).exists())
    }

    @Test
    fun markAllDone_createsAllPreInstallMarkerFiles() {
        PreInstallSteps.markAllDone(container)

        val expectedMarkers = listOf(
            Marker.GOG_SCRIPT_INSTALLED,
            Marker.UBISOFT_CONNECT_INSTALLED,
        )
        assertTrue(expectedMarkers.all { marker -> File(gameDir, marker.fileName).exists() })
        assertFalse(File(gameDir, Marker.VCREDIST_INSTALLED.fileName).exists())
        assertFalse(File(gameDir, Marker.OPENAL_INSTALLED.fileName).exists())
        assertFalse(File(gameDir, Marker.PHYSX_INSTALLED.fileName).exists())
        assertFalse(File(gameDir, Marker.XNA_INSTALLED.fileName).exists())
    }

    @Test
    fun getPreInstallCommands_canUseInjectedProvider_forOrchestrationTesting() {
        PreInstallSteps.setStepsProviderForTests {
            listOf(
                FakeStep(Marker.VCREDIST_INSTALLED, applies = true, command = "echo step1"),
                FakeStep(Marker.OPENAL_INSTALLED, applies = false, command = "echo skipped"),
                FakeStep(Marker.XNA_INSTALLED, applies = true, command = null),
            )
        }

        val result = PreInstallSteps.getPreInstallCommands(
            container = container,
            appId = "STEAM_1",
            gameSource = GameSource.STEAM,
            screenInfo = "1024x768",
            containerVariantChanged = false,
        )

        assertEquals(1, result.size)
        assertEquals(Marker.VCREDIST_INSTALLED, result.first().marker)
        assertEquals(
            "wine explorer /desktop=shell,1024x768 winhandler.exe cmd /c \"echo step1 & taskkill /F /IM explorer.exe & wineserver -k\"",
            result.first().executable,
        )
    }

    @Test
    fun unquotedArgs_leavesNoQuoteForWineToEscape() {
        assertEquals(
            "A:\\_CommonRedist\\DotNet\\4.7\\Microsoft\\ .NET\\ Framework\\ 4.7.2.cmd",
            PreInstallSteps.unquotedArgs("\"A:\\_CommonRedist\\DotNet\\4.7\\Microsoft .NET Framework 4.7.2.cmd\""),
        )
        assertEquals(
            "A:\\x.exe /DIR=C:\\Program\\ Files /q",
            PreInstallSteps.unquotedArgs("\"A:\\x.exe\"  /DIR=\"C:\\Program Files\" /q"),
        )
    }

    @Test
    fun unquotedArgs_splitsBackIntoTheProgramAndItsArguments() {
        val command = "\"A:\\My Game\\setup.exe\" /S \"/D=A:\\My Game\""

        assertEquals(
            listOf("/system/bin/wine", "A:\\My Game\\setup.exe", "/S", "/D=A:\\My Game"),
            ProcessHelper.splitCommand("/system/bin/wine " + PreInstallSteps.unquotedArgs(command)).toList(),
        )
    }

}
