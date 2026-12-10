package app.gamenative.service.epic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpicInstallStateTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `dlc versions round trip`() {
        val installPath = tmp.newFolder("game").absolutePath
        val state = EpicInstallState(
            buildVersion = "1.2.3-Windows",
            language = "english",
            prereqIds = listOf("prereq"),
            launchExe = "prelaunch.cmd",
            launchCommand = "-flag",
            dlcVersions = mapOf("DlcOne" to "1.0.0-Windows", "DlcTwo" to "2.1.0-Windows"),
        )

        EpicInstallState.write(installPath, state)

        assertEquals(state, EpicInstallState.read(installPath))
    }

    @Test
    fun `file without dlc versions loads with an empty map`() {
        val installDir = tmp.newFolder("legacy")
        File(installDir, ".gamenative_epic_install.json").writeText(
            """{"buildVersion":"1.0.0-Windows","language":"english","prereqIds":[],"prereqName":"","prereqPath":""}""",
        )

        val state = EpicInstallState.read(installDir.absolutePath)

        assertNotNull(state)
        assertEquals("1.0.0-Windows", state!!.buildVersion)
        assertTrue(state.dlcVersions.isEmpty())
        assertNull(state.launchExe)
        assertNull(state.launchExecutable(installDir))
    }

    @Test
    fun `launch fields stay unrecorded until written and empty counts as recorded`() {
        val installDir = tmp.newFolder("recorded")
        val installPath = installDir.absolutePath
        EpicInstallState.write(installPath, EpicInstallState(buildVersion = "1", language = "english"))
        assertNull(EpicInstallState.read(installPath)!!.launchExe)

        File(installDir, ".gamenative_epic_install.json").writeText(
            """{"buildVersion":"1","language":"english","launchExe":"","launchCommand":""}""",
        )
        assertEquals("", EpicInstallState.read(installPath)!!.launchExe)
    }

    @Test
    fun `launch executable is the installed file the manifest names`() {
        val installDir = tmp.newFolder("launch")
        File(installDir, "Bin").mkdirs()
        File(installDir, "Bin/Prelaunch.cmd").writeText("launcher.exe %*")
        val named = EpicInstallState(buildVersion = "1", language = "english", launchExe = "bin\\prelaunch.cmd")

        assertEquals("Bin/Prelaunch.cmd", named.launchExecutable(installDir))
        assertNull(named.copy(launchExe = "missing.exe").launchExecutable(installDir))
        assertNull(named.copy(launchExe = "..\\outside.exe").launchExecutable(installDir))
    }
}
