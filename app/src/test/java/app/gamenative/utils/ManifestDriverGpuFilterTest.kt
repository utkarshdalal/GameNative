package app.gamenative.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManifestDriverGpuFilterTest {
    private val manifest = ManifestRepository.parseManifest(
        """
        {"version": 1, "updatedAt": "2026-12-20", "items": {"driver": [
          {"id": "Turnip v27.0.0-GN1", "name": "Turnip_v27.0.0-GN1", "url": "https://x/turnip.zip", "variant": "bionic"},
          {"id": "RADV Xclipse (Mesa 27.0.0-devel-1fb017b)", "name": "radv-xclipse", "url": "https://x/radv.zip",
           "variant": "bionic", "gpu": "xclipse"},
          {"id": "qcom-849", "name": "qcom-849", "url": "https://x/qcom.zip", "variant": "bionic"}
        ]}}
        """.trimIndent(),
    )!!.items.getValue(ManifestContentTypes.DRIVER)
    private val base = listOf("System", "v805", "turnip26.0.0_R8")
    private val radv = "RADV Xclipse (Mesa 27.0.0-devel-1fb017b)"

    private fun ids(renderer: String?, selected: String = "System", installed: List<String> = emptyList()): List<String> {
        val (b, m) = ManifestComponentHelper.graphicsDriversForGpu(base, manifest, ManifestComponentHelper.gpuFamily(renderer), selected)
        return ManifestComponentHelper.buildVersionOptionList(b, installed, m).ids
    }

    @Test
    fun rendererNamesMapToFamilies() {
        assertEquals("adreno", ManifestComponentHelper.gpuFamily("Adreno (TM) 750"))
        assertEquals("xclipse", ManifestComponentHelper.gpuFamily("Samsung Xclipse 940"))
        assertEquals("mali", ManifestComponentHelper.gpuFamily("Mali-G715-Immortalis MC11"))
        assertEquals("powervr", ManifestComponentHelper.gpuFamily("PowerVR B-Series BXM-8-256"))
        assertNull(ManifestComponentHelper.gpuFamily(""))
        assertNull(ManifestComponentHelper.gpuFamily(null))
    }

    @Test
    fun adrenoGetsEveryAdrenoDriver() {
        assertEquals(base + listOf("Turnip v27.0.0-GN1", "qcom-849"), ids("Adreno (TM) 750"))
    }

    @Test
    fun xclipseGetsSystemAndItsOwnDriver() {
        assertEquals(listOf("System", radv), ids("Samsung Xclipse 940"))
    }

    @Test
    fun maliAndPowerVrGetSystemOnly() {
        assertEquals(listOf("System"), ids("Mali-G715"))
        assertEquals(listOf("System"), ids("PowerVR B-Series BXM-8-256"))
    }

    @Test
    fun unknownRendererIsNotFiltered() {
        assertEquals(base + manifest.map { it.id }, ids(""))
    }

    @Test
    fun installedDriversAlwaysShow() {
        assertEquals(listOf("System", "My imported driver", "qcom-849"), ids("Mali-G715", installed = listOf("My imported driver", "qcom-849")))
    }

    @Test
    fun theSavedVersionStays() {
        assertEquals(listOf("System", "Turnip v27.0.0-GN1"), ids("Mali-G715", selected = "Turnip v27.0.0-GN1"))
        assertEquals(listOf("System", "v805"), ids("Samsung Xclipse 940", selected = "v805").filter { it != radv })
    }
}
