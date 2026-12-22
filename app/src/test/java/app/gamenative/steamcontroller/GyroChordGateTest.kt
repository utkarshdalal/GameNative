package app.gamenative.steamcontroller

import app.gamenative.utils.SteamControllerProfileImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Steam "Choose Gyro Button(s)" + "Any vs All": the gyro gate as an arbitrary button chord ([GyroGate.CHORD]). */
class GyroChordGateTest {

    private val L4 = TritonProtocol.BTN_L4
    private val R4 = TritonProtocol.BTN_R4

    private fun chordMouse(mask: Int, all: Boolean, activation: GyroActivation = GyroActivation.ENABLE) =
        GyroMode.Mouse(sensitivity = 5f, gate = GyroGate.CHORD, gateChord = mask, gateAll = all, activation = activation)

    /** Feeds one rotating frame per button state; returns which frames aimed. */
    private fun aims(mode: GyroMode, vararg frames: Int): List<Boolean> {
        val sink = RecordingSink()
        val interp = ProfileInterpreter(sink, ScProfile(gyro = mode), haptics = null)
        return frames.map { b ->
            val before = sink.mouseMoves
            interp.apply(TritonState().apply { gyroZ = 500; buttons = b })
            sink.mouseMoves > before
        }
    }

    @Test
    fun `chord held any vs all, empty chord is always on`() {
        assertTrue(gyroChordHeld(L4, L4 or R4, all = false))
        assertFalse(gyroChordHeld(L4, L4 or R4, all = true))
        assertTrue(gyroChordHeld(L4 or R4 or TritonProtocol.BTN_A, L4 or R4, all = true))
        assertFalse(gyroChordHeld(TritonProtocol.BTN_A, L4 or R4, all = false))
        assertTrue(gyroChordHeld(0, 0, all = true))
    }

    @Test
    fun `all-chord aims only with every button held`() {
        assertEquals(listOf(false, false, false, true), aims(chordMouse(L4 or R4, all = true), 0, L4, R4, L4 or R4))
    }

    @Test
    fun `any-chord aims with either button`() {
        assertEquals(listOf(false, true, true, true), aims(chordMouse(L4 or R4, all = false), 0, L4, R4, L4 or R4))
    }

    @Test
    fun `chord suppress and toggle`() {
        assertEquals(listOf(true, true, false), aims(chordMouse(L4 or R4, true, GyroActivation.SUPPRESS), 0, L4, L4 or R4))
        // Toggle flips once per chord completion: partial chord does nothing, holding doesn't re-flip.
        assertEquals(
            listOf(false, false, true, true, true, false),
            aims(chordMouse(L4 or R4, true, GyroActivation.TOGGLE), 0, L4, L4 or R4, L4 or R4, 0, L4 or R4),
        )
    }

    @Test
    fun `empty chord is always on, whatever the activation`() {
        for (a in GyroActivation.entries) assertEquals(listOf(true, true), aims(chordMouse(0, true, a), 0, L4))
    }

    @Test
    fun `chord on gyro joystick`() {
        val sink = RecordingSink()
        val joy = GyroMode.Joystick(Stick.RIGHT, sensitivity = 0.001f, gate = GyroGate.CHORD, gateChord = L4 or R4, gateAll = true)
        val interp = ProfileInterpreter(sink, ScProfile(gyro = joy), haptics = null)
        interp.apply(TritonState().apply { gyroZ = 500; buttons = L4 })
        assertEquals(0f, sink.minThumbRX, 0f)
        interp.apply(TritonState().apply { gyroZ = 500; buttons = L4 or R4 })
        assertTrue("deflects with the full chord", sink.minThumbRX < 0f)
    }

    @Test
    fun `a chord that matches a preset collapses to it`() {
        assertEquals(GyroGate.R4, GyroGate.of(R4, all = true)) // one button: any == all
        assertEquals(GyroGate.EITHER_GRIP, GyroGate.of(TritonProtocol.BTN_LGRIP or TritonProtocol.BTN_RGRIP, all = false))
        assertEquals(GyroGate.CHORD, GyroGate.of(TritonProtocol.BTN_LGRIP or TritonProtocol.BTN_RGRIP, all = true))
        assertEquals(GyroGate.ALL_TOUCH, GyroGate.of(GyroGate.ANY_TOUCH.mask, all = true))
    }

    // ---- importer: Steam's gyro_ratchet_button_mask (Deck 64-bit button word) + requireany_or_all ----

    private fun importGyro(settings: String): GyroMode {
        val vdf = """
            "controller_mappings" { "version" "3" "controller_type" "controller_triton"
              "group" { "id" "0" "mode" "gyro_to_mouse" "inputs" {} "settings" { $settings } }
              "preset" { "id" "0" "name" "Default" "group_source_bindings" { "0" "gyro active" } } }
        """.trimIndent()
        return SteamControllerProfileImporter.importConfig(vdf).defaultProfile().gyro
    }

