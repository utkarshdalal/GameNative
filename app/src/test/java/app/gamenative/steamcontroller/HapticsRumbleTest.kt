package app.gamenative.steamcontroller

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Byte layout of the Triton rumble output report (SDL MsgHapticRumble, id 0x80, packed LE), header as Steam sends it. */
class HapticsRumbleTest {
    @Test fun rumbleReport_packsMotorsLittleEndian() {
        val r = TritonHaptics.rumbleReport(0x1234, 0xABCD)
        assertEquals("10-byte report", 10, r.size)
        assertArrayEquals(
            byteArrayOf(
                0x80.toByte(),                 // id
                1,                             // type (Steam: 1)
                0x40, 0x01,                    // intensity 0x0140 (Steam's default), LE
                0x34, 0x12,                    // left.speed (low-freq motor), LE
                0,                             // left.gain
                0xCD.toByte(), 0xAB.toByte(),  // right.speed (high-freq motor), LE
                0,                             // right.gain
            ),
            r,
        )
    }

    @Test fun rumbleReport_zeroKeepsSteamHeader() {
        // Steam's stop report: 80 01 40 01 00 00 00 00 00 00 (capture rumble_200335)
        assertArrayEquals(byteArrayOf(0x80.toByte(), 1, 0x40, 1, 0, 0, 0, 0, 0, 0), TritonHaptics.rumbleReport(0, 0))
    }

    // ---- setRumble()/rumbleTick(): Steam's forwarding loop (capture rumble_200335) ----
    private fun motors(r: ByteArray) = ((r[4].toInt() and 0xFF) or ((r[5].toInt() and 0xFF) shl 8)) to
        ((r[7].toInt() and 0xFF) or ((r[8].toInt() and 0xFF) shl 8))

