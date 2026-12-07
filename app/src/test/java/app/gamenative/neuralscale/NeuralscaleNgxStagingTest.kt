package app.gamenative.neuralscale

import com.winlator.container.Container
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class NeuralscaleNgxStagingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun prefix(): Container {
        val root = tmp.newFolder("container")
        File(root, ".wine/drive_c/windows/system32").mkdirs()
        return Container("TEST_1").apply { setRootDir(root) }
    }

    private fun payload(vararg names: String): File {
        val dir = tmp.newFolder("files")
        val dll = File(dir, "neuralscale/dll").apply { mkdirs() }
        names.forEach { File(dll, it).writeText("payload $it") }
        return dir
    }

    private fun sys32(c: Container, name: String) =
        File(c.rootDir, ".wine/drive_c/windows/system32/$name")

    @Test
    fun installsTheNgxCoreBridgesEvenWithNoNvidiaSpoofSelected() {
        val c = prefix()
        val files = payload("nvngx.dll", "_nvngx.dll", "nvngx_dlss.dll", "nvapi64.dll", "libxess.dll")

        assertEquals("four of the five stage; the shim is the one that does not", 4, NeuralscaleSettings.stageBridges(c, files, false))

        assertTrue("the DLSS seam must be reachable without an NVIDIA identity", sys32(c, "nvngx.dll").isFile)
        assertTrue(sys32(c, "_nvngx.dll").isFile)
        assertTrue("NGXPath points at system32, so the alias has to be there", sys32(c, "nvngx_dlss.dll").isFile)
        assertTrue(sys32(c, "libxess.dll").isFile)
        assertFalse("the shim answers as an RTX 2060 and must not load without the tier", sys32(c, "nvapi64.dll").exists())
    }

    @Test
    fun installsTheSpoofShimForTheNvidiaTier() {
        val c = prefix()
        val files = payload("nvngx.dll", "nvapi64.dll")

        assertEquals(2, NeuralscaleSettings.stageBridges(c, files, true))

        assertTrue(sys32(c, "nvapi64.dll").isFile)
        assertTrue(sys32(c, "nvngx.dll").isFile)
    }

    @Test
    fun dropsAStaleSpoofShimWhenTheTierMovesAwayFromNvidia() {
        val c = prefix()
        val files = payload("nvngx.dll", "nvapi64.dll")
        NeuralscaleSettings.stageBridges(c, files, true)
        assertTrue(sys32(c, "nvapi64.dll").isFile)

        NeuralscaleSettings.stageBridges(c, files, false)

        assertFalse("a leftover shim would still answer a bare-name load", sys32(c, "nvapi64.dll").exists())
        assertTrue("the seam stays", sys32(c, "nvngx.dll").isFile)
    }

    @Test
    fun leavesAGenuineDllInPlaceAndPutsItBackWhenTheFeatureTurnsOff() {
        val c = prefix()
        val genuine = sys32(c, "nvngx.dll").apply { writeText("genuine nvidia nvngx") }
        val files = payload("nvngx.dll")

        NeuralscaleSettings.stageBridges(c, files, false)
        assertEquals("payload nvngx.dll", genuine.readText())
        assertTrue("the real file must survive the overwrite", sys32(c, "nvngx.dll.wl_fsr4_orig").isFile)

        assertEquals(1, NeuralscaleSettings.unstageBridges(c, files))

        assertEquals("genuine nvidia nvngx", genuine.readText())
        assertFalse(sys32(c, "nvngx.dll.wl_fsr4_orig").exists())
    }

    @Test
    fun deletesItsOwnCopyWhenThereWasNothingToPreserve() {
        val c = prefix()
        val files = payload("nvngx.dll")
        NeuralscaleSettings.stageBridges(c, files, false)

        assertEquals(1, NeuralscaleSettings.unstageBridges(c, files))

        assertFalse(sys32(c, "nvngx.dll").exists())
    }

    @Test
    fun neverTouchesAFileThatIsNotOurs() {
        val c = prefix()
        sys32(c, "nvngx.dll").writeText("somebody else's nvngx, different length")
        val files = payload("nvngx.dll")

        assertEquals(0, NeuralscaleSettings.unstageBridges(c, files))

        assertEquals("somebody else's nvngx, different length", sys32(c, "nvngx.dll").readText())
    }

    @Test
    fun toleratesAMissingPrefixOrPayload() {
        assertEquals(0, NeuralscaleSettings.stageBridges(null, tmp.newFolder("f1"), true))
        assertEquals(0, NeuralscaleSettings.stageBridges(prefix(), tmp.newFolder("f2"), true))
    }

}
