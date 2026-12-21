package app.gamenative.steamcontroller

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Regenerates the trackpad and trigger feel Steam Input gives (lizard mode off turns the firmware's own feel off).
 * Report shapes, all captured from Steam driving the controller:
 *   - slide DETENT   = 0x82 <side> 01 <gain>   (command 1 = TICK), side 0 = left pad, 1 = right pad
 *   - optional CLICK = 0x82 <side> 02 <gain>   (command 2; Steam never sends it, off by default)
 *   - PULSE          = 0x81 <side> 90 01 00 00 01 00, Steam's feel for pad clicks and trigger pulls; its sides are
 *     numbered the other way round (left = 1, right = 0)
 *   - RUMBLE         = 0x80, see [rumbleReport]
 * Reports are written by the transport (over BLE via TritonBle.writeOutputReport); this class only builds them.
 */
class TritonHaptics(private val writeOut: (ByteArray) -> Unit) {
    companion object {
        const val ID_OUT_HAPTIC_COMMAND = 0x82
        const val ID_OUT_RUMBLE = 0x80
        const val SIDE_LEFT_PAD = 0
        const val SIDE_RIGHT_PAD = 1
        const val CMD_TICK = 1
        const val CMD_CLICK = 2
        const val ID_OUT_PULSE = 0x81
        /** Steam's trigger pulse: `81 <side> 90 01 00 00 01 00` = one 400 µs pulse. Captured 2026-12-20 (bench/haptics). */
        private val TRIGGER_PULSE_TAIL = byteArrayOf(0x90.toByte(), 0x01, 0x00, 0x00, 0x01, 0x00)

        /** Steam's rumble header and resend period, captured from Steam's default game rumble 2026-12-20
         *  (bench/haptics/run_rumble.sh). SDL sends type 0 / intensity 0 and resends every 40 ms; Steam sends
         *  type 1 / intensity 0x0140 and resends every 50 ms (its own gaps reach 100 ms on real hardware). */
        const val RUMBLE_TYPE = 1
        const val RUMBLE_INTENSITY = 0x0140
        const val RUMBLE_RESEND_MS = 50L

        /**
         * Build the Triton rumble output report (id `0x80`, 10 bytes, `#pragma pack(1)` little-endian) that
         * drives the two rumble motors. Layout from SDL's `MsgHapticRumble`: `u8 type, u16 intensity`, then per-motor
         * `{ u16 speed; i8 gain }` for left (large / low-freq motor) and right (small / high-freq motor). Bytes as
         * Steam sends them: XInput low/high-freq magnitudes straight to the motor speeds, gain 0.
         */
        fun rumbleReport(lowFreq: Int, highFreq: Int): ByteArray = ByteArray(10).also {
            it[0] = ID_OUT_RUMBLE.toByte()
            it[1] = RUMBLE_TYPE.toByte()
            it[2] = (RUMBLE_INTENSITY and 0xFF).toByte(); it[3] = (RUMBLE_INTENSITY ushr 8).toByte()
            it[4] = (lowFreq and 0xFF).toByte(); it[5] = ((lowFreq ushr 8) and 0xFF).toByte()
            // [6] left gain = 0
            it[7] = (highFreq and 0xFF).toByte(); it[8] = ((highFreq ushr 8) and 0xFF).toByte()
            // [9] right gain = 0
        }
    }

    private fun command(side: Int, cmd: Int, gain: Int): ByteArray =
        byteArrayOf(ID_OUT_HAPTIC_COMMAND.toByte(), side.toByte(), cmd.toByte(), gain.toByte())

    fun click(side: Int, gain: Int) = writeOut(command(side, CMD_CLICK, gain))
    fun tick(side: Int, gain: Int) = writeOut(command(side, CMD_TICK, gain))

    /** Drive the rumble motors from an in-game XInput rumble state (0..0xFFFF per motor). One raw report. */
    fun rumble(lowFreq: Int, highFreq: Int) = writeOut(rumbleReport(lowFreq, highFreq))

    // Game rumble the way Steam forwards it: every game update goes out at once, and a loop resends the held value
    // every RUMBLE_RESEND_MS (the firmware stops the motors shortly after the last report). On a stop the loop sends
    // one more zero, then ends. Not thread-safe: call setRumble/rumbleTick from one thread.
    private var rumbleLow = 0
    private var rumbleHigh = 0
    private var rumbleLooping = false

    /** A game rumble update. Returns true when the resend loop starts: call [rumbleTick] every [RUMBLE_RESEND_MS]. */
    fun setRumble(lowFreq: Int, highFreq: Int): Boolean {
        rumbleLow = lowFreq; rumbleHigh = highFreq
        rumble(lowFreq, highFreq)
        if (rumbleLooping || (lowFreq == 0 && highFreq == 0)) return false
        rumbleLooping = true
        return true
    }

    /** One resend-loop step. Returns false once the loop has ended (after the trailing zero). */
    fun rumbleTick(): Boolean {
        if (!rumbleLooping) return false
        rumble(rumbleLow, rumbleHigh)
        if (rumbleLow == 0 && rumbleHigh == 0) rumbleLooping = false
        return rumbleLooping
    }

    /** Forget rumble state without writing anything (transport already gone). */
    fun resetRumble() { rumbleLow = 0; rumbleHigh = 0; rumbleLooping = false }

    /** Stop the motors on a live transport: one zero report if anything is running, then forget the state. */
    fun stopRumble() {
        if (rumbleLooping || rumbleLow != 0 || rumbleHigh != 0) rumble(0, 0)
        resetRumble()
    }

    /** 0x81 pulse, used by Steam for trigger and pad-click feel. Its sides are numbered the other way round from
     *  0x82: left = 1, right = 0 (pad clicks captured with the real controller 2026-12-21). */
    fun triggerPulse(side: Int) = writeOut(byteArrayOf(ID_OUT_PULSE.toByte(), side.toByte()) + TRIGGER_PULSE_TAIL)

    /** How a pad's slide ticks are spaced. Steam desktop: mouse = every [HapticSettings.detentStep] of travel at
     *  [HapticSettings.tickGain]; scroll wheel = every [HapticSettings.rotaryStepDeg] of rotation at [HapticSettings.rotaryGain]. */
    enum class TickStyle { DISTANCE, ROTARY }

    private val pads = arrayOf(PadState(), PadState())
    private class PadState {
        var touched = false; var lastX = 0; var lastY = 0; var accum = 0f
        var style = TickStyle.DISTANCE // accum is pad units or degrees by style, so a style change resets it
    }
    private val trigHeld = BooleanArray(2)
    private val trigArmed = booleanArrayOf(true, true)

    /**
     * Feed each decoded report here. Fires a click on a fresh pad-click and detent ticks as the thumb
     * slides (jitter-filtered). [prevButtons] is the previous report's button mask for edge detection;
     * [cfg] supplies the profile-driven feel parameters (gains, detent step, jitter floor, enables).
     */
    fun update(
        s: TritonState, prevButtons: Int, cfg: HapticSettings,
        leftStyle: TickStyle = TickStyle.DISTANCE, rightStyle: TickStyle = TickStyle.DISTANCE,
    ) {
        if (!cfg.enabled) return
        if (cfg.leftPadEnabled) {
            handlePad(SIDE_LEFT_PAD, pads[0], s, prevButtons,
                TritonProtocol.BTN_LPAD_TOUCH, TritonProtocol.BTN_LPAD_CLICK, s.leftPadX, s.leftPadY, cfg, leftStyle)
        }
        if (cfg.rightPadEnabled) {
            handlePad(SIDE_RIGHT_PAD, pads[1], s, prevButtons,
                TritonProtocol.BTN_RPAD_TOUCH, TritonProtocol.BTN_RPAD_CLICK, s.rightPadX, s.rightPadY, cfg, rightStyle)
        }
        if (cfg.triggerPulse) {
            handleTrigger(0, s.triggerLeft, s, prevButtons, TritonProtocol.BTN_LTRIG_CLICK, cfg)
            handleTrigger(1, s.triggerRight, s, prevButtons, TritonProtocol.BTN_RTRIG_CLICK, cfg)
        }
    }

    /** Keep the trigger state in step while game feedback is suppressed (menu capture), without pulsing, so the
     *  first pull after the menu closes still pulses. */
    fun syncTriggers(s: TritonState, cfg: HapticSettings) {
        for ((i, v) in intArrayOf(s.triggerLeft, s.triggerRight).withIndex()) {
            if (v < cfg.triggerOff) { trigHeld[i] = false; trigArmed[i] = true }
        }
    }

    /** Steam desktop trigger feel: pulse when travel rises past [HapticSettings.triggerOn], pulse again on release,
     *  which is travel below [HapticSettings.triggerOff] or the click bit letting go, whichever comes first. */
    private fun handleTrigger(i: Int, value: Int, s: TritonState, prev: Int, clickBit: Int, cfg: HapticSettings) {
        val clickFell = prev and clickBit != 0 && !s.has(clickBit)
        val side = if (i == 0) 1 else 0
        if (!trigHeld[i] && trigArmed[i] && value >= cfg.triggerOn) { trigHeld[i] = true; trigArmed[i] = false; triggerPulse(side) }
        else if (trigHeld[i] && (value < cfg.triggerOff || clickFell)) { trigHeld[i] = false; triggerPulse(side) }
        if (!trigHeld[i] && value < cfg.triggerOff) trigArmed[i] = true // re-arm only once travel is back below off
    }

    private fun handlePad(
        side: Int, st: PadState, s: TritonState, prev: Int,
        touchBit: Int, clickBit: Int, x: Int, y: Int, cfg: HapticSettings, style: TickStyle,
    ) {
        val rising = s.buttons and prev.inv()
        val falling = prev and s.buttons.inv()
        if (cfg.synthClick && rising and clickBit != 0) click(side, cfg.clickGain)  // not in Steam's desktop default
        // Steam's pad click feel: one 0x81 pulse on press AND on release, numbered like the triggers (right = 0).
        if (cfg.padClickPulse && (rising or falling) and clickBit != 0) triggerPulse(if (side == SIDE_RIGHT_PAD) 0 else 1)
        if (s.has(touchBit)) {
            if (st.touched && style != st.style) { st.accum = 0f; st.lastX = x; st.lastY = y } // action set / mode changed
            st.style = style
            if (!st.touched) {
                st.touched = true; st.lastX = x; st.lastY = y; st.accum = 0f
                if (cfg.touchTick) tick(side, cfg.touchGain)
            } else {
                val dx = (x - st.lastX).toFloat(); val dy = (y - st.lastY).toFloat()
                val lx = st.lastX; val ly = st.lastY
                st.lastX = x; st.lastY = y                       // track every report so slow drift never adds up
                if (abs(dx) + abs(dy) < cfg.moveNoise) return    // ignore stationary jitter
                when (style) {
                    TickStyle.DISTANCE -> {
                        if (cfg.detentStep <= 0) return
                        st.accum += hypot(dx, dy) // Euclidean: Steam's captured spacing is 2999-3001 units in any direction
                        while (st.accum >= cfg.detentStep) { tick(side, cfg.tickGain); st.accum -= cfg.detentStep }
                    }
                    TickStyle.ROTARY -> {
                        if (cfg.rotaryStepDeg <= 0f) return
                        // the angle is noise near the centre: both ends of the step must be out of it
                        if (hypot(x.toFloat(), y.toFloat()) < cfg.rotaryMinRadius ||
                            hypot(lx.toFloat(), ly.toFloat()) < cfg.rotaryMinRadius) return
                        var dA = Math.toDegrees((atan2(y.toFloat(), x.toFloat()) - atan2(ly.toFloat(), lx.toFloat())).toDouble()).toFloat()
                        if (dA > 180f) dA -= 360f else if (dA < -180f) dA += 360f
                        st.accum += abs(dA)
                        while (st.accum >= cfg.rotaryStepDeg) { tick(side, cfg.rotaryGain); st.accum -= cfg.rotaryStepDeg }
                    }
                }
            }
        } else {
            if (st.touched && cfg.touchTick) tick(side, cfg.touchGain)
            st.touched = false
        }
    }
}