    @Test fun setRumble_sendsNowThenLoopResendsAndEndsWithOneExtraZero() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out += it }
        assertEquals("start of rumble starts the loop", true, h.setRumble(0x8000, 0x4000))
        assertEquals(1, out.size)
        assertEquals(true, h.rumbleTick()); assertEquals(true, h.rumbleTick())
        assertEquals(3, out.size)
        assertEquals(0x8000 to 0x4000, motors(out.last()))
        assertEquals("update while looping does not start a second loop", false, h.setRumble(0, 0))
        assertEquals(0 to 0, motors(out.last()))
        assertEquals("trailing zero, then the loop ends", false, h.rumbleTick())
        assertEquals(5, out.size)
        assertEquals(0 to 0, motors(out.last()))
        assertEquals(false, h.rumbleTick())
        assertEquals("nothing after the loop ends", 5, out.size)
    }

    @Test fun setRumble_zeroWhileIdleSendsOnceAndNoLoop() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out += it }
        assertEquals(false, h.setRumble(0, 0))
        assertEquals(false, h.rumbleTick())
        assertEquals(1, out.size)
    }

    @Test fun rumbleReport_fullScaleClampsToTwoBytes() {
        val r = TritonHaptics.rumbleReport(0xFFFF, 0xFFFF)
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xFF.toByte()), r.copyOfRange(4, 6))
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xFF.toByte()), r.copyOfRange(7, 9))
    }

    // ---- update()/handlePad(): the stateful click + slide-detent path (right pad) ----
    private val RTOUCH = TritonProtocol.BTN_RPAD_TOUCH
    private val RCLICK = TritonProtocol.BTN_RPAD_CLICK
    private fun rState(buttons: Int, x: Int = 0, y: Int = 0) =
        TritonState().apply { this.buttons = buttons; rightPadX = x; rightPadY = y }
    private fun List<ByteArray>.count(cmd: Int) =
        count { it.size >= 3 && (it[0].toInt() and 0xFF) == TritonHaptics.ID_OUT_HAPTIC_COMMAND && it[2].toInt() == cmd }

    @Test fun `default pad click pulses on press and release like Steam`() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out.add(it) }
        h.update(rState(RTOUCH or RCLICK, 100, 100), prevButtons = 0, HapticSettings())
        h.update(rState(RTOUCH, 100, 100), prevButtons = RTOUCH or RCLICK, HapticSettings())
        assertEquals(0, out.count(TritonHaptics.CMD_CLICK))
        assertEquals(0, out.count(TritonHaptics.CMD_TICK)) // no touch tick: Steam sends none for a touch
        val pulses = out.filter { (it[0].toInt() and 0xFF) == TritonHaptics.ID_OUT_PULSE }.map { it.toHex() }
        assertEquals(listOf("8100900100000100", "8100900100000100"), pulses) // right pad = side 0, as captured
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    @Test fun `synthClick on fires exactly one click`() {
        val out = mutableListOf<ByteArray>()
        TritonHaptics { out.add(it) }.update(rState(RTOUCH or RCLICK, 100, 100), prevButtons = 0, HapticSettings(synthClick = true))
        assertEquals(1, out.count(TritonHaptics.CMD_CLICK))
    }

    @Test fun `sliding past detentStep fires a detent tick`() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out.add(it) }
        val cfg = HapticSettings(touchTick = false)
        h.update(rState(RTOUCH, 0, 0), prevButtons = 0, cfg)                    // touch down (accum reset)
        h.update(rState(RTOUCH, cfg.detentStep, 0), prevButtons = RTOUCH, cfg)  // slide one detent's worth
        assertEquals(1, out.count(TritonHaptics.CMD_TICK))
    }

    @Test fun `jitter below moveNoise fires no tick`() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out.add(it) }
        val cfg = HapticSettings(touchTick = false)
        h.update(rState(RTOUCH, 0, 0), prevButtons = 0, cfg)
        // Feed enough sub-noise steps that their sum crosses detentStep — if the filter accumulated jitter
        // instead of rejecting it, this would fire a tick. Each per-report delta stays below moveNoise.
        val step = cfg.moveNoise - 1
        for (i in 1..(cfg.detentStep / step) + 1) h.update(rState(RTOUCH, i * step, 0), prevButtons = RTOUCH, cfg)
        assertEquals(0, out.count(TritonHaptics.CMD_TICK))
    }

    @Test fun `touch and lift send nothing by default, tick at 0 dB when touchTick is on`() {
        fun run(cfg: HapticSettings): List<String> {
            val out = mutableListOf<ByteArray>()
            val h = TritonHaptics { out.add(it) }
            h.update(rState(RTOUCH, 5000, 0), prevButtons = 0, cfg)
            h.update(rState(0, 0, 0), prevButtons = RTOUCH, cfg)
            return out.map { b -> b.joinToString("") { "%02x".format(it) } }
        }
        assertEquals(emptyList<String>(), run(HapticSettings()))
        assertEquals(listOf("82010100", "82010100"), run(HapticSettings(touchTick = true)))
    }

    @Test fun `trigger pulses at 40 percent and on release, re-arming only below 25 percent`() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out.add(it) }
        val cfg = HapticSettings(leftPadEnabled = false, rightPadEnabled = false)
        fun lt(v: Int, click: Boolean, prevClick: Boolean) = h.update(TritonState().apply {
            triggerLeft = v; buttons = if (click) TritonProtocol.BTN_LTRIG_CLICK else 0
        }, if (prevClick) TritonProtocol.BTN_LTRIG_CLICK else 0, cfg)
        lt(12287, false, false); assertEquals(0, out.size)      // 37.5%: nothing
        lt(13106, false, false); assertEquals(1, out.size)      // 40%: press pulse
        lt(32767, true, false); assertEquals(1, out.size)
        lt(31000, false, true); assertEquals(2, out.size)       // click bit lets go: release pulse
        lt(30000, false, false); assertEquals(2, out.size)      // still deep: no re-press
        lt(7000, false, false); lt(14000, false, false); assertEquals(3, out.size) // re-armed below 25%, press again
        assertEquals("8101900100000100", out[0].toHex())
    }

    @Test fun `trigger state follows the trigger while a menu suppresses feedback`() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out.add(it) }
        val cfg = HapticSettings(leftPadEnabled = false, rightPadEnabled = false)
        h.update(TritonState().apply { triggerLeft = 20000 }, 0, cfg)          // pull in game: press pulse
        h.syncTriggers(TritonState().apply { triggerLeft = 0 }, cfg)           // released while the menu is up
        h.update(TritonState().apply { triggerLeft = 20000 }, 0, cfg)          // pull again after the menu: pulses
        assertEquals(2, out.size)
    }

    @Test fun `stopRumble sends one zero only when something is running`() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out += it }
        h.stopRumble(); assertEquals(0, out.size)
        h.setRumble(0x8000, 0); h.stopRumble()
        assertEquals(0 to 0, motors(out.last())); assertEquals(2, out.size)
        assertEquals(false, h.rumbleTick())
    }

    @Test fun `zero tick spacing never loops`() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out.add(it) }
        for (cfg in listOf(HapticSettings(detentStep = 0), HapticSettings(rotaryStepDeg = 0f))) {
            val style = if (cfg.detentStep == 0) TritonHaptics.TickStyle.DISTANCE else TritonHaptics.TickStyle.ROTARY
            h.update(rState(RTOUCH, 10000, 0), 0, cfg, rightStyle = style)
            h.update(rState(RTOUCH, 0, 10000), RTOUCH, cfg, rightStyle = style)
            h.update(rState(0), RTOUCH, cfg, rightStyle = style)
        }
        assertEquals(0, out.count(TritonHaptics.CMD_TICK))
    }

    @Test fun `scroll wheel ticks skip a pass through the centre`() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out.add(it) }
        val r = TritonHaptics.TickStyle.ROTARY
        h.update(rState(RTOUCH, 10000, 0), 0, HapticSettings(), rightStyle = r)
        h.update(rState(RTOUCH, 0, 0), RTOUCH, HapticSettings(), rightStyle = r)
        h.update(rState(RTOUCH, -10000, 0), RTOUCH, HapticSettings(), rightStyle = r)
        assertEquals(0, out.count(TritonHaptics.CMD_TICK))
    }

    @Test fun `switching tick style mid-touch drops the other style's travel`() {
        val out = mutableListOf<ByteArray>()
        val h = TritonHaptics { out.add(it) }
        h.update(rState(RTOUCH, 10000, 0), 0, HapticSettings())
        h.update(rState(RTOUCH, 12980, 0), RTOUCH, HapticSettings())               // 2980 units, no tick yet
        h.update(rState(RTOUCH, 13020, 0), RTOUCH, HapticSettings(), rightStyle = TritonHaptics.TickStyle.ROTARY)
        assertEquals(0, out.count(TritonHaptics.CMD_TICK))
    }
}
