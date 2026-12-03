package app.gamenative.neuralscale

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether NeuralScale runs at all for a container, and therefore whether every side effect it has
 * -- the layer environment, the payload extraction, the QuickMenu tab, the Graphics row -- should
 * happen.
 *
 * Four inputs decide it. A container that is not bionic, one whose stored backend is Off, one whose
 * game makes no upscaler call, and one whose screen size is not 1920x1080 all have to answer false:
 * the first two would export an environment nothing consumes, the third would extract a 66 MB
 * payload for a game that cannot use it, and the fourth asks for an output the layer cannot serve.
 */
class NeuralscaleEnabledTest {

    @Test
    fun aBionicContainerWithAnUpscalerBackendRuns() {
        assertTrue(runs(NeuralscaleSettings.BACKEND_GPU_LITE, "DLSS"))
        assertTrue(runs(NeuralscaleSettings.BACKEND_FSR3_GPU, "FSR"))
        assertTrue(runs(NeuralscaleSettings.BACKEND_NPU_LITE, "XeSS"))
    }

    @Test
    fun offNeverRuns() {
        listOf("", "DLSS", NeuralscaleSettings.GAME_APIS_NONE).forEach { apis ->
            assertFalse(
                "backend Off must not run with apis '$apis'",
                runs(NeuralscaleSettings.BACKEND_OFF, apis),
            )
        }
    }

    @Test
    fun aGlibcContainerNeverRuns() {
        assertFalse(enabledFor(false, NeuralscaleSettings.BACKEND_GPU_LITE, "DLSS", true))
        assertFalse(enabledFor(false, NeuralscaleSettings.BACKEND_GPU_LITE, "", true))
    }

    @Test
    fun aGameWithNoUpscalerCallNeverRuns() {
        assertFalse(
            enabledFor(true, NeuralscaleSettings.BACKEND_GPU_LITE, NeuralscaleSettings.GAME_APIS_NONE, true),
        )
    }

    /**
     * No detection result is not the same as a negative one: a container that has never been
     * scanned keeps the feature on, which is what lets a first launch arm it before the scan runs.
     */
    @Test
    fun anUnscannedGameKeepsTheFeatureOn() {
        assertTrue(enabledFor(true, NeuralscaleSettings.BACKEND_GPU_LITE, "", true))
    }

    @Test
    fun everyOfferedBackendRunsWhenTheGameCanUpscale() {
        val backends = listOf(
            NeuralscaleSettings.BACKEND_FSR3_GPU,
            NeuralscaleSettings.BACKEND_XESS3_GPU,
            NeuralscaleSettings.BACKEND_GPU_LITE,
            NeuralscaleSettings.BACKEND_NPU_LITE,
            NeuralscaleSettings.BACKEND_NPU_FULL,
            NeuralscaleSettings.BACKEND_FSR4_0_NPU,
        )
        backends.forEach { backend ->
            assertTrue(
                "$backend must run on a bionic container with an upscaler call at 1920x1080",
                runs(backend, "DLSS,FSR"),
            )
        }
    }

    @Test
    fun anythingOtherThanTheFixedOutputSizeNeverRuns() {
        val others = listOf(
            "1280x720", "2560x1440", "3840x2160", "1920x1200", "1080x1920",
            "1600x900", "1920x1081", "1919x1080", "640x360",
        )
        others.forEach { size ->
            assertFalse(
                "$size must not run: the layer only serves ${NeuralscaleSettings.OUT_W}x${NeuralscaleSettings.OUT_H}",
                NeuralscaleSettings.resolutionOk(size),
            )
        }
    }

    @Test
    fun theFixedOutputSizeRuns() {
        assertTrue(NeuralscaleSettings.resolutionOk("1920x1080"))
        assertTrue(NeuralscaleSettings.resolutionOk("1920X1080"))
        assertTrue(NeuralscaleSettings.resolutionOk(" 1920 x 1080 "))
    }

    @Test
    fun anUnreadableScreenSizeNeverRuns() {
        listOf(null, "", "default", "1920", "x1080", "0x0", "-1920x1080").forEach { size ->
            assertFalse("'$size' is not a screen size", NeuralscaleSettings.resolutionOk(size))
        }
    }

    @Test
    fun aWrongResolutionBlocksAnOtherwiseValidContainer() {
        assertFalse(enabledFor(true, NeuralscaleSettings.BACKEND_GPU_LITE, "DLSS,FSR", false))
    }

    private fun runs(backend: String, apis: String): Boolean =
        enabledFor(true, backend, apis, true)

    private fun enabledFor(isBionic: Boolean, backend: String, apis: String, resolutionOk: Boolean): Boolean =
        NeuralscaleSettings.enabledFor(isBionic, backend, apis, resolutionOk)
}
