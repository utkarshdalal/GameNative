package app.gamenative.neuralscale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether NeuralScale runs at all for a container, and therefore whether every side effect it has
 * -- the layer environment, the payload extraction, the QuickMenu tab, the Graphics row -- should
 * happen, and which backend actually serves the frame.
 *
 * Three facts decide whether it runs: the container is bionic, its stored backend is not Off, and
 * the game makes an upscaler call. A fourth decides which backend runs: the screen size. Every
 * FSR 4 path renders into a fixed 1920x1080 target, so a container of any other size is served by
 * SGSR 2 instead, and only Off leaves nothing running.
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
        assertFalse(enabledFor(false, NeuralscaleSettings.BACKEND_GPU_LITE, "DLSS", FULL_HD))
        assertFalse(enabledFor(false, NeuralscaleSettings.BACKEND_GPU_LITE, "", FULL_HD))
    }

    @Test
    fun aGameWithNoUpscalerCallNeverRuns() {
        assertFalse(
            enabledFor(true, NeuralscaleSettings.BACKEND_GPU_LITE, NeuralscaleSettings.GAME_APIS_NONE, FULL_HD),
        )
    }

    /**
     * No detection result is not the same as a negative one: a container that has never been
     * scanned keeps the feature on, which is what lets a first launch arm it before the scan runs.
     */
    @Test
    fun anUnscannedGameKeepsTheFeatureOn() {
        assertTrue(enabledFor(true, NeuralscaleSettings.BACKEND_GPU_LITE, "", FULL_HD))
    }

    @Test
    fun everyOfferedBackendRunsWhenTheGameCanUpscale() {
        val backends = listOf(
            NeuralscaleSettings.BACKEND_FSR3_GPU,
            NeuralscaleSettings.BACKEND_XESS3_GPU,
            NeuralscaleSettings.BACKEND_SGSR2_GPU,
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

    /** FSR 4 is the fixed-1920x1080 family; every other size is somebody else's job. */
    @Test
    fun fsr4BackendsNeedExactlyFullHd() {
        val fsr4 = listOf(
            NeuralscaleSettings.BACKEND_GPU_LITE,
            NeuralscaleSettings.BACKEND_GPU_FULL,
            NeuralscaleSettings.BACKEND_NPU_LITE,
            NeuralscaleSettings.BACKEND_NPU_FULL,
            NeuralscaleSettings.BACKEND_FSR4_0_NPU,
        )
        val others = listOf<String?>("1280x720", "2560x1440", "3840x2160", "1920x1200", null, "")
        fsr4.forEach { backend ->
            assertTrue("$backend at $FULL_HD", NeuralscaleSettings.backendFits(backend, FULL_HD))
            others.forEach { size ->
                assertFalse(
                    "$backend must not run at $size",
                    NeuralscaleSettings.backendFits(backend, size),
                )
            }
        }
    }

    @Test
    fun sizeAgnosticBackendsFitAnySize() {
        val agnostic = listOf(
            NeuralscaleSettings.BACKEND_FSR3_GPU,
            NeuralscaleSettings.BACKEND_SGSR2_GPU,
        )
        val sizes = listOf<String?>(FULL_HD, "1280x720", "2560x1440", "3840x2160", "1920x1200", "640x360", "")
        agnostic.forEach { backend ->
            sizes.forEach { size ->
                assertTrue("$backend must fit $size", NeuralscaleSettings.backendFits(backend, size))
            }
        }
    }

    /** A container the stored backend cannot serve falls to SGSR 2, not to nothing. */
    @Test
    fun aSizeFsr4CannotServeFallsToSgsr2() {
        assertEquals(
            NeuralscaleSettings.BACKEND_SGSR2_GPU,
            NeuralscaleSettings.serveBackendFor(NeuralscaleSettings.BACKEND_GPU_LITE, "1280x720"),
        )
        assertEquals(
            NeuralscaleSettings.BACKEND_SGSR2_GPU,
            NeuralscaleSettings.serveBackendFor(NeuralscaleSettings.BACKEND_NPU_LITE, "2560x1440"),
        )
        assertTrue(
            "a 720p container with FSR 4 stored still runs, on SGSR 2",
            enabledFor(true, NeuralscaleSettings.BACKEND_GPU_LITE, "DLSS", "1280x720"),
        )
    }

    @Test
    fun aSizeTheStoredBackendCanServeKeepsIt() {
        assertEquals(
            NeuralscaleSettings.BACKEND_GPU_LITE,
            NeuralscaleSettings.serveBackendFor(NeuralscaleSettings.BACKEND_GPU_LITE, FULL_HD),
        )
        assertEquals(
            NeuralscaleSettings.BACKEND_FSR3_GPU,
            NeuralscaleSettings.serveBackendFor(NeuralscaleSettings.BACKEND_FSR3_GPU, "1280x720"),
        )
        assertEquals(
            NeuralscaleSettings.BACKEND_OFF,
            NeuralscaleSettings.serveBackendFor(NeuralscaleSettings.BACKEND_OFF, "1280x720"),
        )
    }

    @Test
    fun theFixedOutputSizeRuns() {
        assertTrue(NeuralscaleSettings.resolutionOk(FULL_HD))
        assertTrue(NeuralscaleSettings.resolutionOk("1920X1080"))
        assertTrue(NeuralscaleSettings.resolutionOk(" 1920 x 1080 "))
    }

    @Test
    fun anUnreadableScreenSizeIsNotFullHd() {
        listOf(null, "", "default", "1920", "x1080", "0x0", "-1920x1080").forEach { size ->
            assertFalse("'$size' is not a screen size", NeuralscaleSettings.resolutionOk(size))
        }
    }

    private fun runs(backend: String, apis: String): Boolean =
        enabledFor(true, backend, apis, FULL_HD)

    private fun enabledFor(isBionic: Boolean, backend: String, apis: String, screenSize: String?): Boolean =
        NeuralscaleSettings.enabledFor(isBionic, backend, apis, screenSize)

    private companion object {
        const val FULL_HD = "1920x1080"
    }
}
