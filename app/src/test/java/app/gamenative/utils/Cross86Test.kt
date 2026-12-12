package app.gamenative.utils

import com.winlator.core.WineRegistryEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class Cross86Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newSystemReg(): java.io.File =
        tempFolder.newFile("system.reg").apply { writeText("REGEDIT4\n") }

    private fun defaultModule(file: java.io.File): String? =
        WineRegistryEditor(file).use { it.getStringValue(Cross86.ARM64EC_MODULE_KEY, null) }

    @Test
    fun isSelected_acceptsOnlyCross86() {
        assertTrue(Cross86.isSelected("Cross86"))
        assertTrue(Cross86.isSelected("cross86"))
        assertFalse(Cross86.isSelected("FEXCore"))
        assertFalse(Cross86.isSelected("Box64"))
        assertFalse(Cross86.isSelected(null))
        assertFalse(Cross86.isSelected(""))
    }

    @Test
    fun applyArm64ecModule_selectsCross86Dll() {
        val reg = newSystemReg()

        Cross86.applyArm64ecModule(reg, true)

        assertEquals(Cross86.ARM64EC_DLL, defaultModule(reg))
    }

    @Test
    fun applyArm64ecModule_restoresFexDllWhenDeselected() {
        val reg = newSystemReg()

        Cross86.applyArm64ecModule(reg, true)
        Cross86.applyArm64ecModule(reg, false)

        assertEquals("libarm64ecfex.dll", defaultModule(reg))
    }

    @Test
    fun applyArm64ecModule_leavesAnAbsentModuleUntouched() {
        val reg = newSystemReg()

        Cross86.applyArm64ecModule(reg, false)

        assertNull(defaultModule(reg))
    }
}
