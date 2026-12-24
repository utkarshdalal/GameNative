package app.gamenative.steamcontroller

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Steam "3DOF to 2D Conversion Style" (vdf `gyro_to_2d_conversion_style`). The ordinal IS the vdf value: Steam's own
 * configurator lists them as LocalSpaceYaw=0, LocalSpaceRoll=1, LocalSpaceCombineYawAndRoll=2, LocalSpaceAdvanced=3,
 * PlayerSpace=4, WorldSpace=5, LaserPointer=6 (choices table `Lt` in `steamui/sp.js`, read 2026-11-03).
 */
enum class GyroSpace(val label: String) {
    YAW("Yaw"), ROLL("Roll"), YAW_ROLL("Yaw + Roll"), LOCAL("Local Space"),
    PLAYER("Player Space"), WORLD("World Space"), LASER("Laser Pointer");

    /** Styles that need the gravity estimate (accelerometer fusion). */
    val needsGravity: Boolean get() = this == PLAYER || this == WORLD || this == LASER

    companion object {
        fun fromVdf(v: Int?): GyroSpace = entries.getOrNull(v ?: 0) ?: YAW
    }
}

/**
 * Turns one IMU sample into the (horizontal, vertical) gyro rates the gyro modes consume, per [GyroSpace].
 *
 * Axes follow SDL's Triton mapping (`SDL_hidapi_steam_triton.c`): pitch = raw X, yaw = raw Z, roll = -raw Y, same for
 * the accelerometer. Output is in RAW gyro units (so [GyroSpace.YAW] returns exactly raw Z / raw X and every existing
 * sensitivity stays valid); positive horizontal = turning/leaning left, positive vertical = tilting up, which the
 * interpreter negates into screen space as before.
 *
 * Player and World Space are Jibb Smart's formulas (GyroWiki "Player space gyro and alternatives explained", the same
 * ones `GamepadMotionHelpers` and GameNative's phone-gyro `GyroSpaceMapper` use): Player = yaw + roll projected on the
 * gravity axis, relaxed by [YAW_RELAX] and capped at the local yaw/roll magnitude; World = everything around gravity
 * for horizontal, pitch around the horizontal axis for vertical, faded out when the controller is on its side.
 * Laser Pointer = World Space aiming through a tangent plane: the cursor moves like a laser dot on a flat wall, so
 * the same rotation travels further away from the center. The angle resets to center whenever the gyro is inactive.
 */
class GyroSpaceTracker {
    // Gravity direction (unit, pointing DOWN) in controller axes. Starts flat on a table: down = -Y(up).
    private var gx = 0f
    private var gy = -1f
    private var gz = 0f
    private var lastTs = 0L
    private var hasTs = false
    private var seeded = false // gravity starts from the first ~1 g accelerometer sample, not the flat guess
    // Laser: accumulated world yaw/pitch (radians) since the gyro last became active.
    private var laserYaw = 0f
    private var laserPitch = 0f

    /** Seconds since the previous sample, from the IMU's µs timestamp; falls back to the BLE report period when the
     *  timestamp is missing (tests, or a firmware that leaves it 0) or jumps (reconnect). */
    fun dt(s: TritonState): Float {
        val ts = s.imuTimestamp.toLong() and 0xFFFFFFFFL
        val d = if (hasTs && ts != 0L) ((ts - lastTs) and 0xFFFFFFFFL) / 1_000_000f else 0f
        hasTs = ts != 0L
        lastTs = ts
        return if (d > 0f && d < MAX_DT) d else DEFAULT_DT
    }

    /** Keep the gravity estimate current. Call once per sample (even while the gyro is gated off) so the estimate
     *  is ready the moment the gyro activates. [dt] in seconds. */
    fun update(s: TritonState, dt: Float) {
        // Body rates in rad/s, SDL axes.
        val wx = s.gyroX * RAW_TO_RAD
        val wy = s.gyroZ * RAW_TO_RAD
        val wz = -s.gyroY * RAW_TO_RAD
        // A world-fixed vector seen from a rotating body turns the other way: dg/dt = g × ω.
        var nx = gx + (gy * wz - gz * wy) * dt
        var ny = gy + (gz * wx - gx * wz) * dt
        var nz = gz + (gx * wy - gy * wx) * dt
        // Pull towards the accelerometer (which reads "up" at rest) when it looks like gravity alone (~1 g).
        val ax = s.accelX.toFloat(); val ay = s.accelZ.toFloat(); val az = -s.accelY.toFloat()
        val amag = sqrt(ax * ax + ay * ay + az * az)
        if (!seeded && amag > ACCEL_1G * 0.5f && amag < ACCEL_1G * 1.5f) {
            gx = -ax / amag; gy = -ay / amag; gz = -az / amag; seeded = true; return
        }
        if (amag > ACCEL_1G * 0.5f && amag < ACCEL_1G * 1.5f) {
            val k = 1f - exp(-dt / GRAVITY_TAU)
            nx += (-ax / amag - nx) * k
            ny += (-ay / amag - ny) * k
            nz += (-az / amag - nz) * k
        }
        val n = sqrt(nx * nx + ny * ny + nz * nz)
        if (n > 1e-6f) { gx = nx / n; gy = ny / n; gz = nz / n }
    }

    /** Drop the laser angle back to center (called whenever the gyro is not aiming). */
    fun resetLaser() { laserYaw = 0f; laserPitch = 0f }

