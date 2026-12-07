package app.gamenative.launch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnticheatGateTest {
    @Test
    fun `a switch that is off never asks`() {
        assertFalse(AnticheatGate.needsAnswer(switchOn = false, accepted = false))
        assertFalse(AnticheatGate.needsAnswer(switchOn = false, accepted = true))
    }

    @Test
    fun `a switch that is on asks once per game`() {
        assertTrue(AnticheatGate.needsAnswer(switchOn = true, accepted = false))
        assertFalse(AnticheatGate.needsAnswer(switchOn = true, accepted = true))
    }
}
