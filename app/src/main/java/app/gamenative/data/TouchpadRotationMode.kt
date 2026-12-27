package app.gamenative.data

import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import app.gamenative.R

/**
 * Rotation correction applied to captured hardware touchpad input (e.g. pogo-pin tablet keyboards
 * whose digitizer coordinates are reported in portrait frame while Android Pointer Capture bypasses
 * window-manager orientation translation).
 */
enum class TouchpadRotationMode(
    val prefValue: String,
    @param:StringRes val labelResId: Int,
) {
    OFF("off", R.string.touchpad_rotation_off),
    AUTO("auto", R.string.touchpad_rotation_auto),
    ROTATE_90_CCW("rotate_90_ccw", R.string.touchpad_rotation_90_ccw),
    ROTATE_180("rotate_180", R.string.touchpad_rotation_180),
    ROTATE_90_CW("rotate_90_cw", R.string.touchpad_rotation_90_cw),
    ;

    companion object {
        @JvmStatic
        fun fromPrefValue(value: String?): TouchpadRotationMode =
            entries.firstOrNull { it.prefValue.equals(value, ignoreCase = true) } ?: OFF

        @JvmStatic
        fun resolveEffectiveMode(mode: TouchpadRotationMode, displayRotation: Int): TouchpadRotationMode {
            if (mode != AUTO) return mode
            return when (displayRotation) {
                Surface.ROTATION_90 -> ROTATE_90_CCW
                Surface.ROTATION_180 -> ROTATE_180
                Surface.ROTATION_270 -> ROTATE_90_CW
                else -> OFF
            }
        }

        private fun normalizeZero(value: Float): Float = if (value == 0f) 0f else value

        /**
         * Rotates an X delta/coordinate using an already-resolved [effectiveMode] from
         * [resolveEffectiveMode]. [OFF] and unresolved [AUTO] act as identity.
         */
        @JvmStatic
        fun rotateX(rawDx: Float, rawDy: Float, effectiveMode: TouchpadRotationMode): Float =
            when (effectiveMode) {
                OFF, AUTO -> normalizeZero(rawDx)
                ROTATE_90_CCW -> normalizeZero(rawDy)
                ROTATE_180 -> normalizeZero(-rawDx)
                ROTATE_90_CW -> normalizeZero(-rawDy)
            }

        /**
         * Rotates a Y delta/coordinate using an already-resolved [effectiveMode] from
         * [resolveEffectiveMode]. [OFF] and unresolved [AUTO] act as identity.
         */
        @JvmStatic
        fun rotateY(rawDx: Float, rawDy: Float, effectiveMode: TouchpadRotationMode): Float =
            when (effectiveMode) {
                OFF, AUTO -> normalizeZero(rawDy)
                ROTATE_90_CCW -> normalizeZero(-rawDx)
                ROTATE_180 -> normalizeZero(-rawDy)
                ROTATE_90_CW -> normalizeZero(rawDx)
            }

        @VisibleForTesting
        @JvmStatic
        @JvmOverloads
        fun rotateTouchpadDelta(
            rawDx: Float,
            rawDy: Float,
            mode: TouchpadRotationMode,
            displayRotation: Int = Surface.ROTATION_0,
        ): Pair<Float, Float> {
            val effective = resolveEffectiveMode(mode, displayRotation)
            return rotateX(rawDx, rawDy, effective) to rotateY(rawDx, rawDy, effective)
        }

        @JvmStatic
        fun shouldRotateCapturedEvent(
            hasPointerCapture: Boolean,
            eventSource: Int,
            deviceSources: Int,
            hasDevice: Boolean,
            isVirtualDevice: Boolean,
            isGameController: Boolean = false,
        ): Boolean {
            if (!hasPointerCapture || !hasDevice || isVirtualDevice) return false
            if ((eventSource and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN) return false
            if ((deviceSources and InputDevice.SOURCE_TOUCHSCREEN) == InputDevice.SOURCE_TOUCHSCREEN) return false
            if ((eventSource and InputDevice.SOURCE_STYLUS) == InputDevice.SOURCE_STYLUS) return false
            if ((eventSource and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) return false
            if ((eventSource and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) return false
            val eventHasTouchpad = (eventSource and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
            val deviceHasTouchpad = (deviceSources and InputDevice.SOURCE_TOUCHPAD) == InputDevice.SOURCE_TOUCHPAD
            return (eventHasTouchpad || deviceHasTouchpad) && !isGameController
        }

        @JvmStatic
        @JvmOverloads
        fun shouldRotateCapturedEvent(
            view: View?,
            event: MotionEvent?,
            isGameController: Boolean = false,
        ): Boolean {
            if (view == null || event == null) return false
            val device = event.device
            return shouldRotateCapturedEvent(
                hasPointerCapture = view.hasPointerCapture(),
                eventSource = event.source,
                deviceSources = device?.sources ?: 0,
                hasDevice = device != null,
                isVirtualDevice = device?.isVirtual ?: false,
                isGameController = isGameController,
            )
        }
    }
}
