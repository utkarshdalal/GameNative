package app.gamenative.neuralscale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shape of the one line the NPU scripts print. Everything the app knows about the switch
 * comes from here, so the parsing has to survive the four outcomes and reject anything else —
 * a script that died half-way must not read as "ok".
 */
class NeuralScaleNpuTest {

    @Test
    fun anEnableLineCarriesTheStateAndTheDevice() {
        val out = NeuralScaleNpu.parse("NPU ok state=running dev=/dev/fastrpc-cdsp cdsprpcd=running")!!

        assertTrue(out.ok)
        assertFalse(out.skipped)
        assertEquals("running", out.field("state"))
        assertEquals("/dev/fastrpc-cdsp", out.field("dev"))
        assertEquals("running", out.field("cdsprpcd"))
    }

    @Test
    fun theDashesAnAbsentDeviceIsReportedWithAreNotParsedAsFields() {
        val out = NeuralScaleNpu.parse("NPU ok state=running dev=- cdsprpcd=running")!!

        assertTrue(out.ok)
        assertEquals("-", out.field("dev"))
        assertEquals("", out.field("insmod"))
    }

    @Test
    fun anUnsupportedDeviceIsASkipRatherThanAFailure() {
        val out = NeuralScaleNpu.parse("NPU skip reason=kernel-6.6.88-android15-8-g1234")!!

        assertTrue(out.skipped)
        assertFalse(out.ok)
        assertEquals("kernel-6.6.88-android15-8-g1234", out.field("reason"))
    }

    @Test
    fun aFailureKeepsTheFieldsItManagedToReport() {
        val out = NeuralScaleNpu.parse("NPU fail state=absent insmod=1")!!

        assertEquals("fail", out.kind)
        assertFalse(out.ok)
        assertEquals("absent", out.field("state"))
        assertEquals("1", out.field("insmod"))
    }

    @Test
    fun aDisableLineSaysOff() {
        val out = NeuralScaleNpu.parse("NPU off state=offline")!!

        assertTrue(out.off)
        assertEquals("offline", out.field("state"))
    }

    @Test
    fun anythingThatIsNotOneOfTheirLinesIsNotAnOutcome() {
        assertNull(NeuralScaleNpu.parse("insmod: failed to load: I/O error"))
        assertNull(NeuralScaleNpu.parse(""))
        assertNull(NeuralScaleNpu.parse("NPU"))
    }
}
