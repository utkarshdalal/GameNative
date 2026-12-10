package app.gamenative.launch

import app.gamenative.launch.BaseGameGate.State
import org.junit.Assert.assertEquals
import org.junit.Test

class BaseGameGateTest {

    @Test
    fun `an installed base never asks`() {
        assertEquals(State.READY, BaseGameGate.state(baseInstalled = true, inLibrary = false, hasBaseRow = true, isOffline = false))
        assertEquals(State.READY, BaseGameGate.state(baseInstalled = true, inLibrary = true, hasBaseRow = true, isOffline = true))
    }

    @Test
    fun `an owned base that is not installed offers the install`() {
        assertEquals(State.NOT_INSTALLED, BaseGameGate.state(baseInstalled = false, inLibrary = true, hasBaseRow = true, isOffline = false))
        assertEquals(State.NOT_INSTALLED, BaseGameGate.state(baseInstalled = false, inLibrary = true, hasBaseRow = false, isOffline = false))
    }

    @Test
    fun `a base outside the library is not owned`() {
        assertEquals(State.NOT_OWNED, BaseGameGate.state(baseInstalled = false, inLibrary = false, hasBaseRow = true, isOffline = false))
        assertEquals(State.NOT_OWNED, BaseGameGate.state(baseInstalled = false, inLibrary = false, hasBaseRow = false, isOffline = true))
    }

    @Test
    fun `offline a base with a row counts as owned`() {
        assertEquals(State.NOT_INSTALLED, BaseGameGate.state(baseInstalled = false, inLibrary = false, hasBaseRow = true, isOffline = true))
    }
}
