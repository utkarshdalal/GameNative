package app.gamenative.ui.screen.xserver

import com.winlator.inputcontrols.OnScreenControlsVisibility

/** Touchscreen mode hides the controls; then the per-game default decides; Automatic follows connected devices. */
internal fun shouldShowControlsAtLaunch(
    visibility: OnScreenControlsVisibility,
    isTouchscreenMode: Boolean,
    hasOtherInputDevice: Boolean,
): Boolean = when {
    isTouchscreenMode -> false
    visibility == OnScreenControlsVisibility.SHOW -> true
    visibility == OnScreenControlsVisibility.HIDE -> false
    else -> !hasOtherInputDevice
}

/** Restore buttons when a profile leaves touchscreen mode, without undoing a manual hide. */
internal fun shouldShowControlsAfterProfileApply(
    wereControlsVisible: Boolean,
    wasTouchscreenMode: Boolean,
    isTouchscreenMode: Boolean,
    isShooterMode: Boolean,
    hasOtherInputDevice: Boolean,
): Boolean = !isTouchscreenMode && (
    wereControlsVisible || isShooterMode || (wasTouchscreenMode && !hasOtherInputDevice)
)
