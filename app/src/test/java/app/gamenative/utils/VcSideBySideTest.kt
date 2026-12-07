package app.gamenative.utils

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VcSideBySideTest {
    @get:Rule val temporary = TemporaryFolder()

    private lateinit var windows: File
    private lateinit var winsxs: File

    @Before
    fun setUp() {
        windows = temporary.newFolder("windows")
        winsxs = File(windows, "winsxs")
    }

    @Test
    fun createsAnOpenMpAssemblyPerArchitecture() {
        val x86 = native("syswow64/vcomp.dll", PeVersionReader.MACHINE_I386, 8, 0, 50727, 762)
        val amd64 = native("system32/vcomp.dll", PeVersionReader.MACHINE_AMD64, 8, 0, 50727, 762)

        assertEquals(2, VcSideBySide.ensureInstalled(windows))

        val x86Name = "x86_microsoft.vc80.openmp_1fc8b3b9a1e18e3b_8.0.50727.762_none_deadbeef"
        val amd64Name = "amd64_microsoft.vc80.openmp_1fc8b3b9a1e18e3b_8.0.50727.762_none_deadbeef"
        assertArrayEquals(x86.readBytes(), File(winsxs, "$x86Name/vcomp.dll").readBytes())
        assertArrayEquals(amd64.readBytes(), File(winsxs, "$amd64Name/vcomp.dll").readBytes())
        val manifest = File(winsxs, "manifests/$x86Name.manifest").readText()
        assertTrue(manifest.contains("name=\"Microsoft.VC80.OpenMP\" version=\"8.0.50727.762\" processorArchitecture=\"x86\""))
        assertTrue(manifest.contains("<file name=\"vcomp.dll\"/>"))
        assertTrue(File(winsxs, "manifests/$amd64Name.manifest").readText().contains("processorArchitecture=\"amd64\""))
    }

    @Test
    fun leavesWineBuiltinsAndOtherVersionsAlone() {
        File(windows, "syswow64").mkdirs()
        File(windows, "syswow64/vcomp.dll").writeBytes(SyntheticPe.build(PeVersionReader.MACHINE_I386))
        native("syswow64/vcomp90.dll", PeVersionReader.MACHINE_I386, 10, 0, 40219, 325)

        assertEquals(0, VcSideBySide.ensureInstalled(windows))

        assertFalse(winsxs.exists())
    }

    @Test
    fun aSecondRunChangesNothing() {
        native("syswow64/vcomp90.dll", PeVersionReader.MACHINE_I386, 9, 0, 30729, 6161)

        assertEquals(1, VcSideBySide.ensureInstalled(windows))
        val manifest = File(winsxs, "manifests/x86_microsoft.vc90.openmp_1fc8b3b9a1e18e3b_9.0.30729.6161_none_deadbeef.manifest")
        val written = manifest.lastModified()
        assertTrue(manifest.setLastModified(written - 60_000))

        assertEquals(0, VcSideBySide.ensureInstalled(windows))

        assertEquals(written - 60_000, manifest.lastModified())
    }

    @Test
    fun groupsMfcDllsInOneAssemblyAndKeepsOtherAssemblies() {
        native("syswow64/mfc80.dll", PeVersionReader.MACHINE_I386, 8, 0, 50727, 762)
        native("syswow64/mfc80u.dll", PeVersionReader.MACHINE_I386, 8, 0, 50727, 6195)
        val other = File(winsxs, "x86_microsoft.vc80.mfc_1fc8b3b9a1e18e3b_8.0.50727.9999_none_deadbeef/mfc80.dll")
        other.parentFile!!.mkdirs()
        other.writeText("newer")

        assertEquals(1, VcSideBySide.ensureInstalled(windows))

        val name = "x86_microsoft.vc80.mfc_1fc8b3b9a1e18e3b_8.0.50727.6195_none_deadbeef"
        assertTrue(File(winsxs, "$name/mfc80.dll").isFile)
        assertTrue(File(winsxs, "$name/mfc80u.dll").isFile)
        val manifest = File(winsxs, "manifests/$name.manifest").readText()
        assertTrue(manifest.contains("<file name=\"mfc80.dll\"/>"))
        assertTrue(manifest.contains("<file name=\"mfc80u.dll\"/>"))
        assertEquals("newer", other.readText())
    }

    private fun native(path: String, machine: Int, vararg version: Int): File =
        File(windows, path).apply {
            parentFile!!.mkdirs()
            writeBytes(SyntheticPe.build(machine, version, mapOf("CompanyName" to "Microsoft Corporation")))
        }
}
