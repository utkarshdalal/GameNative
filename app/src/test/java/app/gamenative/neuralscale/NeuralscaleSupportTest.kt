package app.gamenative.neuralscale

import com.winlator.container.Container
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NeuralscaleSupportTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun container(variant: String, sdks: List<String>?): Container {
        val root = tmp.newFolder()
        if (sdks != null) {
            val array = sdks.joinToString(",") { "\"$it\"" }
            File(root, "file_detection.json").writeText("""{"rv":"test","engines":[],"sdks":[$array]}""")
        }
        return Container("TEST_1").apply {
            setRootDir(root)
            setContainerVariant(variant)
        }
    }

    @Test
    fun aBionicGameWithAnUpscalerSdkSupportsUpscaling() {
        assertTrue(NeuralscaleSettings.supportsUpscaling(container(Container.BIONIC, listOf("NVIDIA_DLSS"))))
        assertTrue(NeuralscaleSettings.supportsUpscaling(container(Container.BIONIC, listOf("AMD_FidelityFX_SDK"))))
    }

    @Test
    fun anUnscannedBionicGameSupportsUpscaling() {
        assertTrue(NeuralscaleSettings.supportsUpscaling(container(Container.BIONIC, null)))
    }

    @Test
    fun aGameWithNoUpscalerApiDoesNotSupportUpscaling() {
        assertFalse(NeuralscaleSettings.supportsUpscaling(container(Container.BIONIC, emptyList())))
    }

    @Test
    fun aGlibcContainerDoesNotSupportUpscaling() {
        assertFalse(NeuralscaleSettings.supportsUpscaling(container("glibc", listOf("NVIDIA_DLSS"))))
    }

    @Test
    fun aNullContainerDoesNotSupportUpscaling() {
        assertFalse(NeuralscaleSettings.supportsUpscaling(null))
    }
}
