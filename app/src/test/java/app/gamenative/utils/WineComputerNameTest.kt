package app.gamenative.utils

import com.winlator.core.WineRegistryEditor
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WineComputerNameTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun userReg(body: String = ""): File =
        tmpDir.newFile("user.reg").apply {
            writeText("WINE REGISTRY Version 2\n;; All keys relative to \\\\User\\\\S-1-5-21-0-0-0-1000\n\n#arch=win64\n\n$body")
        }

    private fun systemReg(name: String?): File =
        tmpDir.newFile("system.reg").apply {
            val value = if (name == null) "" else "\"ComputerName\"=\"$name\"\n"
            writeText(
                "WINE REGISTRY Version 2\n;; All keys relative to \\\\Machine\n\n#arch=win64\n\n" +
                    "[System\\\\CurrentControlSet\\\\Control\\\\ComputerName\\\\ComputerName] 1700000000\n$value",
            )
        }

    /** The layout of a prefix created by Wine 10 or later: the name is under ControlSet001. */
    private fun linkedSystemReg(name: String?): File =
        tmpDir.newFile("system.reg").apply {
            val value = if (name == null) "" else "\"ComputerName\"=\"$name\"\n"
            writeText(
                "WINE REGISTRY Version 2\n;; All keys relative to \\\\Machine\n\n#arch=win64\n\n" +
                    "[System\\\\ControlSet001\\\\Control\\\\ComputerName\\\\ComputerName] 1700000000\n$value\n" +
                    "[System\\\\CurrentControlSet] 1700000000\n#link\n" +
                    "\"SymbolicLinkValue\"=hex(6):5c,00,52,00,65,00,67,00\n",
            )
        }

    private fun option(userReg: File): String? = WineRegistryEditor(userReg).use {
        it.getStringValue(WineComputerName.NETWORK_KEY, WineComputerName.USE_DNS_COMPUTER_NAME, null)
    }

    @Test
    fun `reads the stored name`() {
        assertEquals("192", WineComputerName.storedName(systemReg("192")))
    }

    @Test
    fun `reads the stored name of a prefix whose CurrentControlSet is a link`() {
        assertEquals("192", WineComputerName.storedName(linkedSystemReg("192")))
    }

    @Test
    fun `reads no name from a prefix whose CurrentControlSet is a link and has none`() {
        assertNull(WineComputerName.storedName(linkedSystemReg(null)))
    }

    @Test
    fun `turns the option off for a prefix whose CurrentControlSet is a link`() {
        val userReg = userReg()

        WineComputerName.keepStoredName(userReg, linkedSystemReg("192"), "192")

        assertEquals("N", option(userReg))
    }

    @Test
    fun `puts the previous name back where a linked prefix stores it`() {
        val userReg = userReg()
        val systemReg = linkedSystemReg("LOCALHOST")

        WineComputerName.keepStoredName(userReg, systemReg, "192")

        assertEquals("192", WineComputerName.storedName(systemReg))
        assertEquals(
            "192",
            WineRegistryEditor(systemReg).use { it.getStringValue(WineComputerName.COMPUTER_NAME_KEYS[1], "ComputerName", null) },
        )
        assertFalse(systemReg.readText().contains("[System\\\\CurrentControlSet\\\\Control"))
        assertEquals("N", option(userReg))
    }

    @Test
    fun `puts the previous name back when the replaced registry has none`() {
        val userReg = userReg()
        val systemReg = linkedSystemReg(null)

        WineComputerName.keepStoredName(userReg, systemReg, "192")

        assertEquals("192", WineComputerName.storedName(systemReg))
        assertEquals("N", option(userReg))
    }

    @Test
    fun `there is no stored name without the value, with an empty one, or without the file`() {
        assertNull(WineComputerName.storedName(systemReg(null)))
        assertNull(WineComputerName.storedName(userReg()))
        assertNull(WineComputerName.storedName(File(tmpDir.root, "missing.reg")))
        tmpDir.newFile("empty.reg").let { emptyName ->
            emptyName.writeText(
                "WINE REGISTRY Version 2\n\n" +
                    "[System\\\\CurrentControlSet\\\\Control\\\\ComputerName\\\\ComputerName] 1700000000\n\"ComputerName\"=\"\"\n",
            )
            assertNull(WineComputerName.storedName(emptyName))
        }
    }

    @Test
    fun `turns the option off for a prefix that has a name`() {
        val userReg = userReg("[Software\\\\Wine\\\\Drivers] 1700000000\n\"Audio\"=\"alsa\"\n")
        val systemReg = systemReg("192")

        WineComputerName.keepStoredName(userReg, systemReg, "192")

        assertEquals("N", option(userReg))
        assertEquals("192", WineComputerName.storedName(systemReg))
        assertEquals("alsa", WineRegistryEditor(userReg).use { it.getStringValue("Software\\Wine\\Drivers", "Audio", null) })
    }

    @Test
    fun `puts the previous name back after the registry was replaced from a template`() {
        val userReg = userReg()
        val systemReg = systemReg("LOCALHOST")

        WineComputerName.keepStoredName(userReg, systemReg, "192")

        assertEquals("192", WineComputerName.storedName(systemReg))
        assertEquals("N", option(userReg))
    }

    @Test
    fun `a new prefix keeps the name from its template`() {
        val userReg = userReg()
        val systemReg = systemReg("LOCALHOST")

        WineComputerName.keepStoredName(userReg, systemReg, null)

        assertEquals("LOCALHOST", WineComputerName.storedName(systemReg))
        assertEquals("N", option(userReg))
    }

    @Test
    fun `leaves the option alone while the prefix has no name`() {
        val userReg = userReg()
        val before = userReg.readText()
        val systemReg = systemReg(null)

        WineComputerName.keepStoredName(userReg, systemReg, null)

        assertNull(option(userReg))
        assertEquals(before, userReg.readText())
        assertNull(WineComputerName.storedName(systemReg))
    }

    @Test
    fun `leaves an option value that is already set`() {
        val userReg = userReg("[Software\\\\Wine\\\\Network] 1700000000\n\"UseDnsComputerName\"=\"Y\"\n")
        val before = userReg.readText()

        WineComputerName.keepStoredName(userReg, systemReg("192"), "192")

        assertEquals("Y", option(userReg))
        assertEquals(before, userReg.readText())
    }

    @Test
    fun `a second call changes nothing`() {
        val userReg = userReg()
        val systemReg = systemReg("192")
        WineComputerName.keepStoredName(userReg, systemReg, "192")
        val userOnce = userReg.readText()
        val systemOnce = systemReg.readText()

        WineComputerName.keepStoredName(userReg, systemReg, "192")

        assertEquals(userOnce, userReg.readText())
        assertEquals(systemOnce, systemReg.readText())
    }

    @Test
    fun `does nothing when a registry file is missing`() {
        val missing = File(tmpDir.root, "missing.reg")
        val systemReg = systemReg("192")
        val before = systemReg.readText()

        WineComputerName.keepStoredName(missing, systemReg, "10")

        assertFalse(missing.exists())
        assertEquals(before, systemReg.readText())
    }
}
