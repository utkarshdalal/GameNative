package com.winlator.container

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ContainerOverlayStaleBuiltinsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val builtin = "MZ".toByteArray() + ByteArray(62) + "Wine builtin DLL".toByteArray()
    private val native = "MZ".toByteArray() + ByteArray(62) + "a game's own file".toByteArray()

    private fun put(root: File, rel: String, bytes: ByteArray): File =
        File(root, rel).apply {
            parentFile!!.mkdirs()
            writeBytes(bytes)
        }

    @Test
    fun `a builtin of another Wine build is dropped from system32, syswow64 and drivers when the base has the file`() {
        val upper = tmp.newFolder("upper")
        val base = tmp.newFolder("base")
        val rels = listOf(
            "drive_c/windows/system32/kernel32.dll",
            "drive_c/windows/syswow64/kernel32.dll",
            "drive_c/windows/system32/drivers/mountmgr.sys",
            "drive_c/windows/system32/drivers/winebus.sys",
        )
        for (rel in rels) {
            put(upper, rel, builtin)
            put(base, rel, builtin + byteArrayOf(1))
        }

        assertEquals(rels.size, ContainerOverlayMigrator.dropStaleBuiltins(upper, base))
        for (rel in rels) assertFalse(rel, File(upper, rel).exists())
    }

    @Test
    fun `a driver that is not a Wine builtin, or that the base does not have, is kept`() {
        val upper = tmp.newFolder("upper")
        val base = tmp.newFolder("base")
        val gameDriver = put(upper, "drive_c/windows/system32/drivers/anticheat.sys", native)
        put(base, "drive_c/windows/system32/drivers/anticheat.sys", builtin)
        val onlyInContainer = put(upper, "drive_c/windows/system32/drivers/old.sys", builtin)

        assertEquals(0, ContainerOverlayMigrator.dropStaleBuiltins(upper, base))
        assertTrue(gameDriver.exists())
        assertTrue(onlyInContainer.exists())
    }
}
