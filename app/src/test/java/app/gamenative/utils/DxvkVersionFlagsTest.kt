package app.gamenative.utils

import com.winlator.core.KeyValueSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DxvkVersionFlagsTest {
    @Test fun asyncFlagsFollowTheBuild() {
        for (id in listOf("2.4.1-gplasync", "2.7.1-1-gplasync-0", "3.2.1-gn2-1", "3.2.1-gn2-arm64ec-1")) {
            assertTrue(id, ManifestComponentHelper.supportsAsync(id))
            assertTrue(id, ManifestComponentHelper.supportsGplAsyncCache(id))
        }
        assertTrue(ManifestComponentHelper.supportsAsync("async-1.10.3"))
        assertFalse(ManifestComponentHelper.supportsGplAsyncCache("async-1.10.3"))
        for (id in listOf("2.7.1", "3.1.1-0", "1.11.1-sarek", "2.4.1-pre-reg-0", "")) {
            assertFalse(id, ManifestComponentHelper.supportsAsync(id))
            assertFalse(id, ManifestComponentHelper.supportsGplAsyncCache(id))
        }
        val config = KeyValueSet("version=3.2.1-gn2-1,async=0,asyncCache=0")
        ManifestComponentHelper.putAsyncFlags(config, "3.2.1-gn2-1")
        assertEquals("1", config.get("async"))
        assertEquals("1", config.get("asyncCache"))
    }

    @Test fun bundledFallbackKeepsWhatTheLaunchNeeds() {
        assertEquals("2.4.1-gplasync", ManifestComponentHelper.bundledDxvkFallback("3.2.1-gn2-1", true, "2.4.1-gplasync"))
        assertEquals("2.6.1-gplasync", ManifestComponentHelper.bundledDxvkFallback("3.2.1-gn2-1", true, "1.11.1-sarek"))
        assertEquals("1.11.1-sarek", ManifestComponentHelper.bundledDxvkFallback("3.2.1-gn2-1", false, "1.11.1-sarek"))
        assertEquals("async-1.10.3", ManifestComponentHelper.bundledDxvkFallback("3.2.1-gn2-1", false, "async-1.10.3"))
        assertEquals("async-1.10.3", ManifestComponentHelper.bundledDxvkFallback("1.10.3", true, "2.4.1-gplasync"))
        assertEquals("1.11.1-sarek", ManifestComponentHelper.bundledDxvkFallback("1.10.3", true, "1.11.1-sarek"))
    }

    @Test fun defaultVkd3dFollowsTheVariant() {
        assertEquals("3.2-0", ManifestComponentHelper.defaultVkd3dVersion("bionic"))
        assertEquals("2.14.1", ManifestComponentHelper.defaultVkd3dVersion("glibc"))
        assertEquals("2.14.1", ManifestComponentHelper.defaultVkd3dVersion(null))
    }
}
