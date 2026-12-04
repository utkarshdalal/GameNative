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
class NeuralscaleNgxRegistryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val sigGuid = "{41FCC608-8496-4DEF-B43E-7D9BD675A6FF}"

    private fun prefixWithReg(): Container {
        val root = tmp.newFolder("container")
        val wine = File(root, ".wine")
        File(wine, "drive_c/windows/system32").mkdirs()
        File(wine, "system.reg").writeText(
            "[Software\\\\\\\\NVIDIA Corporation\\\\\\\\Global\\\\\\\\NGXCore] 1700000000\n" +
                "#time=1dbffe81e4f26ba\n" +
                "\"FullPath\"=\"C:\\\\Windows\\\\System32\"\n\n",
        )
        return Container("TEST_1").apply { setRootDir(root) }
    }

    private fun regText(container: Container): String =
        File(container.rootDir, ".wine/system.reg").readText()

    @Test
    fun writesTheSignatureOverrideIntoEveryRealKeyBase() {
        val container = prefixWithReg()
        assertTrue(NeuralscaleSettings.applyNgxRegistry(container))
        val text = regText(container)

        listOf(
            "Software\\NVIDIA Corporation\\Global",
            "System\\ControlSet001\\Services\\nvlddmkm",
        ).forEach { base ->
            assertTrue(
                "key base $base is present; keys were " +
                    text.lines().filter { it.startsWith("[") }.joinToString(" | "),
                text.contains("[" + base.replace("\\", "\\\\") + "]"),
            )
            assertTrue("signature override written into $base", text.contains("\"$sigGuid\"=hex:01"))
        }
        assertEquals("one override value per real key base", 2, text.split("\"$sigGuid\"=hex:01").size - 1)
    }

    @Test
    fun writesNgxPathAndEnableUnderEveryBase() {
        val container = prefixWithReg()
        assertTrue(NeuralscaleSettings.applyNgxRegistry(container))
        val text = regText(container)

        assertEquals("NGXPath under each real base", 2, text.split("\"NGXPath\"=\"C:\\\\windows\\\\system32\"").size - 1)
        assertEquals("Enable under each real base", 2, text.split("\"Enable\"=dword:00000001").size - 1)
    }

    @Test
    fun keepsTheFullPathThatWasAlreadyThere() {
        val container = prefixWithReg()
        assertTrue(NeuralscaleSettings.applyNgxRegistry(container))
        assertEquals(
            "FullPath is written for both real bases and keeps its value",
            2,
            regText(container).split("\"FullPath\"=\"C:\\\\windows\\\\system32\"").size - 1,
        )
    }

    @Test
    fun createsTheNgxModelsDirectoryNgxExpects() {
        val container = prefixWithReg()
        assertTrue(NeuralscaleSettings.applyNgxRegistry(container))
        assertTrue(File(container.rootDir, ".wine/drive_c/ProgramData/NVIDIA/NGX/models").isDirectory)
    }

    @Test
    fun isIdempotentAcrossRepeatedLaunches() {
        val container = prefixWithReg()
        repeat(3) { assertTrue(NeuralscaleSettings.applyNgxRegistry(container)) }
        assertEquals("the GUID is not duplicated", 2, regText(container).split(sigGuid).size - 1)
    }

    @Test
    fun neverWritesUnderTheCurrentControlSetSymbolicLink() {
        val container = prefixWithReg()
        val reg = File(container.rootDir, ".wine/system.reg")
        reg.writeText(
            reg.readText() +
                "[System\\\\CurrentControlSet] 1753725024\n" +
                "#time=1dbffe8186200d8\n" +
                "#link\n" +
                "\"SymbolicLinkValue\"=hex(6):5c,00,52,00,65,00,67,00\n\n",
        )

        assertTrue(NeuralscaleSettings.applyNgxRegistry(container))

        val text = regText(container)
        assertFalse(
            "a wine link key must never gain children",
            text.contains("[System\\\\CurrentControlSet\\\\Services"),
        )
        assertTrue("the link itself survives", text.contains("[System\\\\CurrentControlSet]"))
    }

    @Test
    fun healsAPrefixAlreadyBrokenByTheOldThreeBaseWrite() {
        val container = prefixWithReg()
        val reg = File(container.rootDir, ".wine/system.reg")
        reg.writeText(
            reg.readText() +
                "[System\\\\CurrentControlSet] 1753725024\n" +
                "#link\n" +
                "\"SymbolicLinkValue\"=hex(6):5c,00,52,00,65,00,67,00\n\n" +
                "[System\\\\CurrentControlSet\\\\Services\\\\nvlddmkm] 1796351045\n" +
                "\"{41FCC608-8496-4DEF-B43E-7D9BD675A6FF}\"=hex:01\n\n",
        )
        assertTrue(regText(container).contains("[System\\\\CurrentControlSet\\\\Services\\\\nvlddmkm]"))

        assertTrue(NeuralscaleSettings.removeNgxRegistry(container))

        assertFalse(
            "the corruption is repaired",
            regText(container).contains("[System\\\\CurrentControlSet\\\\Services"),
        )
    }

    @Test
    fun disablesTheFabricatedDriverServiceSoNothingTriesToLoadIt() {
        val container = prefixWithReg()
        assertTrue(NeuralscaleSettings.applyNgxRegistry(container))
        assertTrue(
            "Start=4 means SERVICE_DISABLED",
            regText(container).contains("\"Start\"=dword:00000004"),
        )
    }

    @Test
    fun refusesAPrefixWithNoSystemReg() {
        val container = Container("TEST_2").apply { setRootDir(tmp.newFolder("bare")) }
        assertFalse(NeuralscaleSettings.applyNgxRegistry(container))
    }

    @Test
    fun refusesANullContainer() {
        assertFalse(NeuralscaleSettings.applyNgxRegistry(null))
        assertFalse(NeuralscaleSettings.removeNgxRegistry(null))
        assertEquals(0, NeuralscaleSettings.unstageBridges(null, tmp.newFolder("nofiles")))
    }

    private fun payload(filesDir: File, name: String, body: ByteArray): File {
        val dir = File(filesDir, "neuralscale/dll")
        dir.mkdirs()
        return File(dir, name).apply { writeBytes(body) }
    }

    @Test
    fun removingClearsEveryValueTheSpoofAdded() {
        val container = prefixWithReg()
        assertTrue(NeuralscaleSettings.applyNgxRegistry(container))
        assertTrue(NeuralscaleSettings.removeNgxRegistry(container))

        val text = regText(container)
        assertFalse("the override is gone", text.contains(sigGuid))
        assertFalse("NGXPath is gone", text.contains("\"NGXPath\""))
        assertFalse("Enable is gone", text.contains("\"Enable\"=dword:00000001"))
    }

    @Test
    fun removingKeepsTheFullPathThatPredatesTheSpoof() {
        val container = prefixWithReg()
        val before = regText(container)
        assertTrue(NeuralscaleSettings.applyNgxRegistry(container))
        assertTrue(NeuralscaleSettings.removeNgxRegistry(container))

        val key = "Software\\\\NVIDIA Corporation\\\\Global\\\\NGXCore"
        assertTrue(
            "the pre-existing NGXCore key still holds FullPath",
            regText(container).contains("[$key]"),
        )
        assertTrue(
            "FullPath survives the round trip",
            regText(container).contains("\"FullPath\"=\"C:\\\\windows\\\\system32\""),
        )
        assertTrue("the fixture value was there before us", before.contains("\"FullPath\""))
    }

    @Test
    fun removingIsANoOpWhenTheSpoofWasNeverApplied() {
        val container = prefixWithReg()
        val before = regText(container)
        assertFalse(NeuralscaleSettings.removeNgxRegistry(container))
        assertEquals("system.reg is untouched", before, regText(container))
    }

    @Test
    fun unstagingRemovesOnlyTheCopiesWeWrote() {
        val container = prefixWithReg()
        val filesDir = tmp.newFolder("files")
        payload(filesDir, "nvngx.dll", byteArrayOf(1, 2, 3))
        payload(filesDir, "nvapi64.dll", byteArrayOf(4, 5, 6))
        val system32 = File(container.rootDir, ".wine/drive_c/windows/system32")
        File(system32, "nvngx.dll").writeBytes(byteArrayOf(1, 2, 3))
        File(system32, "nvapi64.dll").writeBytes(byteArrayOf(4, 5, 6))

        assertEquals(2, NeuralscaleSettings.unstageBridges(container, filesDir))
        assertFalse(File(system32, "nvngx.dll").exists())
        assertFalse(File(system32, "nvapi64.dll").exists())
    }

    @Test
    fun unstagingLeavesANativeDllOfTheSameNameInPlace() {
        val container = prefixWithReg()
        val filesDir = tmp.newFolder("files")
        payload(filesDir, "nvngx.dll", byteArrayOf(1, 2, 3))
        val system32 = File(container.rootDir, ".wine/drive_c/windows/system32")
        File(system32, "nvngx.dll").writeBytes(byteArrayOf(9, 9, 9, 9, 9))

        assertEquals("a foreign nvngx is not ours to delete", 0, NeuralscaleSettings.unstageBridges(container, filesDir))
        assertTrue(File(system32, "nvngx.dll").exists())
    }

    @Test
    fun theFullSpoofCycleLeavesNothingBehind() {
        val container = prefixWithReg()
        val filesDir = tmp.newFolder("files")
        payload(filesDir, "nvngx.dll", byteArrayOf(7, 7, 7))
        val system32 = File(container.rootDir, ".wine/drive_c/windows/system32")

        assertTrue(NeuralscaleSettings.applyNgxRegistry(container))
        File(system32, "nvngx.dll").writeBytes(byteArrayOf(7, 7, 7))
        assertTrue(File(system32, "nvngx.dll").exists())

        assertTrue(NeuralscaleSettings.removeNgxRegistry(container))
        assertEquals(1, NeuralscaleSettings.unstageBridges(container, filesDir))

        assertFalse(regText(container).contains(sigGuid))
        assertFalse(File(system32, "nvngx.dll").exists())
        assertFalse(NeuralscaleSettings.removeNgxRegistry(container))
    }
}
