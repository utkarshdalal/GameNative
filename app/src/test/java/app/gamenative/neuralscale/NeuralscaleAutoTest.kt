package app.gamenative.neuralscale

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automatic is a backend id like any other, and the app has two jobs around it: let it through the
 * gates that look for a concrete backend, and never rewrite it into a fixed one. The choice itself
 * belongs to the layer, which is the only side that can see frame times.
 */
class NeuralscaleAutoTest {

    @Test
    fun automaticRunsOnABionicContainerWithAnUpscalerCall() {
        assertTrue(
            NeuralscaleSettings.enabledFor(
                true, NeuralscaleSettings.BACKEND_AUTO, "DLSS",
            ),
        )
    }

    @Test
    fun automaticIsOfferedAlongsideTheFixedBackends() {
        assertTrue(
            NeuralscaleSettings.offered(
                NeuralscaleSettings.BACKEND_AUTO, tempDir(), "DLSS",
            ),
        )
        assertTrue(
            "the layer owns the fallback, so a fixed backend is offered on the same terms",
            NeuralscaleSettings.offered(
                NeuralscaleSettings.BACKEND_GPU_LITE, tempDir(), "DLSS",
            ),
        )
    }

    @Test
    fun automaticIsStillGatedOnTheGameHavingAnUpscalerCall() {
        assertFalse(
            NeuralscaleSettings.offered(
                NeuralscaleSettings.BACKEND_AUTO,
                tempDir(),
                NeuralscaleSettings.GAME_APIS_NONE,
            ),
        )
    }

    @Test
    fun automaticIsUsableWithNoNpuPackInstalled() {
        assertTrue(
            "Automatic starts on FSR 3.1 when no NPU pack is present, so it is never unavailable",
            NeuralscaleSettings.usable(NeuralscaleSettings.BACKEND_AUTO, tempDir()),
        )
    }

    private fun tempDir() = java.io.File(System.getProperty("java.io.tmpdir"), "ns-auto-test")
}
