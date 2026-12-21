package app.gamenative.steamcontroller

import org.junit.Assert.assertEquals
import org.junit.Test

/** Steam's pad click rule, measured 2026-12-21 (bench/haptics/raw/padclick_real): press >= 2048, release < 1390. */
class PadClickTest {
    private val R = TritonProtocol.BTN_RPAD_CLICK
    private val L = TritonProtocol.BTN_LPAD_CLICK

    private fun run(pressures: List<Int>, hwBit: Boolean = false): List<Boolean> {
        val pc = PadClick()
        return pressures.map { p ->
            val s = TritonState().apply { rightPadPressure = p; buttons = if (hwBit) R else 0 }
            pc.apply(s); s.has(R)
        }
    }

    @Test fun clicksAtPressAndReleasesWithHysteresis() {
        // real press from step 2: 1775 1854 1894 1993 2052 | ... 1539 1321
        assertEquals(listOf(false, false, false, true, true, true, false),
            run(listOf(1775, 1993, 2034, 2049, 3000, 1396, 1381)))
    }

    @Test fun thresholdBoundaries() { // press is >= 2048, hold is >= 1390
        assertEquals(listOf(false, true, true, true, false, true), run(listOf(2047, 2048, 2047, 1390, 1389, 2048)))
    }

    @Test fun rePressWithoutLiftingClicksAgain() {
        assertEquals(listOf(false, true, true, false, false, true),
            run(listOf(1000, 2100, 1500, 1300, 1800, 2200)))
    }

    @Test fun hardwareClickBitIsIgnored() {
        assertEquals(listOf(false, false), run(listOf(0, 1500), hwBit = true))
    }

    @Test fun padsAreIndependent() {
        val pc = PadClick()
        val s = TritonState().apply { leftPadPressure = 2500; rightPadPressure = 100 }
        pc.apply(s)
        assertEquals(L, s.buttons and (L or R))
    }
}
