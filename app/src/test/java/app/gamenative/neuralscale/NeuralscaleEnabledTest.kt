package app.gamenative.neuralscale

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether NeuralScale runs at all for a container, and therefore whether every side effect it has
 * -- the layer environment, the payload extraction, the QuickMenu tab, the Graphics row -- should
 * happen.
 *
 * Two facts decide it: the container is bionic, and its stored backend is not Off. The screen size
 * is not part of that decision. The upscaler scales whatever the guest hands it, and the fixed
 * internal size the FSR 4 tensors work at is an implementation detail of that backend, not a
 * requirement the container has to meet.
 */
class NeuralscaleEnabledTest {

    @Test
    fun aBionicContainerWithAnUpscalerBackendRuns() {
        assertTrue(runs(NeuralscaleSettings.BACKEND_GPU_LITE, "DLSS"))
        assertTrue(runs(NeuralscaleSettings.BACKEND_FSR3_GPU, "FSR"))
        assertTrue(runs(NeuralscaleSettings.BACKEND_NPU_LITE, "XeSS"))
        assertTrue(runs(NeuralscaleSettings.BACKEND_SGSR2_GPU, "FSR"))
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
        assertFalse(enabledFor(false, NeuralscaleSettings.BACKEND_GPU_LITE, "DLSS"))
        assertFalse(enabledFor(false, NeuralscaleSettings.BACKEND_GPU_LITE, ""))
    }

    @Test
    fun aGameWithNoUpscalerCallNeverRuns() {
        assertFalse(
            enabledFor(true, NeuralscaleSettings.BACKEND_GPU_LITE, NeuralscaleSettings.GAME_APIS_NONE),
        )
    }

    /**
     * No detection result is not the same as a negative one: a container that has never been
     * scanned keeps the feature on, which is what lets a first launch arm it before the scan runs.
     */
    @Test
    fun anUnscannedGameKeepsTheFeatureOn() {
        assertTrue(enabledFor(true, NeuralscaleSettings.BACKEND_GPU_LITE, ""))
    }

    @Test
    fun everyOfferedBackendRunsWhenTheGameCanUpscale() {
        val backends = listOf(
            NeuralscaleSettings.BACKEND_FSR3_GPU,
            NeuralscaleSettings.BACKEND_SGSR2_GPU,
            NeuralscaleSettings.BACKEND_GPU_LITE,
            NeuralscaleSettings.BACKEND_NPU_LITE,
            NeuralscaleSettings.BACKEND_NPU_FULL,
        )
        backends.forEach { backend ->
            assertTrue(
                "$backend must run on a bionic container with an upscaler call",
                runs(backend, "DLSS,FSR"),
            )
        }
    }

    @Test
    fun everyBackendWithoutAPackRequirementIsOffered() {
        val backends = listOf(
            NeuralscaleSettings.BACKEND_OFF,
            NeuralscaleSettings.BACKEND_AUTO,
            NeuralscaleSettings.BACKEND_FSR3_GPU,
            NeuralscaleSettings.BACKEND_SGSR2_GPU,
            NeuralscaleSettings.BACKEND_GPU_LITE,
        )
        backends.forEach { backend ->
            assertTrue(
                "$backend must be offered when the game calls an upscaler",
                NeuralscaleSettings.offered(backend, java.io.File("/nonexistent"), "DLSS"),
            )
        }
    }

    @Test
    fun aGameWithNoUpscalerCallIsOfferedNothing() {
        assertFalse(
            NeuralscaleSettings.offered(
                NeuralscaleSettings.BACKEND_GPU_LITE,
                java.io.File("/nonexistent"),
                NeuralscaleSettings.GAME_APIS_NONE,
            ),
        )
    }

    private fun runs(backend: String, apis: String): Boolean = enabledFor(true, backend, apis)

    private fun enabledFor(isBionic: Boolean, backend: String, apis: String): Boolean =
        NeuralscaleSettings.enabledFor(isBionic, backend, apis)
}
