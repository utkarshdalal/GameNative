package app.gamenative.utils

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
        ]}}
        """.trimIndent(),
    )!!
    private val dxvk = manifest.items.getValue(ManifestContentTypes.DXVK)

    @Test
    fun arm64ecProtonGetsTheArm64ecPackage() {
        val pkg = ManifestComponentHelper.packageForProton(dxvk[0], "proton-11.0-arm64ec-3")
        assertEquals("3.2.1-gn2-arm64ec-1", pkg.id)
        assertEquals("https://x/dxvk-arm64ec.wcp", pkg.url)
        assertNull(pkg.arm64ec)
        assertEquals("3.2.1-gn2-arm64ec-1", ManifestComponentHelper.versionForProton("3.2.1-gn2-1", "proton-11.0-arm64ec-3", dxvk))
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
}
