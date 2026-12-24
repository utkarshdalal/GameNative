package app.gamenative.steamcontroller

import app.gamenative.utils.SteamControllerProfileImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Steam's 7 "3DOF to 2D Conversion Style" options (`gyro_to_2d_conversion_style`, [GyroSpace]). Axes: raw X = pitch,
 * raw Z = yaw, raw Y = -roll (SDL's Triton mapping). Accelerometer 1 g = 16384 raw and reads "up" at rest.
 */
class GyroConversionTest {

    private fun mouse(space: GyroSpace, rollScale: Float = 1f, sampleAngle: Float = 0f) =
        GyroMode.Mouse(sensitivity = 0.01f, gate = GyroGate.ALWAYS, space = space, rollScale = rollScale, sampleAngle = sampleAngle)

    /** Controller lying flat (accel reads +1 g along SDL up = raw Z). */
    private fun flat(st: TritonState = TritonState()) = st.apply { accelZ = 16384 }

    /** One frame of output for a fresh interpreter. Returns (dx, dy). */
    private fun once(mode: GyroMode.Mouse, st: TritonState): Pair<Long, Long> {
        val sink = RecordingSink()
        ProfileInterpreter(sink, ScProfile(gyro = mode), haptics = null).apply(st)
        return sink.mouseDx to sink.mouseDy
    }

    // Gravity-based styles go through a float gravity estimate, so those tests use x.5 pixel results: truncation
    // can't flip the integer either way.
    /** Hold the controller still in an orientation (accel only) until the gravity estimate settles, then return
     *  the output of one moving frame. */
    private fun settledThen(mode: GyroMode.Mouse, ax: Int, ay: Int, az: Int, move: TritonState): Pair<Long, Long> {
        val sink = RecordingSink()
        val interp = ProfileInterpreter(sink, ScProfile(gyro = mode), haptics = null)
        repeat(400) { interp.apply(TritonState().apply { accelX = ax; accelY = ay; accelZ = az }) }
        sink.mouseDx = 0; sink.mouseDy = 0
        interp.apply(move.apply { accelX = ax; accelY = ay; accelZ = az })
        return sink.mouseDx to sink.mouseDy
    }

    @Test
    fun `vdf value is the Steam choice index`() {
        assertEquals(GyroSpace.YAW, GyroSpace.fromVdf(0))
        assertEquals(GyroSpace.ROLL, GyroSpace.fromVdf(1))
        assertEquals(GyroSpace.YAW_ROLL, GyroSpace.fromVdf(2))
        assertEquals(GyroSpace.LOCAL, GyroSpace.fromVdf(3))
        assertEquals(GyroSpace.PLAYER, GyroSpace.fromVdf(4))
        assertEquals(GyroSpace.WORLD, GyroSpace.fromVdf(5))
        assertEquals(GyroSpace.LASER, GyroSpace.fromVdf(6))
        assertEquals("absent / out of range = Yaw", GyroSpace.YAW, GyroSpace.fromVdf(null))
        assertEquals(GyroSpace.YAW, GyroSpace.fromVdf(9))
    }

    @Test
    fun `yaw is the old behavior and ignores roll`() {
        assertEquals(-10L to -5L, once(mouse(GyroSpace.YAW), TritonState().apply { gyroZ = 1000; gyroX = 500 }))
        assertEquals(0L to 0L, once(mouse(GyroSpace.YAW), TritonState().apply { gyroY = 1000 }))
    }

    @Test
    fun `roll leans for horizontal and ignores yaw`() {
        // raw Y +1000 = roll -1000 = leaning right -> cursor right (+dx). Pitch still vertical.
        assertEquals(10L to -5L, once(mouse(GyroSpace.ROLL), TritonState().apply { gyroY = 1000; gyroX = 500 }))
        assertEquals(0L to 0L, once(mouse(GyroSpace.ROLL), TritonState().apply { gyroZ = 1000 }))
    }

    @Test
    fun `yaw plus roll adds both scaled by roll contribution`() {
        // Turn left (raw Z +) and lean left (raw Y -) agree: both push left.
        val both = TritonState().apply { gyroZ = 1000; gyroY = -1000 }
        assertEquals(-20L, once(mouse(GyroSpace.YAW_ROLL), both).first)
        assertEquals(-15L, once(mouse(GyroSpace.YAW_ROLL, rollScale = 0.5f), both).first)
        assertEquals("0% roll = plain yaw", -10L, once(mouse(GyroSpace.YAW_ROLL, rollScale = 0f), both).first)
        assertEquals("negative inverts roll", 0L, once(mouse(GyroSpace.YAW_ROLL, rollScale = -1f), both).first)
    }

    @Test
    fun `local space primary axis offset swings yaw towards roll`() {
        val yawOnly = TritonState().apply { gyroZ = 1000 }
        val rollOnly = TritonState().apply { gyroY = -1000 } // lean left
        // 0° offset, no complementary axis = Yaw.
        assertEquals(-10L, once(mouse(GyroSpace.LOCAL, rollScale = 0f, sampleAngle = 0f), yawOnly).first)
        assertEquals(0L, once(mouse(GyroSpace.LOCAL, rollScale = 0f, sampleAngle = 0f), rollOnly).first)
        // 90° offset: the primary axis is now roll.
        assertEquals(0L, once(mouse(GyroSpace.LOCAL, rollScale = 0f, sampleAngle = 90f), yawOnly).first)
        assertEquals(-10L, once(mouse(GyroSpace.LOCAL, rollScale = 0f, sampleAngle = 90f), rollOnly).first)
        // 0° with full complementary contribution = Yaw + Roll.
        assertEquals(-20L, once(mouse(GyroSpace.LOCAL, rollScale = 1f), TritonState().apply { gyroZ = 1000; gyroY = -1000 }).first)
    }

    @Test
    fun `player space flat is yaw, upright turns on roll`() {
        // Flat: gravity on the yaw axis, so Player Space reads plain yaw.
        assertEquals(-10L, settledThen(mouse(GyroSpace.PLAYER), 0, 0, 16384, TritonState().apply { gyroZ = 1050 }).first)
        // Stood up facing the player (accel "up" along SDL +Z = raw -Y): turning the body is now a roll rotation.
        val uprightRoll = settledThen(mouse(GyroSpace.PLAYER), 0, -16384, 0, TritonState().apply { gyroY = -1050 })
        assertEquals("roll around gravity aims horizontally", -10L, uprightRoll.first)
        val uprightYaw = settledThen(mouse(GyroSpace.PLAYER), 0, -16384, 0, TritonState().apply { gyroZ = 1050 })
        assertEquals("local yaw is no longer around gravity", 0L, uprightYaw.first)
        // Vertical stays local pitch in Player Space.
        assertEquals(-5L, settledThen(mouse(GyroSpace.PLAYER), 0, -16384, 0, TritonState().apply { gyroX = 550 }).second)
    }

    @Test
    fun `world space drops vertical when the controller is on its side`() {
        val pitch = TritonState().apply { gyroX = 1050 }
        assertEquals("flat: pitch aims vertically", -10L, settledThen(mouse(GyroSpace.WORLD), 0, 0, 16384, pitch).second)
        // On its side (gravity along the pitch axis): no vertical output, and pitching now turns around gravity.
        val side = settledThen(mouse(GyroSpace.WORLD), 16384, 0, 0, TritonState().apply { gyroX = 1050 })
        assertEquals(0L, side.second)
        assertEquals(-10L, side.first)
    }

    @Test
    fun `laser pointer travels further the further it points from center`() {
        val sink = RecordingSink()
        val interp = ProfileInterpreter(sink, ScProfile(gyro = mouse(GyroSpace.LASER).copy(gate = GyroGate.RIGHT_GRIP)), haptics = null)
        repeat(400) { interp.apply(flat()) }
        val dxs = ArrayList<Long>()
        repeat(8) {
            val before = sink.mouseDx
            interp.apply(flat(TritonState().apply { gyroZ = 8000; buttons = TritonProtocol.BTN_RGRIP }))
            dxs.add(sink.mouseDx - before)
        }
        assertTrue("first step ≈ World Space (${dxs.first()})", abs(dxs.first() + 80L) <= 2L)
        assertTrue("later steps are bigger (${dxs.first()} → ${dxs.last()})", abs(dxs.last()) > abs(dxs.first()) + 10)
        // Releasing the gyro button recenters the laser: the next step is back to the center speed.
        interp.apply(flat())
        val before = sink.mouseDx
        interp.apply(flat(TritonState().apply { gyroZ = 8000; buttons = TritonProtocol.BTN_RGRIP }))
        assertTrue(abs((sink.mouseDx - before) + 80L) <= 2L)
    }

    @Test
    fun `joystick camera uses the conversion style too`() {
        val sink = RecordingSink()
        val mode = GyroMode.Joystick(Stick.RIGHT, sensitivity = 0.001f, gate = GyroGate.ALWAYS, space = GyroSpace.ROLL)
        ProfileInterpreter(sink, ScProfile(gyro = mode), haptics = null).apply(TritonState().apply { gyroY = -500; gyroZ = 4000 })
        assertEquals("lean left -> stick left, yaw ignored", -0.5f, sink.minThumbRX, 1e-4f)
    }

    @Test
    fun `imu timestamp gives dt and falls back without one`() {
        val t = GyroSpaceTracker()
        assertEquals(GyroSpaceTracker.DEFAULT_DT, t.dt(TritonState().apply { imuTimestamp = 1_000_000 }), 1e-6f)
        assertEquals(0.004f, t.dt(TritonState().apply { imuTimestamp = 1_004_000 }), 1e-6f)
        // u32 wrap.
        val w = GyroSpaceTracker()
        w.dt(TritonState().apply { imuTimestamp = -1000 }) // 0xFFFFFC18
        assertEquals(0.002f, w.dt(TritonState().apply { imuTimestamp = 1000 }), 1e-6f)
        assertEquals("no timestamp", GyroSpaceTracker.DEFAULT_DT, GyroSpaceTracker().dt(TritonState()), 1e-6f)
    }

    @Test
    fun `importer reads conversion style, roll scale and axis offset`() {
        fun gyro(settings: String, mode: String = "gyro_to_mouse"): GyroMode {
            val vdf = """
                "controller_mappings" { "version" "3" "controller_type" "controller_triton"
                "group" { "id" "0" "mode" "$mode" "inputs" {} "settings" { $settings } }
                "preset" { "id" "0" "name" "Default" "group_source_bindings" { "0" "gyro active" } } }
            """.trimIndent()
            return SteamControllerProfileImporter.importConfig(vdf).defaultProfile().gyro
        }
        val m = gyro("\"gyro_to_2d_conversion_style\" \"3\" \"gyro_roll_scale\" \"-40\" \"gyro_mouse_sample_angle_offset\" \"30\"") as GyroMode.Mouse
        assertEquals(GyroSpace.LOCAL, m.space)
        assertEquals(-0.4f, m.rollScale, 1e-4f)
        assertEquals(30f, m.sampleAngle, 1e-4f)
        val d = gyro("\"gyro_to_2d_conversion_style\" \"1\"", "gyro_to_joystick_deflection") as GyroMode.Joystick
        assertEquals("the real deflection export uses Roll", GyroSpace.ROLL, d.space)
        val plain = gyro("\"sensitivity\" \"100\"") as GyroMode.Mouse
        assertEquals(GyroSpace.YAW, plain.space)
        assertEquals(1f, plain.rollScale, 1e-4f)
    }

    @Test
    fun `editor round-trips the conversion fields`() {
        val m = mouse(GyroSpace.LOCAL, rollScale = -0.4f, sampleAngle = 30f)
        val back = EditGyro.from(m).toRuntime() as GyroMode.Mouse
        assertEquals(GyroSpace.LOCAL, back.space)
        assertEquals(-0.4f, back.rollScale, 1e-4f)
        assertEquals(30f, back.sampleAngle, 1e-4f)
        val j = GyroMode.Joystick(Stick.RIGHT, sensitivity = EditGyro.DEFAULT_GYRO_JOY_SENS, space = GyroSpace.PLAYER)
        assertEquals(GyroSpace.PLAYER, (EditGyro.from(j).toRuntime() as GyroMode.Joystick).space)
    }

    @Test
    fun `dots per 360 turns degrees into pixels with sub-pixel carry`() {
        // 6500 dots, 1x degree sensitivity: a 360 degree yaw must produce 6500 px no matter how it's sliced.
        val sink = RecordingSink()
        val mode = GyroMode.Mouse(sensitivity = 0f, gate = GyroGate.ALWAYS, dotsPer360 = 6500f, degreeSens = 1f)
        val interp = ProfileInterpreter(sink, ScProfile(gyro = mode), haptics = null)
        // Turn right at ~90 deg/s (raw 1475) for 4 s in 4 ms IMU steps. Every step is ~6.5 px, so without the
        // sub-pixel carry this would lose ~0.5 px per step (~500 px total). The first sample has no previous
        // timestamp and uses the fallback dt.
        var ts = 4000
        repeat(1000) {
            interp.apply(TritonState().apply { gyroZ = -1475; imuTimestamp = ts })
            ts += 4000
        }
        val degrees = 1475 * GyroSpaceTracker.RAW_TO_DPS * (999 * 0.004f + GyroSpaceTracker.DEFAULT_DT)
        assertEquals(degrees * 6500.0 / 360.0, sink.mouseDx.toDouble(), 1.0)
        // Degree sensitivity scales it linearly.
        val sink2 = RecordingSink()
        val i2 = ProfileInterpreter(sink2, ScProfile(gyro = mode.copy(degreeSens = 2f)), haptics = null)
        ts = 4000
        repeat(1000) { i2.apply(TritonState().apply { gyroZ = -1475; imuTimestamp = ts }); ts += 4000 }
        assertEquals(2.0 * sink.mouseDx, sink2.mouseDx.toDouble(), 2.0)
    }

    @Test
    fun `importer uses Steam's angle calibration for gyro mouse`() {
        val vdf = """
            "controller_mappings" { "version" "3" "controller_type" "controller_triton"
            "group" { "id" "0" "mode" "gyro_to_mouse" "inputs" {} "settings" { "flickstick_rotation_sensitivity" "6634"
              "gyro_natural_sensitivity" "248" "gyro_speed_deadzone" "100" "gyro_precision_speed" "1500" } }
            "preset" { "id" "0" "name" "Default" "group_source_bindings" { "0" "gyro active" } } }
        """.trimIndent()
        val m = SteamControllerProfileImporter.importConfig(vdf).defaultProfile().gyro as GyroMode.Mouse
        assertEquals(6634f, m.dotsPer360, 1e-3f)
        assertEquals(2.48f, m.degreeSens, 1e-4f)
        // 1 deg/s and 15 deg/s in raw units (2000 deg/s full scale).
        assertEquals(16.384f, m.speedDeadzone, 1e-2f)
        assertEquals(245.76f, m.precisionSpeed, 1e-2f)
        // Absent = Steam's defaults (6500 dots, 2.5x).
        val bare = vdf.replace(Regex("\"settings\" \\{[^}]*\\}"), "")
        val d = SteamControllerProfileImporter.importConfig(bare).defaultProfile().gyro as GyroMode.Mouse
        assertEquals(6500f, d.dotsPer360, 1e-3f)
        assertEquals(2.5f, d.degreeSens, 1e-4f)
        // The editor keeps the calibration.
        val back = EditGyro.from(m).toRuntime() as GyroMode.Mouse
        assertEquals(6634f, back.dotsPer360, 1e-3f)
        assertEquals(2.48f, back.degreeSens, 1e-4f)
    }

    @Test
    fun `gravity starts from the first accelerometer sample, even upside down`() {
        val t = GyroSpaceTracker()
        val upsideDown = TritonState().apply { accelZ = -16384 } // flat but inverted
        repeat(3) { t.update(upsideDown, 0.004f) }
        assertEquals(1f, t.gravity()[1], 0.01f)
    }

    @Test
    fun `ble decode carries the imu timestamp, high bit included`() {
        val buf = ByteArray(45)
        val ts = 0xF0000001L
        for (i in 0..3) buf[29 + i] = ((ts shr (8 * i)) and 0xFF).toByte()
        val s = TritonProtocol.decodeBleState(buf, buf.size)!!
        assertEquals(ts, s.imuTimestamp.toLong() and 0xFFFFFFFFL)
    }

    @Test
    fun `laser deadzone measures world rotation, so an upright turn still aims`() {
        val mode = mouse(GyroSpace.LASER).copy(speedDeadzone = 100f)
        // Upright, turning the body is raw Y only.
        val turn = settledThen(mode, 0, -16384, 0, TritonState().apply { gyroY = -1050 })
        assertTrue("aims (${turn.first})", abs(turn.first + 10L) <= 1L)
        assertEquals("below the deadzone", 0L, settledThen(mode.copy(sensitivity = 1f), 0, -16384, 0, TritonState().apply { gyroY = -50 }).first)
    }

    @Test
    fun `clock and gravity stay current while a menu or keyboard is up or the gyro is off`() {
        val aim = GyroMode.Mouse(sensitivity = 0f, gate = GyroGate.ALWAYS, space = GyroSpace.PLAYER, dotsPer360 = 6500f, degreeSens = 1f)
        for (via in listOf("menu", "keyboard", "gyro off")) {
            val sink = RecordingSink()
            var menuUp = false
            val bridge = object : ScUiBridge by NoOpScUiBridge { override fun isMenuCapturing() = menuUp }
            val interp = ProfileInterpreter(sink, ScProfile(gyro = aim), haptics = null, uiBridge = bridge)
            var ts = 0
            fun frame(ay: Int, az: Int, gy: Int = 0, gz: Int = 0, btn: Int = 0) {
                ts += 4000
                interp.apply(TritonState().apply { accelY = ay; accelZ = az; gyroY = gy; gyroZ = gz; imuTimestamp = ts; buttons = btn })
            }
            fun toggle(on: Boolean) = when (via) {
                "menu" -> menuUp = on
                "keyboard" -> frame(0, 16384, btn = TritonProtocol.BTN_QAM) // press opens, next press closes
                else -> interp.profile = if (on) ScProfile() else ScProfile(gyro = aim)
            }
            repeat(50) { frame(0, 16384) } // flat
            toggle(true)
            val moves = sink.mouseMoves
            frame(0, 16384, gz = -4096); frame(0, 16384, gz = 4096) // a flat turn, which would aim
            assertEquals("$via: aiming is suspended", moves, sink.mouseMoves)
            repeat(1000) { frame(-16384, 0) } // stood upright meanwhile
            toggle(false)
            sink.mouseDx = 0
            frame(-16384, 0, gy = -4096) // 250 deg/s for one 4 ms step = 1 degree = 18 px
            assertEquals(via, -18L, sink.mouseDx)
        }
    }

    @Test
    fun `the frame that opens the quick menu still advances the gyro clock`() {
        val sink = RecordingSink()
        val aim = GyroMode.Mouse(sensitivity = 0f, gate = GyroGate.ALWAYS, dotsPer360 = 6500f, degreeSens = 1f)
        // This bridge never reports the menu as up, like the real one until the open is posted to the UI thread.
        val interp = ProfileInterpreter(sink, ScProfile(gyro = aim), haptics = null)
        interp.apply(TritonState().apply { imuTimestamp = 4000 })
        interp.apply(TritonState().apply { imuTimestamp = 8000; buttons = TritonProtocol.BTN_STEAM })
        interp.apply(TritonState().apply { imuTimestamp = 12000; gyroZ = -4096 }) // 1 degree = 18 px, not 2
        assertEquals(18L, sink.mouseDx)
    }
}
