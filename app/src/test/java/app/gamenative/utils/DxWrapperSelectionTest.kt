package app.gamenative.utils

import app.gamenative.utils.DxWrapperSelection.Layers
import com.winlator.core.KeyValueSet
import com.winlator.core.StringUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DxWrapperSelectionTest {
    private fun layers(dxWrapper: String, config: String, driver: String = "wrapper", oldVulkan: Boolean = false) =
        DxWrapperSelection.layers(dxWrapper, KeyValueSet(config), driver, { oldVulkan }, "3.2-0")

    @Test fun bothStoredValuesAreTheCombinedType() {
        assertTrue(DxWrapperSelection.isCombined("dxvk"))
        assertTrue(DxWrapperSelection.isCombined("vkd3d"))
        for (other in listOf("wined3d", "cnc-ddraw", "dxvk-async-1.10.3", "d8vk-1.0", "vkd3d-2.14.1", "", null)) {
            assertFalse(DxWrapperSelection.isCombined(other))
            assertNull(layers(other.orEmpty(), "version=3.2.1-gn2-1,vkd3dVersion=3.2-0"))
        }
    }

    @Test fun newDxvkCarriesVkd3dForBothStoredValues() {
        val config = "version=3.2.1-gn2-1,vkd3dVersion=2.14.1"
        assertEquals(Layers("3.2.1-gn2-1", "2.14.1"), layers("dxvk", config))
        assertEquals(Layers("3.2.1-gn2-1", "2.14.1"), layers("vkd3d", config))
        assertEquals(Layers("2.1.0", "2.14.1"), layers("dxvk", "version=2.1.0,vkd3dVersion=2.14.1"))
    }

    @Test fun missingVkd3dVersionUsesTheDefault() {
        assertEquals(Layers("2.4.1-gplasync", "3.2-0"), layers("dxvk", "version=2.4.1-gplasync"))
        assertEquals(Layers("2.6.1-gplasync", "3.2-0"), layers("vkd3d", ""))
    }

    @Test fun oldDxvkKeepsBuiltinD3d12ForDxvkAndIsSwappedForVkd3d() {
        assertEquals(Layers("1.11.1-sarek", null), layers("dxvk", "version=1.11.1-sarek,vkd3dVersion=3.2-0"))
        assertEquals(Layers("async-1.10.3", null), layers("dxvk", "version=async-1.10.3,vkd3dVersion=3.2-0"))
        assertEquals(Layers("2.0.0", null), layers("dxvk", "version=2.0.0,vkd3dVersion=3.2-0"))
        assertEquals(Layers("2.6.1-gplasync", "3.2-0"), layers("vkd3d", "version=1.11.1-sarek,vkd3dVersion=3.2-0"))
        assertEquals(
            Layers("3.2.1-gn2-1", "3.2-0"),
            DxWrapperSelection.layers("vkd3d", KeyValueSet("version=1.11.1-sarek"), "wrapper", { false }, "3.2-0", "3.2.1-gn2-1"),
        )
    }

    @Test fun vortekLikeDriverBelowVulkan13() {
        val config = "version=3.2.1-gn2-1,vkd3dVersion=2.6"
        for (driver in listOf("vortek", "adreno", "sd-8-elite")) {
            assertEquals(Layers("3.2.1-gn2-1", null), layers("dxvk", config, driver, oldVulkan = true))
            assertEquals(Layers("1.10.3", "2.6"), layers("vkd3d", config, driver, oldVulkan = true))
        }
        assertEquals(Layers("3.2.1-gn2-1", "2.6"), layers("dxvk", config, "vortek", oldVulkan = false))
        assertEquals(Layers("3.2.1-gn2-1", "2.6"), layers("dxvk", config, "wrapper", oldVulkan = true))
    }

    @Test fun listEntryKeepsTheStoredValue() {
        assertEquals(DxWrapperSelection.COMBINED_ENTRY, StringUtils.parseIdentifier("DXVK + VKD3D"))
        assertEquals("dxvk-vkd3d", DxWrapperSelection.entryOf("dxvk"))
        assertEquals("dxvk-vkd3d", DxWrapperSelection.entryOf("vkd3d"))
        assertEquals("wined3d", DxWrapperSelection.entryOf("wined3d"))
        assertEquals("vkd3d", DxWrapperSelection.storedValueOf("dxvk-vkd3d", "vkd3d"))
        assertEquals("dxvk", DxWrapperSelection.storedValueOf("dxvk-vkd3d", "dxvk"))
        assertEquals("dxvk", DxWrapperSelection.storedValueOf("dxvk-vkd3d", "wined3d"))
        assertEquals("cnc-ddraw", DxWrapperSelection.storedValueOf("cnc-ddraw", "vkd3d"))
    }
}
