package app.gamenative.neuralscale

import com.winlator.container.Container
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Every option the UI can offer has to be one the settings layer accepts, and a value it does not
 * recognise has to land on the documented default rather than on nothing. That is the contract the
 * rows depend on: a UI entry whose id the settings layer silently rewrites is a control that does
 * not work, and the four power profiles are the ones most likely to drift because the layer has
 * accepted `burst` since its r2 while our UI only grew the option later.
 */
@RunWith(RobolectricTestRunner::class)
class NeuralscaleOptionsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val powerIds = listOf(
        NeuralscaleSettings.POWER_TURBO,
        NeuralscaleSettings.POWER_BALANCED,
        NeuralscaleSettings.POWER_LOW,
        NeuralscaleSettings.POWER_BURST,
    )

    @Test
    fun everyPowerTheUiOffersSurvivesTheSettingsLayer() {
        val c = container()
        powerIds.forEach { power ->
            c.putExtra(NeuralscaleSettings.EXTRA_POWER, power)
            assertEquals("power '$power' was rewritten", power, NeuralscaleSettings.power(c))
        }
    }

    @Test
    fun anUnknownPowerFallsBackToTheDefault() {
        val c = container().apply { putExtra(NeuralscaleSettings.EXTRA_POWER, "nonsense") }
        assertEquals(NeuralscaleSettings.POWER_DEFAULT, NeuralscaleSettings.power(c))
    }

    @Test
    fun everyPowerIdIsDistinct() {
        assertEquals("a duplicated power id makes one of the rows unreachable", powerIds.size, powerIds.toSet().size)
    }

    @Test
    fun burstIsItsOwnModeAndNotAnAliasOfAProfiledOne() {
        assertEquals("burst", NeuralscaleSettings.POWER_BURST)
        assertFalse(
            NeuralscaleSettings.POWER_BURST == NeuralscaleSettings.POWER_TURBO ||
                NeuralscaleSettings.POWER_BURST == NeuralscaleSettings.POWER_BALANCED ||
                NeuralscaleSettings.POWER_BURST == NeuralscaleSettings.POWER_LOW,
        )
    }

    @Test
    fun automaticIsNotTreatedAsAnNpuBackend() {
        assertFalse(
            "Automatic picks its own rung, so asking whether it is NPU has no answer and must not " +
                "gate the NPU-only rows",
            NeuralscaleSettings.isNpu(NeuralscaleSettings.BACKEND_AUTO),
        )
    }

    @Test
    fun everyBackendIdIsDistinct() {
        val ids = listOf(
            NeuralscaleSettings.BACKEND_OFF,
            NeuralscaleSettings.BACKEND_AUTO,
            NeuralscaleSettings.BACKEND_FSR3_GPU,
            NeuralscaleSettings.BACKEND_SGSR2_GPU,
            NeuralscaleSettings.BACKEND_GPU_LITE,
            NeuralscaleSettings.BACKEND_GPU_FULL,
            NeuralscaleSettings.BACKEND_NPU_LITE,
            NeuralscaleSettings.BACKEND_NPU_FULL,
        )
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.all { it.isNotBlank() })
    }

    @Test
    fun spoofHonoursTheFeatureFlag() {
        val c = container().apply { putExtra(NeuralscaleSettings.EXTRA_SPOOF, NeuralscaleSettings.SPOOF_DLSS) }
        if (NeuralscaleSettings.SPOOF_ENABLED) {
            assertEquals(NeuralscaleSettings.SPOOF_DLSS, NeuralscaleSettings.spoof(c))
        } else {
            assertEquals(
                "a stored spoof must not survive the feature being switched off",
                NeuralscaleSettings.SPOOF_DEFAULT,
                NeuralscaleSettings.spoof(c),
            )
        }
    }

    private fun container(): Container {
        val root = tmp.newFolder("container")
        return Container("TEST_1").apply { setRootDir(root) }
    }
}
