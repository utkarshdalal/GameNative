package app.gamenative.utils

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultProtonInManifestTest {

    @Test
    fun defaultProtonIsInTheManifest() {
        val file = listOf(File("manifest.json"), File("../manifest.json")).first { it.isFile }
        val ids = ManifestRepository.parseManifest(file.readText())!!.items[ManifestContentTypes.PROTON].orEmpty().map { it.id }
        assertTrue("${ContainerUtils.PROTON_DEFAULT} not in $ids", ContainerUtils.PROTON_DEFAULT in ids)
    }
}
