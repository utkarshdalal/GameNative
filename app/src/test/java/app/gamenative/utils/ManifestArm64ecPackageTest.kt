package app.gamenative.utils

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestArm64ecPackageTest {
    private val manifest = ManifestRepository.parseManifest(
        """
        {"version": 1, "updatedAt": "2026-12-18", "items": {"dxvk": [
          {"id": "3.2.1-gn2-1", "name": "DXVK 3.2.1", "url": "https://x/dxvk.wcp", "variant": "bionic",
           "arm64ec": {"id": "3.2.1-gn2-arm64ec-1", "url": "https://x/dxvk-arm64ec.wcp"}},
          {"id": "2.7.1-1", "name": "DXVK 2.7.1", "url": "https://x/dxvk-2.7.1.wcp", "variant": "bionic"}
        ], "vkd3d": [
          {"id": "3.2-0", "name": "VKD3D 3.2", "url": "https://x/vkd3d.wcp", "variant": "bionic",
           "arm64ec": {"id": "3.2-arm64ec-0", "url": "https://x/vkd3d-arm64ec.wcp"}},
          {"id": "3.1-gn1-0", "name": "VKD3D 3.1", "url": "https://x/vkd3d-3.1.wcp", "variant": "bionic"}
        ]}}
        """.trimIndent(),
    )!!
    private val dxvk = manifest.items.getValue(ManifestContentTypes.DXVK)
    private val vkd3d = manifest.items.getValue(ManifestContentTypes.VKD3D)

    @Test
    fun arm64ecProtonGetsTheArm64ecPackage() {
        val pkg = ManifestComponentHelper.packageForProton(dxvk[0], "proton-11.0-arm64ec-3")
        assertEquals("3.2.1-gn2-arm64ec-1", pkg.id)
        assertEquals("https://x/dxvk-arm64ec.wcp", pkg.url)
        assertNull(pkg.arm64ec)
        assertEquals("3.2.1-gn2-arm64ec-1", ManifestComponentHelper.versionForProton("3.2.1-gn2-1", "proton-11.0-arm64ec-3", dxvk))
    }

    @Test
    fun cpuWithoutLseKeepsTheEntryOnArm64ecProton() {
        assertSame(dxvk[0], ManifestComponentHelper.packageForProton(dxvk[0], "proton-11.0-arm64ec-3", cpuHasLse = false))
        assertSame(vkd3d[0], ManifestComponentHelper.packageForProton(vkd3d[0], "proton-11.0-arm64ec-3", cpuHasLse = false))
        assertEquals("3.2.1-gn2-1", ManifestComponentHelper.versionForProton("3.2.1-gn2-1", "proton-11.0-arm64ec-3", dxvk, cpuHasLse = false))
        assertEquals("3.2-0", ManifestComponentHelper.versionForProton("3.2-0", "proton-11.0-arm64ec-3", vkd3d, cpuHasLse = false))
    }

    @Test
    fun x64ProtonAndEntriesWithoutArm64ecKeepTheEntry() {
        assertSame(dxvk[0], ManifestComponentHelper.packageForProton(dxvk[0], "proton-11.0-x86_64-3"))
        assertSame(dxvk[1], ManifestComponentHelper.packageForProton(dxvk[1], "proton-11.0-arm64ec-3"))
        assertEquals("3.2.1-gn2-1", ManifestComponentHelper.versionForProton("3.2.1-gn2-1", "proton-11.0-x86_64-3", dxvk))
        assertEquals("2.7.1-1", ManifestComponentHelper.versionForProton("2.7.1-1", "proton-11.0-arm64ec-3", dxvk))
        assertEquals("imported-1", ManifestComponentHelper.versionForProton("imported-1", "proton-11.0-arm64ec-3", dxvk))
    }

    @Test
    fun installedArm64ecPackageIsNotItsOwnOption() {
        val options = ManifestComponentHelper.buildVersionOptionList(
            emptyList(),
            listOf("3.2.1-gn2-1", "3.2.1-gn2-arm64ec-1"),
            dxvk,
        )
        assertTrue("3.2.1-gn2-1" in options.ids)
        assertFalse("3.2.1-gn2-arm64ec-1" in options.ids)
    }

    @Test
    fun malformedArm64ecBlockFallsBackToTheRegularEntry() {
        val parsed = ManifestRepository.parseManifest(
            """{"version": 1, "updatedAt": "x", "items": {"dxvk": [
              {"id": "a-1", "name": "A", "url": "https://x/a.wcp", "arm64ec": {"url": "https://x/a-arm64ec.wcp"}},
              {"id": "b-1", "name": "B", "url": "https://x/b.wcp", "arm64ec": {}}
            ]}}""",
        )!!
        val entries = parsed.items.getValue(ManifestContentTypes.DXVK)
        assertEquals(2, entries.size)
        entries.forEach { assertSame(it, ManifestComponentHelper.packageForProton(it, "proton-11.0-arm64ec-3")) }
    }

    @Test
    fun arm64ecBuildCountsAsInstalledOnArm64ecProtonOnly() {
        val installed = listOf("3.2.1-gn2-arm64ec-1")
        val arm64ec = ManifestComponentHelper.buildVersionOptionList(emptyList(), installed, dxvk, "proton-11.0-arm64ec-3")
        assertFalse(arm64ec.muted[arm64ec.ids.indexOf("3.2.1-gn2-1")])
        val x64 = ManifestComponentHelper.buildVersionOptionList(emptyList(), installed, dxvk, "proton-11.0-x86_64-3")
        assertTrue(x64.muted[x64.ids.indexOf("3.2.1-gn2-1")])
        assertTrue(x64.muted[x64.ids.indexOf("2.7.1-1")])
    }

    @Test
    fun vkd3dEntryPicksItsArm64ecBuildOnArm64ecProtonOnly() {
        val pkg = ManifestComponentHelper.packageForProton(vkd3d[0], "proton-11.0-arm64ec-3")
        assertEquals("3.2-arm64ec-0", pkg.id)
        assertEquals("https://x/vkd3d-arm64ec.wcp", pkg.url)
        assertEquals("3.2-arm64ec-0", ManifestComponentHelper.versionForProton("3.2-0", "proton-11.0-arm64ec-3", vkd3d))
        assertEquals("3.2-0", ManifestComponentHelper.versionForProton("3.2-0", "proton-11.0-x86_64-3", vkd3d))
        assertSame(vkd3d[1], ManifestComponentHelper.packageForProton(vkd3d[1], "proton-11.0-arm64ec-3"))
    }

    @Test
    fun installedVkd3dArm64ecBuildIsHiddenAndCountsOnArm64ecProtonOnly() {
        val installed = listOf("3.2-arm64ec-0")
        val arm64ec = ManifestComponentHelper.buildVersionOptionList(emptyList(), installed, vkd3d, "proton-11.0-arm64ec-3")
        assertFalse("3.2-arm64ec-0" in arm64ec.ids)
        assertFalse(arm64ec.muted[arm64ec.ids.indexOf("3.2-0")])
        val x64 = ManifestComponentHelper.buildVersionOptionList(emptyList(), installed, vkd3d, "proton-11.0-x86_64-3")
        assertFalse("3.2-arm64ec-0" in x64.ids)
        assertTrue(x64.muted[x64.ids.indexOf("3.2-0")])
    }

    @Test
    fun installedRegularBuildIsNotInstalledOnArm64ecProton() {
        val installed = listOf("3.2-0")
        val arm64ec = ManifestComponentHelper.buildVersionOptionList(emptyList(), installed, vkd3d, "proton-11.0-arm64ec-3")
        assertTrue(arm64ec.muted[arm64ec.ids.indexOf("3.2-0")])
        val x64 = ManifestComponentHelper.buildVersionOptionList(emptyList(), installed, vkd3d, "proton-11.0-x86_64-3")
        assertFalse(x64.muted[x64.ids.indexOf("3.2-0")])
    }

    @Test
    fun shippedDxvkAndVkd3dEntriesCarryTheirArm64ecBuilds() {
        val file = listOf(File("manifest.json"), File("../manifest.json")).first { it.isFile }
        val items = ManifestRepository.parseManifest(file.readText())!!.items
        val dxvk = items.getValue(ManifestContentTypes.DXVK).first { it.id == "3.2.1-gn2-1" }
        assertEquals("3.2.1-gn2-arm64ec-1", dxvk.arm64ec?.id)
        val vkd3d = items.getValue(ManifestContentTypes.VKD3D).first { it.id == "3.2-0" }
        assertEquals("3.2-arm64ec-0", vkd3d.arm64ec?.id)
    }
}
