package app.gamenative.utils.preInstallSteps

import app.gamenative.data.GameSource
import app.gamenative.enums.Marker
import app.gamenative.utils.XnaRedistStep
import com.winlator.container.Container
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
class XnaRedistStepTest {
    private lateinit var container: Container
    private lateinit var gameDir: File

    @Before
    fun setUp() {
        gameDir = createTempDirectory(prefix = "xna-redist-step").toFile()
        container = mockk(relaxed = true)
        every { container.drives } returns "A:${gameDir.absolutePath}"
        every { container.containerVariant } returns Container.BIONIC
    }

    @After
    fun tearDown() {
        gameDir.deleteRecursively()
    }

    private fun ship(version: String, installer: String) {
        File(gameDir, "installscript.vdf").writeText(
            """
            "InstallScript"
            {
                "Run Process"
                {
                    "XNA $version"
                    {
                        "process 1"		"%INSTALLDIR%\\_CommonRedist\\XNA\\$version\\$installer"
                        "command 1"		"/quiet"
                    }
                }
            }
            """.trimIndent(),
        )
        File(gameDir, "_CommonRedist/XNA/$version/$installer").apply {
            parentFile!!.mkdirs()
            writeText("msi")
        }
    }

    private fun build(): String? = XnaRedistStep.buildCommand(
        container = container,
        appId = "STEAM_42910",
        gameSource = GameSource.STEAM,
        gameDir = gameDir,
        gameDirPath = gameDir.absolutePath,
    )

    private fun marked() = File(gameDir, Marker.XNA_REDIST_RUN.fileName).exists()

    @Test
    fun runsTheXna31InstallerTheScriptNames() {
        ship("3.1", "xnafx31_redist.msi")

        assertEquals("msiexec /i \"A:\\_CommonRedist\\XNA\\3.1\\xnafx31_redist.msi\" /quiet /norestart", build())
        assertFalse(marked())
    }

    @Test
    fun readsAnInstallerNamedAsAnMsiexecArgument() {
        ship("3.1", "xnafx31_redist.msi")
        File(gameDir, "installscript.vdf").writeText(
            """
            "InstallScript"
            {
                "Run Process"
                {
                    "XNA 3.1"
                    {
                        "process 1"		"msiexec.exe"
                        "command 1"		"/i \"%INSTALLDIR%\\_CommonRedist\\XNA\\3.1\\xnafx31_redist.msi\" /qn"
                    }
                }
            }
            """.trimIndent(),
        )

        assertEquals("msiexec /i \"A:\\_CommonRedist\\XNA\\3.1\\xnafx31_redist.msi\" /quiet /norestart", build())
    }

    @Test
    fun aMarkerFromTheOldStepDoesNotSkipTheInstall() {
        ship("3.1", "xnafx31_redist.msi")
        File(gameDir, Marker.XNA_INSTALLED.fileName).writeText("")

        assertTrue(XnaRedistStep.appliesTo(container, GameSource.STEAM, gameDir.absolutePath))
        assertEquals("msiexec /i \"A:\\_CommonRedist\\XNA\\3.1\\xnafx31_redist.msi\" /quiet /norestart", build())
    }

    @Test
    fun neverRunsTheXna4Installer() {
        ship("4.0", "xnafx40_redist.msi")

        assertNull(build())
        assertTrue(marked())
    }

    @Test
    fun marksAGameWithNoXnaStep() {
        assertNull(build())
        assertTrue(marked())
    }

    @Test
    fun skipsAStepWhoseInstallerIsNotOnDisk() {
        ship("3.1", "xnafx31_redist.msi")
        File(gameDir, "_CommonRedist/XNA/3.1/xnafx31_redist.msi").delete()

        assertNull(build())
        assertTrue(marked())
    }

    @Test
    fun appliesToSteamGamesWithoutTheMarker() {
        assertTrue(XnaRedistStep.appliesTo(container, GameSource.STEAM, gameDir.absolutePath))
        assertFalse(XnaRedistStep.appliesTo(container, GameSource.GOG, gameDir.absolutePath))
        build()
        assertFalse(XnaRedistStep.appliesTo(container, GameSource.STEAM, gameDir.absolutePath))
    }
}
