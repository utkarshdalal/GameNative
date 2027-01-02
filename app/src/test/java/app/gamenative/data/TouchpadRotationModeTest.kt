package app.gamenative.data

import android.view.InputDevice
import android.view.Surface
import app.gamenative.PrefManager
import app.gamenative.utils.FakeDataStore
import app.gamenative.utils.awaitUntil
import app.gamenative.utils.installFakePrefManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadRotationModeTest {

    @Test
    fun rotateTouchpadDelta_off_preservesAllCardinalAndDiagonalVectors() {
        val vectors = listOf(
            0f to -1f,
            1f to 0f,
            0f to 1f,
            -1f to 0f,
            3.5f to -7.25f,
        )
        for ((dx, dy) in vectors) {
            assertEquals(dx to dy, TouchpadRotationMode.rotateTouchpadDelta(dx, dy, TouchpadRotationMode.OFF))
        }
    }

    @Test
    fun rotateTouchpadDelta_rotate90Ccw_mapsAllCardinalVectorsAndFixesSamsungKeyboard() {
        // On Galaxy Tab S11 Ultra Pro Keyboard under pointer capture:
        // finger UP    -> arrives as (+1,  0) -> corrected to ( 0, -1)
        // finger RIGHT -> arrives as ( 0, +1) -> corrected to (+1,  0)
        // finger DOWN  -> arrives as (-1,  0) -> corrected to ( 0, +1)
        // finger LEFT  -> arrives as ( 0, -1) -> corrected to (-1,  0)
        assertEquals(0f to -1f, TouchpadRotationMode.rotateTouchpadDelta(1f, 0f, TouchpadRotationMode.ROTATE_90_CCW))
        assertEquals(1f to 0f, TouchpadRotationMode.rotateTouchpadDelta(0f, 1f, TouchpadRotationMode.ROTATE_90_CCW))
        assertEquals(0f to 1f, TouchpadRotationMode.rotateTouchpadDelta(-1f, 0f, TouchpadRotationMode.ROTATE_90_CCW))
        assertEquals(-1f to 0f, TouchpadRotationMode.rotateTouchpadDelta(0f, -1f, TouchpadRotationMode.ROTATE_90_CCW))
        assertEquals(-4.5f to -2.25f, TouchpadRotationMode.rotateTouchpadDelta(2.25f, -4.5f, TouchpadRotationMode.ROTATE_90_CCW))
    }

    @Test
    fun rotateTouchpadDelta_rotate180_invertsBothAxesForAllCardinalVectors() {
        assertEquals(0f to 1f, TouchpadRotationMode.rotateTouchpadDelta(0f, -1f, TouchpadRotationMode.ROTATE_180))
        assertEquals(-1f to 0f, TouchpadRotationMode.rotateTouchpadDelta(1f, 0f, TouchpadRotationMode.ROTATE_180))
        assertEquals(0f to -1f, TouchpadRotationMode.rotateTouchpadDelta(0f, 1f, TouchpadRotationMode.ROTATE_180))
        assertEquals(1f to 0f, TouchpadRotationMode.rotateTouchpadDelta(-1f, 0f, TouchpadRotationMode.ROTATE_180))
    }

    @Test
    fun rotateTouchpadDelta_rotate90Cw_mapsAllCardinalVectors() {
        assertEquals(1f to 0f, TouchpadRotationMode.rotateTouchpadDelta(0f, -1f, TouchpadRotationMode.ROTATE_90_CW))
        assertEquals(0f to 1f, TouchpadRotationMode.rotateTouchpadDelta(1f, 0f, TouchpadRotationMode.ROTATE_90_CW))
        assertEquals(-1f to 0f, TouchpadRotationMode.rotateTouchpadDelta(0f, 1f, TouchpadRotationMode.ROTATE_90_CW))
        assertEquals(0f to -1f, TouchpadRotationMode.rotateTouchpadDelta(-1f, 0f, TouchpadRotationMode.ROTATE_90_CW))
    }

    @Test
    fun rotateXAndRotateY_handleAllModesIncludingUnresolvedAuto() {
        val rawX = 3.25f
        val rawY = -7.5f

        assertEquals(rawX, TouchpadRotationMode.rotateX(rawX, rawY, TouchpadRotationMode.OFF))
        assertEquals(rawY, TouchpadRotationMode.rotateY(rawX, rawY, TouchpadRotationMode.OFF))

        assertEquals(rawX, TouchpadRotationMode.rotateX(rawX, rawY, TouchpadRotationMode.AUTO))
        assertEquals(rawY, TouchpadRotationMode.rotateY(rawX, rawY, TouchpadRotationMode.AUTO))

        assertEquals(rawY, TouchpadRotationMode.rotateX(rawX, rawY, TouchpadRotationMode.ROTATE_90_CCW))
        assertEquals(-rawX, TouchpadRotationMode.rotateY(rawX, rawY, TouchpadRotationMode.ROTATE_90_CCW))

        assertEquals(-rawX, TouchpadRotationMode.rotateX(rawX, rawY, TouchpadRotationMode.ROTATE_180))
        assertEquals(-rawY, TouchpadRotationMode.rotateY(rawX, rawY, TouchpadRotationMode.ROTATE_180))

        assertEquals(-rawY, TouchpadRotationMode.rotateX(rawX, rawY, TouchpadRotationMode.ROTATE_90_CW))
        assertEquals(rawX, TouchpadRotationMode.rotateY(rawX, rawY, TouchpadRotationMode.ROTATE_90_CW))
    }

    @Test
    fun rotateTouchpadDelta_normalizesNegativeZero() {
        val resultCcw = TouchpadRotationMode.rotateTouchpadDelta(0f, 0f, TouchpadRotationMode.ROTATE_90_CCW)
        assertEquals(0, resultCcw.first.toBits())
        assertEquals(0, resultCcw.second.toBits())

        val result180 = TouchpadRotationMode.rotateTouchpadDelta(0f, 0f, TouchpadRotationMode.ROTATE_180)
        assertEquals(0, result180.first.toBits())
        assertEquals(0, result180.second.toBits())

        val resultCw = TouchpadRotationMode.rotateTouchpadDelta(0f, 0f, TouchpadRotationMode.ROTATE_90_CW)
        assertEquals(0, resultCw.first.toBits())
        assertEquals(0, resultCw.second.toBits())
    }

    @Test
    fun autoMode_resolvesDisplayRotationToInverseCorrection() {
        assertEquals(TouchpadRotationMode.OFF, TouchpadRotationMode.resolveEffectiveMode(TouchpadRotationMode.AUTO, Surface.ROTATION_0))
        assertEquals(
            TouchpadRotationMode.ROTATE_90_CCW,
            TouchpadRotationMode.resolveEffectiveMode(TouchpadRotationMode.AUTO, Surface.ROTATION_90),
        )
        assertEquals(
            TouchpadRotationMode.ROTATE_180,
            TouchpadRotationMode.resolveEffectiveMode(TouchpadRotationMode.AUTO, Surface.ROTATION_180),
        )
        assertEquals(
            TouchpadRotationMode.ROTATE_90_CW,
            TouchpadRotationMode.resolveEffectiveMode(TouchpadRotationMode.AUTO, Surface.ROTATION_270),
        )

        // Verify Galaxy Tab landscape (Surface.ROTATION_90) hardware delta (+1, 0) -> screen UP (0, -1).
        assertEquals(
            0f to -1f,
            TouchpadRotationMode.rotateTouchpadDelta(1f, 0f, TouchpadRotationMode.AUTO, Surface.ROTATION_90),
        )
        assertEquals(
            0f to 1f,
            TouchpadRotationMode.rotateTouchpadDelta(1f, 0f, TouchpadRotationMode.AUTO, Surface.ROTATION_270),
        )
    }

    @Test
    fun shouldRotateCapturedEvent_gatesStrictlyOnCaptureSourceAndDevice() {
        // Captured physical touchpad event
        assertTrue(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )

        // Composite captured touchpad reporting SOURCE_TOUCHPAD | SOURCE_MOUSE on the event
        assertTrue(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_MOUSE,
                deviceSources = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_KEYBOARD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )

        // Android 14-16 TouchpadInputMapper emits SOURCE_MOUSE_RELATIVE from composite keyboard+touchpad
        // devices that may also advertise SOURCE_JOYSTICK without being a real game controller
        assertTrue(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_MOUSE_RELATIVE,
                deviceSources = InputDevice.SOURCE_MOUSE_RELATIVE or
                    InputDevice.SOURCE_TOUCHPAD or
                    InputDevice.SOURCE_KEYBOARD or
                    InputDevice.SOURCE_JOYSTICK,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )

        // Uncaptured touchpad event must never be rotated (One UI already rotates uncaptured pointers)
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = false,
                eventSource = InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_TOUCHPAD or InputDevice.SOURCE_KEYBOARD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )

        // Null-device events must never be rotated (even if SOURCE_TOUCHPAD is set)
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_MOUSE_RELATIVE,
                deviceSources = InputDevice.SOURCE_TOUCHPAD,
                hasDevice = false,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_TOUCHPAD,
                hasDevice = false,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )

        // Standard external USB or Bluetooth mouse (SOURCE_MOUSE / SOURCE_MOUSE_RELATIVE without SOURCE_TOUCHPAD)
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_MOUSE_RELATIVE,
                deviceSources = InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_MOUSE_RELATIVE,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )

        // Composite USB wireless receiver advertising keyboard + mouse without touchpad
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_MOUSE_RELATIVE,
                deviceSources = InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_MOUSE_RELATIVE or InputDevice.SOURCE_KEYBOARD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )

        // Touchscreen / virtual trackpad input must never be rotated (on event or device)
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_TOUCHSCREEN,
                deviceSources = InputDevice.SOURCE_TOUCHSCREEN,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_TOUCHSCREEN or InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_TOUCHPAD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_TOUCHSCREEN or InputDevice.SOURCE_TOUCHPAD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )

        // Stylus and Bluetooth stylus events must never be rotated
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHPAD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_BLUETOOTH_STYLUS or InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_BLUETOOTH_STYLUS or InputDevice.SOURCE_TOUCHPAD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )

        // Controller touchpads (DualSense / DualShock 4) must never be rotated
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_TOUCHPAD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = true,
            ),
        )
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_TOUCHPAD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = true,
            ),
        )
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_MOUSE_RELATIVE,
                deviceSources = InputDevice.SOURCE_MOUSE_RELATIVE or InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_TOUCHPAD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = true,
            ),
        )
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_TOUCHPAD,
                hasDevice = true,
                isVirtualDevice = false,
                isGameController = false,
            ),
        )

        // Virtual devices must never be rotated
        assertFalse(
            TouchpadRotationMode.shouldRotateCapturedEvent(
                hasPointerCapture = true,
                eventSource = InputDevice.SOURCE_TOUCHPAD,
                deviceSources = InputDevice.SOURCE_TOUCHPAD,
                hasDevice = true,
                isVirtualDevice = true,
                isGameController = false,
            ),
        )

        // Null-safe View/MotionEvent overload
        assertFalse(TouchpadRotationMode.shouldRotateCapturedEvent(null, null))
    }

    @Test
    fun fromPrefValue_parsesAllModesAndFallsBackToOff() {
        for (mode in TouchpadRotationMode.entries) {
            assertEquals(mode, TouchpadRotationMode.fromPrefValue(mode.prefValue))
            assertEquals(mode, TouchpadRotationMode.fromPrefValue(mode.prefValue.uppercase()))
        }
        assertEquals(TouchpadRotationMode.OFF, TouchpadRotationMode.fromPrefValue(null))
        assertEquals(TouchpadRotationMode.OFF, TouchpadRotationMode.fromPrefValue(""))
        assertEquals(TouchpadRotationMode.OFF, TouchpadRotationMode.fromPrefValue("invalid_value"))
    }

    @Test
    fun prefManager_touchpadRotationModeDefaultsToOffAndRoundTrips() {
        installFakePrefManager(FakeDataStore()).use {
            assertEquals(TouchpadRotationMode.OFF, PrefManager.touchpadRotationMode)

            for (mode in listOf(
                TouchpadRotationMode.ROTATE_90_CCW,
                TouchpadRotationMode.AUTO,
                TouchpadRotationMode.ROTATE_180,
                TouchpadRotationMode.ROTATE_90_CW,
                TouchpadRotationMode.OFF,
            )) {
                PrefManager.touchpadRotationMode = mode
                awaitUntil { PrefManager.touchpadRotationMode == mode }
                assertEquals(mode, PrefManager.touchpadRotationMode)
            }
        }
    }
}
