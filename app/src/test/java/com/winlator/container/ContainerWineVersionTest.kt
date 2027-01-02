package com.winlator.container

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ContainerWineVersionTest {

    @Test
    fun `the id that app 1_4_3 wrote becomes rebuild 12 of Proton 11_0-3`() {
        val container = Container("test")
        container.wineVersion = "proton-12.0-3-arm64ec-12"
        assertEquals("proton-11.0-3-arm64ec-12", container.wineVersion)
    }

    @Test
    fun `a stored container with that id loads as rebuild 12 of Proton 11_0-3`() {
        val container = Container("test")
        container.loadData(JSONObject().put("wineVersion", "proton-12.0-3-arm64ec-12"))
        assertEquals("proton-11.0-3-arm64ec-12", container.wineVersion)
    }

    @Test
    fun `other ids are kept`() {
        for (id in listOf("proton-11.0-3-arm64ec-12", "proton-12.0-1-arm64ec-1", "proton-9.0-arm64ec", "wine-9.2-x86_64")) {
            assertEquals(id, Container.correctedWineVersion(id))
        }
    }
}
