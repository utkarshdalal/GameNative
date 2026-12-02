package app.gamenative.neuralscale

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether NeuralScale runs at all for a container, and therefore whether every side effect it has
 * -- the layer environment, the payload extraction, the QuickMenu tab -- should happen.
 *
 * The three inputs are the only things that decide it. A container that is not bionic, one whose
 * stored backend is Off, and one whose game makes no upscaler call all have to answer false: the
 * first two would export an environment nothing consumes, and the third would extract a 66 MB
 * payload for a game that cannot use it.
 */
class NeuralscaleEnabledTest {

    @Test
    fun aBionicContainerWithAnUpscalerBackendRuns() {
        assertTrue(NeuralscaleSettings.enabledFor(true, NeuralscaleSettings.BACKEND_GPU_LITE, "DLSS"))
        assertTrue(NeuralscaleSettings.enabledFor(true, NeuralscaleSettings.BACKEND_FSR3_GPU, "FSR"))
        assertTrue(NeuralscaleSettings.enabledFor(true, NeuralscaleSettings.BACKEND_NPU_LITE, "XeSS"))
    }

    @Test
    fun offNeverRuns() {
        listOf("", "DLSS", NeuralscaleSettings.GAME_APIS_NONE).forEach { apis ->
            assertFalse(
                "backend Off must not run with apis '$apis'",
                NeuralscaleSettings.enabledFor(true, NeuralscaleSettings.BACKEND_OFF, apis),
            )
        }
    }

    @Test
    fun aGlibcContainerNeverRuns() {
        assertFalse(NeuralscaleSettings.enabledFor(false, NeuralscaleSettings.BACKEND_GPU_LITE, "DLSS"))
        assertFalse(NeuralscaleSettings.enabledFor(false, NeuralscaleSettings.BACKEND_GPU_LITE, ""))
    }

    @Test
    fun aGameWithNoUpscalerCallNeverRuns() {
        assertFalse(
            NeuralscaleSettings.enabledFor(
                true,
                NeuralscaleSettings.BACKEND_GPU_LITE,
                NeuralscaleSettings.GAME_APIS_NONE,
            ),
        )
    }

    /**
     * No detection result is not the same as a negative one: a container that has never been
     * scanned keeps the feature on, which is what lets a first launch arm it before the scan runs.
     */
    @Test
    fun anUnscannedGameKeepsTheFeatureOn() {
        assertTrue(NeuralscaleSettings.enabledFor(true, NeuralscaleSettings.BACKEND_GPU_LITE, ""))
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
                "$backend must run on a bionic container with an upscaler call",
                NeuralscaleSettings.enabledFor(true, backend, "DLSS,FSR"),
            )
        }
    }
}