    /** One sample while nothing aims (menu or keyboard up, or no gyro mode): keep the clock and the gravity estimate
     *  current, so aiming resumes with a normal dt and the right orientation, and recentre the laser. */
    fun idle(s: TritonState) { update(s, dt(s)); resetLaser() }

    /** Current gravity estimate (down, unit) — for tests/diagnostics. */
    fun gravity(): FloatArray = floatArrayOf(gx, gy, gz)

    /**
     * (horizontal, vertical) raw-unit rates for [space]. [rollScale] = Steam `gyro_roll_scale` as a fraction (Roll
     * Axis Contribution for Yaw + Roll, Complementary Axis Contribution for Local Space); [sampleAngleDeg] = Steam
     * `gyro_mouse_sample_angle_offset` (Local Space "Primary Axis Offset", tilts the yaw axis towards roll around
     * the controller's X axis). [dt] and [laserDeadzone] only matter for [GyroSpace.LASER]: below that world-space
     * speed (raw units) the laser angle doesn't move.
     */
    fun convert(
        s: TritonState, space: GyroSpace, rollScale: Float, sampleAngleDeg: Float, dt: Float, laserDeadzone: Float = 0f,
    ): FloatArray {
        val pitch = s.gyroX.toFloat()
        val yaw = s.gyroZ.toFloat()
        val roll = -s.gyroY.toFloat()
        return when (space) {
            GyroSpace.YAW -> floatArrayOf(yaw, pitch)
            GyroSpace.ROLL -> floatArrayOf(roll, pitch)
            GyroSpace.YAW_ROLL -> floatArrayOf(yaw + rollScale * roll, pitch)
            GyroSpace.LOCAL -> {
                // Primary axis = yaw axis tilted by the offset around X; complementary = perpendicular to it (roll at 0°).
                val a = Math.toRadians(sampleAngleDeg.toDouble())
                val c = kotlin.math.cos(a).toFloat(); val sn = kotlin.math.sin(a).toFloat()
                val primary = yaw * c + roll * sn
                val complementary = -yaw * sn + roll * c
                floatArrayOf(primary + rollScale * complementary, pitch)
            }
            GyroSpace.PLAYER -> {
                val worldYaw = -(gy * yaw + gz * roll)
                val cap = hypot(yaw, roll)
                floatArrayOf(Math.copySign(min(abs(worldYaw) * YAW_RELAX, cap), worldYaw), pitch)
            }
            GyroSpace.WORLD -> world(pitch, yaw, roll)
            GyroSpace.LASER -> {
                val w = world(pitch, yaw, roll)
                if (hypot(w[0], w[1]) < laserDeadzone) floatArrayOf(0f, 0f)
                else floatArrayOf(laser(w[0], dt, true), laser(w[1], dt, false))
            }
        }
    }

    private fun world(pitch: Float, yaw: Float, roll: Float): FloatArray {
        val worldYaw = -(gx * pitch + gy * yaw + gz * roll)
        // Local pitch axis (X) projected onto the plane perpendicular to gravity.
        var px = 1f - gx * gx; var py = -gy * gx; var pz = -gz * gx
        val len = sqrt(px * px + py * py + pz * pz)
        if (len <= 1e-6f) return floatArrayOf(worldYaw, 0f)
        px /= len; py /= len; pz /= len
        val sideReduction = ((max(abs(gy), abs(gz)) - SIDE_REDUCTION) / SIDE_REDUCTION).coerceIn(0f, 1f)
        return floatArrayOf(worldYaw, sideReduction * (px * pitch + py * yaw + pz * roll))
    }

    /** Scale a world rate by the tangent-plane stretch over this step, so equal turns cover more screen near the
     *  edges (a laser dot on a wall). Near center the factor is 1, so small aims match World Space. */
    private fun laser(rate: Float, dt: Float, horizontal: Boolean): Float {
        val before = if (horizontal) laserYaw else laserPitch
        val after = (before + rate * RAW_TO_RAD * dt).coerceIn(-LASER_MAX, LASER_MAX)
        if (horizontal) laserYaw = after else laserPitch = after
        val step = after - before
        if (abs(step) < 1e-7f) return 0f
        // Output the equivalent rate whose angle step equals the tangent-plane step.
        return (tan(after) - tan(before)) / (RAW_TO_RAD * dt)
    }

    companion object {
        /** Triton gyro full scale: ±2000 °/s over s16 (SDL_hidapi_steam_triton.c). */
        const val RAW_TO_DPS = 2000f / 32768f
        const val RAW_TO_RAD = RAW_TO_DPS * (Math.PI.toFloat() / 180f)
        /** Triton accelerometer full scale ±2 g over s16 → 1 g = 16384 raw. */
        const val ACCEL_1G = 16384f
        /** BLE reports arrive at ~67 Hz (docs/BLE-GATT-PATH.md). */
        const val DEFAULT_DT = 1f / 67f
        const val MAX_DT = 0.25f
        const val GRAVITY_TAU = 0.5f
        /** Player Space yaw relax factor (GyroWiki / GamepadMotionHelpers default ≈ √2). */
        const val YAW_RELAX = 1.41f
        /** World Space side-reduction threshold (GyroWiki / GamepadMotionHelpers default). */
        const val SIDE_REDUCTION = 0.125f
        /** Laser pointer angle clamp (≈80°): tan() runs off to infinity at 90°. */
        const val LASER_MAX = 1.4f
    }
}
