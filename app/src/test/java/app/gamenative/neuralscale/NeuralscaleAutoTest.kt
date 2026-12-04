package app.gamenative.neuralscale

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automatic is a backend id like any other, and the app has three jobs around it: let it through
 * the gates that look for a concrete backend, never rewrite it into a fixed one, and leave the
 * choice itself to the layer, which is the only side that can see frame times.
 *
 * The interesting property is the resolution one. Every fixed FSR 4 backend renders into a single
 * 1920x1080 target, so the app substitutes SGSR 2 at any other container size. Automatic must not
 * be substituted: its ladder already contains SGSR 2, and the app has no idea which rung the
 * session will end up on.
 */
class NeuralscaleAutoTest {

    @Test
    fun automaticRunsOnABionicContainerWithAnUpscalerCall() {
        assertTrue(
            NeuralscaleSettings.enabledFor(
                true, NeuralscaleSettings.BACKEND_AUTO, "DLSS", FULL_HD,
            ),
        )
    }

    @Test
    fun automaticIsOfferedAtAContainerSizeNoFixedFsr4BackendAccepts() {
        assertTrue(
            NeuralscaleSettings.offered(
                NeuralscaleSettings.BACKEND_AUTO, tempDir(), "DLSS", "1280x720",
            ),
        )
        assertFalse(
            "the same size is refused for a fixed FSR 4 backend, which is what makes this a test",
            NeuralscaleSettings.offered(
                NeuralscaleSettings.BACKEND_GPU_LITE, tempDir(), "DLSS", "1280x720",
            ),
        )
    }

    @Test
    fun automaticSurvivesTheResolutionFallbackUnchanged() {
        assertTrue(
            "the chooser owns the fallback, so the app must not swap it for SGSR 2",
            NeuralscaleSettings.serveBackendFor(NeuralscaleSettings.BACKEND_AUTO, "1280x720") ==
                NeuralscaleSettings.BACKEND_AUTO,
        )
    }

    @Test
    fun automaticIsStillGatedOnTheGameHavingAnUpscalerCall() {
        assertFalse(
            NeuralscaleSettings.offered(
                NeuralscaleSettings.BACKEND_AUTO,
                tempDir(),
                NeuralscaleSettings.GAME_APIS_NONE,
                FULL_HD,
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

    private companion object {
        const val FULL_HD = "1920x1080"
    }
}