    private fun mask(vararg steamBits: Int) = steamBits.fold(0L) { m, b -> m or (1L shl b) }

    @Test
    fun `steam bit table matches the Steam probe`() {
        val m = SteamControllerProfileImporter.steamGateMask(mask(19, 20, 46, 47))
        assertEquals(GyroGate.ANY_TOUCH.mask, m) // captured 4-touch mask
        assertEquals(TritonProtocol.BTN_LGRIP, SteamControllerProfileImporter.steamGateMask(1L shl 44)) // captured grip
        assertEquals(L4 or R4, SteamControllerProfileImporter.steamGateMask(mask(41, 42)))
        assertEquals(0, SteamControllerProfileImporter.steamGateMask(mask(24, 25, 30, 31))) // unnamed bits
        // probed vs Steam 2026-12-21: 12 = report bit MENU (0x4000, physically View), 14 = VIEW (0x40, physically
        // Menu); 13 dropped
        assertEquals(TritonProtocol.BTN_MENU, SteamControllerProfileImporter.steamGateMask(1L shl 12))
        assertEquals(TritonProtocol.BTN_VIEW, SteamControllerProfileImporter.steamGateMask(1L shl 14))
        assertEquals(0, SteamControllerProfileImporter.steamGateMask(1L shl 13))
        assertEquals(TritonProtocol.BTN_RSTICK_TOUCH, SteamControllerProfileImporter.steamGateMask(1L shl 47))
    }

    @Test
    fun `importer reads chord and any-or-all`() {
        val all = importGyro(""" "gyro_ratchet_button_mask" "${mask(41, 42)}" "gyro_ratchet_button_requireany_or_all" "1" """) as GyroMode.Mouse
        assertEquals(GyroGate.CHORD, all.gate)
        assertEquals(L4 or R4, all.gateChord)
        assertTrue(all.gateAll)
        val any = importGyro(""" "gyro_ratchet_button_mask" "${mask(41, 42)}" """) as GyroMode.Mouse
        assertEquals(GyroGate.CHORD, any.gate)
        assertFalse(any.gateAll)
        assertEquals(GyroGate.ALL_TOUCH, (importGyro(""" "gyro_ratchet_button_mask" "${mask(19, 20, 46, 47)}" "gyro_ratchet_button_requireany_or_all" "1" """) as GyroMode.Mouse).gate)
        assertEquals(GyroGate.LEFT_GRIP, (importGyro(""" "gyro_ratchet_button_mask" "${mask(44)}" """) as GyroMode.Mouse).gate)
        // The Deck config's lone bit 20 (Deck right touchpad touch).
        assertEquals(GyroGate.RIGHT_PAD_TOUCH, (importGyro(""" "gyro_ratchet_button_mask" "1048576" """) as GyroMode.Mouse).gate)
        // Nothing we can map -> the old grip default, not an empty always-on chord.
        assertEquals(GyroGate.EITHER_GRIP, (importGyro(""" "gyro_ratchet_button_mask" "${mask(24)}" """) as GyroMode.Mouse).gate)
    }

    @Test
    fun `editor round-trips a chord`() {
        val runtime = chordMouse(L4 or TritonProtocol.BTN_A, all = true)
        val edit = EditGyro.from(runtime)
        assertEquals("CHORD", edit.gate)
        assertEquals(runtime.gateChord, edit.gateChord)
        val back = edit.toRuntime() as GyroMode.Mouse
        assertEquals(GyroGate.CHORD, back.gate)
        assertEquals(L4 or TritonProtocol.BTN_A, back.gateChord)
        assertTrue(back.gateAll)
    }

    @Test
    fun `a gyro gate on quick access aims instead of opening the keyboard`() {
        val qam = TritonProtocol.BTN_QAM
        assertEquals(listOf(false, true, true, false), aims(chordMouse(qam, all = false), 0, qam, qam, 0))
        // The default profile binds the button to the keyboard explicitly; the gate still wins.
        val sink = RecordingSink()
        val interp = ProfileInterpreter(sink, ScProfile(buttons = ScProfile.default().buttons, gyro = chordMouse(qam, all = false)), haptics = null)
        interp.apply(TritonState().apply { gyroZ = 500; buttons = qam })
        assertEquals(1, sink.mouseMoves)
        // Without that gate the unbound button still opens the keyboard, which takes over the controller.
        assertEquals(listOf(true, false), aims(GyroMode.Mouse(sensitivity = 5f, gate = GyroGate.ALWAYS), 0, qam))
    }
}
