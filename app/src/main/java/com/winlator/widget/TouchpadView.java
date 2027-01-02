package com.winlator.widget;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import app.gamenative.data.TouchGestureConfig;
import app.gamenative.data.TouchpadRotationMode;
import timber.log.Timber;

import com.winlator.core.AppUtils;
import com.winlator.inputcontrols.Binding;
import com.winlator.inputcontrols.ControlsProfile;
import com.winlator.inputcontrols.ExternalController;
import com.winlator.math.Mathf;
import com.winlator.math.XForm;
import com.winlator.renderer.ViewTransformation;
import com.winlator.winhandler.MouseEventFlags;
import com.winlator.winhandler.WinHandler;
import com.winlator.xserver.Pointer;
import com.winlator.xserver.ScreenInfo;
import com.winlator.xserver.XKeycode;
import com.winlator.xserver.XServer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class TouchpadView extends View implements View.OnCapturedPointerListener {
    private static final byte MAX_FINGERS = 4;
    private static final short MAX_TWO_FINGERS_SCROLL_DISTANCE = 350;
    public static final byte MAX_TAP_TRAVEL_DISTANCE = 10;
    public static final short MAX_TAP_MILLISECONDS = 200;
    public static final float CURSOR_ACCELERATION = 1.5f;
    public static final byte CURSOR_ACCELERATION_THRESHOLD = 6;
    private Finger fingerPointerButtonLeft;
    private Finger fingerPointerButtonRight;
    private final Finger[] fingers;
    private Runnable fourFingersTapCallback;
    private boolean moveCursorToTouchpoint;
    private byte numFingers;
    private boolean pointerButtonLeftEnabled;
    private boolean pointerButtonRightEnabled;
    private float scrollAccumY;
    private boolean scrolling;
    private float sensitivity;
    private final XServer xServer;
    public interface MouseMovementListener {
        void onMouseMovement(float x, float y);
    }
    private MouseMovementListener mouseMovementListener;
    private int lastAbsoluteMouseX, lastAbsoluteMouseY;
    private boolean hasAbsoluteMousePosition;

    public void setMouseMovementListener(MouseMovementListener listener) {
        mouseMovementListener = listener;
    }

    private void notifyMouseMovement(float x, float y) {
        if (mouseMovementListener != null) mouseMovementListener.onMouseMovement(x, y);
    }
    private final float[] xform;
    private boolean simTouchScreen = false;
    private boolean continueClick = true;
    private Runnable simulatedTouchPressRunnable;
    private boolean simulatedTouchButtonDown;
    private int lastTouchedPosX;
    private int lastTouchedPosY;
    private static final Byte CLICK_DELAYED_TIME = 50;
    private static final int SEQUENCE_PRESS_MS = 80;
    private static final Byte EFFECTIVE_TOUCH_DISTANCE = 20;
    private float resolutionScale;
    private static final int UPDATE_FORM_DELAYED_TIME = 50;
    private boolean touchscreenMouseDisabled = false;
    private boolean isTouchscreenMode = false;
    private Runnable delayedPress;
    private String delayedPressAction;
    private Runnable pendingHoldClickRelease;
    private String pendingHoldClickReleaseAction;
    private final Map<String, Integer> activeSequenceActions = new LinkedHashMap<>();
    private int actionSequenceGeneration;

    private boolean pressExecuted;
    private final boolean capturePointerOnExternalMouse;
    private boolean pointerCaptureRequested;
    private volatile TouchpadRotationMode touchpadRotationMode = TouchpadRotationMode.OFF;
    private boolean activeCapturedTouchpadStream = false;
    private TouchpadRotationMode streamCapturedRotationMode = TouchpadRotationMode.OFF;
    private boolean activeLegacyCapturedMouseStroke = false;
    private boolean suppressResidualCapturedStroke = false;
    private volatile int cachedBuiltInDisplayRotation = Surface.ROTATION_0;
    private DisplayManager.DisplayListener builtInDisplayListener;
    private boolean builtInDisplayListenerRegistered = false;
    private int lastLoggedCapturedDeviceId = Integer.MIN_VALUE;
    private TouchpadRotationMode lastLoggedEffectiveMode = null;

    // Suppress spurious left-click after two-finger right-click tap
    private boolean suppressNextLeftTap;

    // ── Gesture configuration ────────────────────────────────────────
    private TouchGestureConfig gestureConfig = new TouchGestureConfig();

    // Long-press detection
    private Runnable longPressRunnable;
    private boolean longPressTriggered;
    private boolean longPressActionHeld, twoFingerHoldActionHeld, threeFingerHoldActionHeld;

    // Double-tap detection
    private long lastTapTime;
    private float lastTapX;
    private float lastTapY;
    private boolean doubleTapDetected;

    // Drag tracking (box selection)
    private boolean isDragging;
    private boolean dragButtonPressed;
    private boolean holdMouseButtonTouchActive;
    private String holdMouseButtonTouchAction;
    private ArrayList<String> activePanModifierActions;

    // Two-finger tracking
    private boolean twoFingerDragging;
    private float twoFingerLastX0, twoFingerLastY0;
    private float twoFingerLastX1, twoFingerLastY1;
    private boolean twoFingerMiddleButtonDown;
    // Pinch tracking
    private float pinchLastDistance;
    // Two-finger tap detection
    private boolean twoFingerTapPossible;
    private boolean twoFingerTapFired;
    // Track which WASD/arrow keys are currently held
    private boolean panKeyUp, panKeyDown, panKeyLeft, panKeyRight;
    // True when finger has moved beyond tap tolerance (prevents spurious tap on lift)
    private boolean movedBeyondTapThreshold;
    // True after a multi-finger gesture has been active — prevents the remaining
    // finger from starting a spurious single-finger drag on lift sequence.
    private boolean multiFingerGestureUsed;
    // Remember which keycodes were actually pressed so releasePanKeys releases only those
    private XKeycode panLeftKey, panRightKey, panUpKey, panDownKey;
    // Long-press movement tolerance (pixels of raw finger movement before cancelling long-press)
    private static final float LONG_PRESS_MOVE_TOLERANCE = 50f;
    // Raw touch-down coordinates for measuring finger travel
    private float touchDownRawX, touchDownRawY;
    // Last raw coordinates for single-finger drag delta
    private float singleFingerLastRawX, singleFingerLastRawY;
    // Preserve transformed sub-pixel motion for the title-scoped relative-drag fix.
    private float relativeDragRemainderX, relativeDragRemainderY;
    // Two-finger gesture mutual exclusion (only pan OR pinch, not both)
    private static final int TWO_FINGER_GESTURE_NONE = 0;
    private static final int TWO_FINGER_GESTURE_PAN = 1;
    private static final int TWO_FINGER_GESTURE_ZOOM = 2;
    private int twoFingerGestureMode = TWO_FINGER_GESTURE_NONE;
    // Accumulated deltas for deciding which two-finger gesture to lock into
    private float accumulatedPinchDelta, accumulatedPanDelta;

    // Settle window: ignore movement for first N ms after second finger lands (#1)
    // Also serves as a grace period for a third finger to arrive before 2F locks in
    private static final long TWO_FINGER_SETTLE_MS = 120;
    private static final long THREE_FINGER_SETTLE_MS = 50;
    private long twoFingerDownTime;
    private long threeFingerDownTime;

    // Velocity gating for two-finger hold vs drag (#2)
    private long twoFingerLastMoveTime;
    private static final float MIN_DRAG_VELOCITY = 0.3f; // px/ms to commit to drag

    // Pinch vs drag ratio: pinch delta must exceed pan by this factor to classify as pinch (#4)
    private static final float PINCH_RATIO_THRESHOLD = 1.5f;

    // Cancel-and-reclassify: allow reclassification within this window after lock-in (#5)
    private static final long RECLASSIFY_WINDOW_MS = 100;
    private long twoFingerLockTime;
    private float reclassifyPinchDelta, reclassifyPanDelta;
    // Gesture pointer ownership tracking (prevents d-pad/button pointer conflicts)
    private int gestureFingerCount = 0;
    private final ArrayList<Integer> gestureOwnedPointerIds = new ArrayList<>();

    // Two-finger hold detection
    private Runnable twoFingerHoldRunnable;
    private boolean twoFingerHoldTriggered;

    // Three-finger tracking
    private boolean threeFingerTapPossible;
    private boolean threeFingerTapFired;
    private boolean threeFingerDragging;
    private float threeFingerLastMidX, threeFingerLastMidY;
    private Runnable threeFingerHoldRunnable;
    private boolean threeFingerHoldTriggered;
    private static final int THREE_FINGER_GESTURE_NONE = 0;
    private static final int THREE_FINGER_GESTURE_PAN = 1;
    private int threeFingerGestureMode = THREE_FINGER_GESTURE_NONE;
    private float accumulatedThreeFingerDelta;

    // Show keyboard callback (wired from XServerScreen)
    private Runnable showKeyboardCallback;
    private OpenRadialMenuCallback openRadialMenuCallback;
    private float radialMenuGestureX;
    private float radialMenuGestureY;

    public interface OpenRadialMenuCallback {
        void onOpenRadialMenu(float viewX, float viewY);
    }

    // Click highlight listener + debug gesture logger
    public interface ClickHighlightListener {
        void onClickAt(float screenX, float screenY);
        default void onGestureTriggered(String gestureName) {}
    }
    private ClickHighlightListener clickHighlightListener;

    private void notifyHighlight(float viewX, float viewY) {
        if (clickHighlightListener != null) clickHighlightListener.onClickAt(viewX, viewY);
    }

    private void notifyGesture(String name) {
        notifyGesture(name, false);
    }

    /** @param continuous true for ongoing gestures (drag/hold/pinch) so the debug overlay stays visible */
    private void notifyGesture(String name, boolean continuous) {
        stopGestureRefresh();
        if (clickHighlightListener != null) clickHighlightListener.onGestureTriggered(name);
        if (continuous && name != null && !name.isEmpty()) {
            gestureRefreshRunnable = () -> {
                if (clickHighlightListener != null) clickHighlightListener.onGestureTriggered(name);
                postDelayed(gestureRefreshRunnable, GESTURE_REFRESH_MS);
            };
            postDelayed(gestureRefreshRunnable, GESTURE_REFRESH_MS);
        }
    }

    private static final long GESTURE_REFRESH_MS = 800;
    private Runnable gestureRefreshRunnable;

    private void stopGestureRefresh() {
        if (gestureRefreshRunnable != null) {
            removeCallbacks(gestureRefreshRunnable);
            gestureRefreshRunnable = null;
        }
    }

    private void setRadialMenuGesturePoint(float viewX, float viewY) {
        radialMenuGestureX = viewX;
        radialMenuGestureY = viewY;
    }

    private void syncBuiltInDisplayListener(boolean attached) {
        boolean shouldRegister = attached
                && capturePointerOnExternalMouse
                && touchpadRotationMode == TouchpadRotationMode.AUTO;
        if (shouldRegister == builtInDisplayListenerRegistered) return;
        DisplayManager displayManager = getContext().getSystemService(DisplayManager.class);
        if (displayManager == null) return;
        if (shouldRegister) {
            refreshCachedBuiltInDisplayRotation();
            if (builtInDisplayListener == null) {
                builtInDisplayListener = new DisplayManager.DisplayListener() {
                    @Override
                    public void onDisplayAdded(int displayId) {
                        if (displayId == Display.DEFAULT_DISPLAY) {
                            refreshCachedBuiltInDisplayRotation();
                        }
                    }

                    @Override
                    public void onDisplayRemoved(int displayId) {}

                    @Override
                    public void onDisplayChanged(int displayId) {
                        if (displayId == Display.DEFAULT_DISPLAY) {
                            refreshCachedBuiltInDisplayRotation();
                        }
                    }
                };
            }
            displayManager.registerDisplayListener(builtInDisplayListener, new Handler(Looper.getMainLooper()));
            builtInDisplayListenerRegistered = true;
        } else if (builtInDisplayListener != null) {
            displayManager.unregisterDisplayListener(builtInDisplayListener);
            builtInDisplayListenerRegistered = false;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        syncBuiltInDisplayListener(true);
    }

    @Override
    protected void onDetachedFromWindow() {
        syncBuiltInDisplayListener(false);
        // Full cleanup on detach: cancels timers, refresh runnable, releases
        // any held drag/long-press/2F/3F-hold injections, and resets gesture
        // state. Avoids leaking pressed buttons/keys when the view is removed
        // mid-gesture (e.g., game exit while a hold is active).
        cancelTouchInput();
        activeLegacyCapturedMouseStroke = false;
        suppressResidualCapturedStroke = false;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (capturePointerOnExternalMouse && touchpadRotationMode == TouchpadRotationMode.AUTO) {
            refreshCachedBuiltInDisplayRotation();
        }
    }

    // Left/right click drag tracking
    private boolean leftClickDragButtonDown;
    private boolean rightClickDragButtonDown;

    public TouchpadView(Context context, XServer xServer, boolean capturePointerOnExternalMouse) {
        super(context);
        this.capturePointerOnExternalMouse = capturePointerOnExternalMouse;
        this.fingers = new Finger[4];
        this.numFingers = (byte) 0;
        this.sensitivity = ControlsProfile.DEFAULT_CURSOR_SPEED;
        this.pointerButtonLeftEnabled = true;
        this.pointerButtonRightEnabled = true;
        this.moveCursorToTouchpoint = false;
        this.scrollAccumY = 0.0f;
        this.scrolling = false;
        this.xform = XForm.getInstance();
        this.simTouchScreen = false;
        this.continueClick = true;
        this.touchscreenMouseDisabled = false;
        this.isTouchscreenMode = false;
        this.xServer = xServer;
        setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setBackground(createTransparentBackground());
        setClickable(true);
        setFocusable(true);
        setDefaultFocusHighlightEnabled(false);
        int screenWidth = AppUtils.getScreenWidth();
        int screenHeight = AppUtils.getScreenHeight();
        ScreenInfo screenInfo = xServer.getEffectiveScreenInfo();
        updateXform(screenWidth, screenHeight, screenInfo.width, screenInfo.height);
        if (capturePointerOnExternalMouse) {
            setFocusableInTouchMode(true);
            setOnCapturedPointerListener(this);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // allow re-capture after app returns from background
        if (hasFocus) pointerCaptureRequested = false;
    }

    @Override
    public void onPointerCaptureChange(boolean hasCapture) {
        super.onPointerCaptureChange(hasCapture);
        if (!hasCapture) {
            resetCapturedTouchpadFingers();
        } else {
            activeLegacyCapturedMouseStroke = false;
            suppressResidualCapturedStroke = false;
        }
    }

    private void resetCapturedTouchpadFingers() {
        if (activeCapturedTouchpadStream) {
            cancelTouchInput();
        }
    }

    public TouchpadRotationMode getTouchpadRotationMode() {
        return touchpadRotationMode;
    }

    public void setTouchpadRotationMode(TouchpadRotationMode mode) {
        TouchpadRotationMode next = mode != null ? mode : TouchpadRotationMode.OFF;
        if (this.touchpadRotationMode != next) {
            this.touchpadRotationMode = next;
            Runnable update = () -> {
                boolean wasRegistered = builtInDisplayListenerRegistered;
                syncBuiltInDisplayListener(isAttachedToWindow());
                if (next == TouchpadRotationMode.AUTO && (!builtInDisplayListenerRegistered || wasRegistered)) {
                    refreshCachedBuiltInDisplayRotation();
                }
                resetCapturedTouchpadFingers();
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                update.run();
            } else {
                post(update);
            }
        }
    }

    private void refreshCachedBuiltInDisplayRotation() {
        DisplayManager displayManager = getContext().getSystemService(DisplayManager.class);
        if (displayManager != null) {
            Display defaultDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY);
            if (defaultDisplay != null) {
                cachedBuiltInDisplayRotation = defaultDisplay.getRotation();
                return;
            }
        }
        Display viewDisplay = getDisplay();
        cachedBuiltInDisplayRotation = viewDisplay != null ? viewDisplay.getRotation() : Surface.ROTATION_0;
    }

    private TouchpadRotationMode resolveEffectiveTouchpadRotationMode() {
        TouchpadRotationMode mode = this.touchpadRotationMode;
        int displayRotation = mode == TouchpadRotationMode.AUTO
                ? cachedBuiltInDisplayRotation
                : Surface.ROTATION_0;
        return TouchpadRotationMode.resolveEffectiveMode(mode, displayRotation);
    }

    private static StateListDrawable createTransparentBackground() {
        StateListDrawable stateListDrawable = new StateListDrawable();
        ColorDrawable focusedDrawable = new ColorDrawable(0);
        ColorDrawable defaultDrawable = new ColorDrawable(0);
        stateListDrawable.addState(new int[]{android.R.attr.state_focused}, focusedDrawable);
        stateListDrawable.addState(new int[0], defaultDrawable);
        return stateListDrawable;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        ScreenInfo screenInfo = this.xServer.getEffectiveScreenInfo();
        updateXform(w, h, screenInfo.width, screenInfo.height);
    }

    public void refreshTransform() {
        if (getWidth() <= 0 || getHeight() <= 0) return;
        ScreenInfo screenInfo = this.xServer.getEffectiveScreenInfo();
        updateXform(getWidth(), getHeight(), screenInfo.width, screenInfo.height);
    }

    private void updateXform(int outerWidth, int outerHeight, int innerWidth, int innerHeight) {
        ViewTransformation viewTransformation = new ViewTransformation();
        viewTransformation.update(outerWidth, outerHeight, innerWidth, innerHeight);
        float invAspect = 1.0f / viewTransformation.aspect;
        if (!this.xServer.getRenderer().isFullscreen()) {
            XForm.makeTranslation(this.xform, -viewTransformation.viewOffsetX, -viewTransformation.viewOffsetY);
            XForm.scale(this.xform, invAspect, invAspect);
        } else {
            XForm.makeScale(this.xform, invAspect, invAspect);
        }
    }

    private class Finger {
        private int lastX;
        private int lastY;
        private final int startX;
        private final int startY;
        private final long touchTime;
        private int x;
        private int y;

        public Finger(float x, float y) {
            float[] transformedPoint = XForm.transformPoint(TouchpadView.this.xform, x, y);
            this.x = this.startX = this.lastX = (int)transformedPoint[0];
            this.y = this.startY = this.lastY = (int)transformedPoint[1];
            touchTime = System.currentTimeMillis();
        }

        public void update(float x, float y) {
            this.lastX = this.x;
            this.lastY = this.y;
            float[] transformedPoint = XForm.transformPoint(TouchpadView.this.xform, x, y);
            this.x = (int)transformedPoint[0];
            this.y = (int)transformedPoint[1];
        }

        public int deltaX() {
            float dx = (this.x - this.lastX) * TouchpadView.this.sensitivity;
            if (Math.abs(dx) > CURSOR_ACCELERATION_THRESHOLD) dx *= CURSOR_ACCELERATION;
            return Mathf.roundPoint(dx);
        }

        public int deltaY() {
            float dy = (this.y - this.lastY) * TouchpadView.this.sensitivity;
            if (Math.abs(dy) > CURSOR_ACCELERATION_THRESHOLD) dy *= CURSOR_ACCELERATION;
            return Mathf.roundPoint(dy);
        }

        public boolean isTap() {
            return (System.currentTimeMillis() - touchTime) < MAX_TAP_MILLISECONDS && travelDistance() < MAX_TAP_TRAVEL_DISTANCE;
        }

        public float travelDistance() {
            return (float) Math.hypot(this.x - this.startX, this.y - this.startY);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        boolean isStylus = isEventTriggeredByStylus(event);
        if (touchscreenMouseDisabled
                && !isStylus
                && !event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            return true; // consume without generating mouse events
        }
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) hasAbsoluteMousePosition = false;
        if (isStylus) {
            return handleStylusEvent(event);
        } else if (isTouchscreenMode) {
            return handleTouchscreenEvent(event);
        } else {
            return handleTouchpadEvent(event);
        }
    }

    @Override
    public boolean onHoverEvent(MotionEvent event) {
        if (isEventTriggeredByStylus(event)) {
            return handleStylusHoverEvent(event);
        }
        return super.onHoverEvent(event);
    }

    private boolean handleStylusHoverEvent(MotionEvent event) {
        if (xServer.isRelativeMouseMovement()) return false;

        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_HOVER_ENTER:
                hasAbsoluteMousePosition = false;
                Timber.tag("StylusEvent").d("Hover Enter");
            case MotionEvent.ACTION_HOVER_MOVE:
                Timber.tag("StylusEvent").d("Hover Move: (" + event.getX() + ", " + event.getY() + ")");
                handleStylusMove(event);
                break;
            case MotionEvent.ACTION_HOVER_EXIT:
                Timber.tag("StylusEvent").d("Hover Exit");
                break;
            default:
                return false;
        }
        return true;
    }

    private boolean handleStylusEvent(MotionEvent event) {
        int action = event.getActionMasked();

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                if (isStylusButtonPressed(event)) {
                    handleStylusRightClick(event);
                } else {
                    handleStylusLeftClick(event);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                handleStylusMove(event);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                handleStylusUp(event);
                break;
        }

        return true;
    }

    private static boolean isEventTriggeredByStylus(MotionEvent event) {
        int toolType = event.getToolType(0);
        return toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER;
    }

    private static boolean isStylusButtonPressed(MotionEvent event) {
        int buttonState = event.getButtonState();
        boolean stylusButtonPressed = (buttonState & (MotionEvent.BUTTON_STYLUS_PRIMARY
                | MotionEvent.BUTTON_STYLUS_SECONDARY
                | MotionEvent.BUTTON_SECONDARY
        )) != 0;
        boolean toolSetToEraser = event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER;
        return stylusButtonPressed || toolSetToEraser;
    }

    private void handleStylusLeftClick(MotionEvent event) {
        handleStylusMove(event);
        xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT);
    }

    private void handleStylusRightClick(MotionEvent event) {
        handleStylusMove(event);
        xServer.injectPointerButtonPress(Pointer.Button.BUTTON_RIGHT);
    }

    private void handleStylusMove(MotionEvent event) {
        float[] transformedPoint = XForm.transformPoint(xform, event.getX(), event.getY());
        moveAbsoluteMouse((int) transformedPoint[0], (int) transformedPoint[1]);
    }

    private void handleStylusUp(MotionEvent event) {
        xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
        xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_RIGHT);
    }

    private static float rotateCoordX(float rawX, float rawY, TouchpadRotationMode mode) {
        return mode != TouchpadRotationMode.OFF ? TouchpadRotationMode.rotateX(rawX, rawY, mode) : rawX;
    }

    private static float rotateCoordY(float rawX, float rawY, TouchpadRotationMode mode) {
        return mode != TouchpadRotationMode.OFF ? TouchpadRotationMode.rotateY(rawX, rawY, mode) : rawY;
    }

    private boolean handleTouchpadEvent(MotionEvent event) {
        return handleTouchpadEvent(event, false, TouchpadRotationMode.OFF);
    }

    private boolean handleTouchpadEvent(
            MotionEvent event,
            boolean fromCapturedTouchpad,
            TouchpadRotationMode effectiveRotation
    ) {
        int actionMasked = event.getActionMasked();
        if (fromCapturedTouchpad && suppressResidualCapturedStroke) {
            if (actionMasked == MotionEvent.ACTION_DOWN) {
                activeLegacyCapturedMouseStroke = false;
                suppressResidualCapturedStroke = false;
            } else {
                if (actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL) {
                    activeLegacyCapturedMouseStroke = false;
                    suppressResidualCapturedStroke = false;
                }
                return true;
            }
        }
        if (fromCapturedTouchpad && activeLegacyCapturedMouseStroke) {
            if (actionMasked == MotionEvent.ACTION_DOWN) {
                activeLegacyCapturedMouseStroke = false;
            } else if (actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL) {
                activeLegacyCapturedMouseStroke = false;
                return true;
            } else if (actionMasked == MotionEvent.ACTION_POINTER_DOWN
                    || actionMasked == MotionEvent.ACTION_POINTER_UP) {
                return true;
            }
        }
        if (actionMasked == MotionEvent.ACTION_CANCEL) {
            cancelTouchInput();
            if (fromCapturedTouchpad) {
                activeLegacyCapturedMouseStroke = false;
                suppressResidualCapturedStroke = false;
            }
            return true;
        }

        int actionIndex = event.getActionIndex();
        int pointerId = event.getPointerId(actionIndex);
        if (pointerId >= MAX_FINGERS) return true;

        if (numFingers > 0 && activeCapturedTouchpadStream != fromCapturedTouchpad) {
            cancelTouchInput();
        }

        switch (actionMasked) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                TouchpadRotationMode downStrokeMode = (numFingers > 0 && activeCapturedTouchpadStream)
                        ? streamCapturedRotationMode
                        : (fromCapturedTouchpad ? effectiveRotation : TouchpadRotationMode.OFF);
                if (downStrokeMode == TouchpadRotationMode.OFF && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
                    if (fromCapturedTouchpad && actionMasked == MotionEvent.ACTION_DOWN) {
                        activeLegacyCapturedMouseStroke = true;
                    }
                    return true;
                }
                if (numFingers == 0) {
                    activeCapturedTouchpadStream = fromCapturedTouchpad;
                    streamCapturedRotationMode = downStrokeMode;
                }
                TouchpadRotationMode strokeMode = activeCapturedTouchpadStream
                        ? streamCapturedRotationMode
                        : TouchpadRotationMode.OFF;
                boolean rotateCoords = strokeMode != TouchpadRotationMode.OFF;
                scrollAccumY = 0;
                scrolling = false;
                suppressNextLeftTap = false;
                float downRawX = event.getX(actionIndex);
                float downRawY = event.getY(actionIndex);
                float downX = rotateCoordX(downRawX, downRawY, strokeMode);
                float downY = rotateCoordY(downRawX, downRawY, strokeMode);
                if (fingers[pointerId] == null) {
                    numFingers++;
                }
                fingers[pointerId] = new Finger(downX, downY);
                if (simTouchScreen && !rotateCoords) {
                    if (pointerId == 0) {
                        continueClick = true;
                        if (Math.hypot(fingers[0].x - lastTouchedPosX, fingers[0].y - lastTouchedPosY) * resolutionScale > EFFECTIVE_TOUCH_DISTANCE) {
                            lastTouchedPosX = fingers[0].x;
                            lastTouchedPosY = fingers[0].y;
                        }
                        scheduleSimulatedTouchPress();
                    } else if (pointerId == 1) {
                        // When put a finger on InputControl, such as a button.
                        // The pointerId that TouchPadView got won't increase from 1, so map 1 as 0 here.
                        if (numFingers < 2) {
                            continueClick = true;
                            if (Math.hypot(fingers[1].x - lastTouchedPosX, fingers[1].y - lastTouchedPosY) * resolutionScale > EFFECTIVE_TOUCH_DISTANCE) {
                                lastTouchedPosX = fingers[1].x;
                                lastTouchedPosY = fingers[1].y;
                            }
                            scheduleSimulatedTouchPress();
                        } else
                            continueClick = System.currentTimeMillis() - fingers[0].touchTime > CLICK_DELAYED_TIME;
                    }
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                TouchpadRotationMode strokeMode = activeCapturedTouchpadStream
                        ? streamCapturedRotationMode
                        : TouchpadRotationMode.OFF;
                if (strokeMode == TouchpadRotationMode.OFF && event.isFromSource(InputDevice.SOURCE_MOUSE)) {
                    float[] transformedPoint = XForm.transformPoint(xform, event.getX(), event.getY());
                    moveCursorTo((int) transformedPoint[0], (int) transformedPoint[1]);
                } else {
                    for (byte i = 0; i < MAX_FINGERS; i++) {
                        if (fingers[i] != null) {
                            int pointerIndex = event.findPointerIndex(i);
                            if (pointerIndex >= 0) {
                                float moveRawX = event.getX(pointerIndex);
                                float moveRawY = event.getY(pointerIndex);
                                float moveX = rotateCoordX(moveRawX, moveRawY, strokeMode);
                                float moveY = rotateCoordY(moveRawX, moveRawY, strokeMode);
                                fingers[i].update(moveX, moveY);
                                handleFingerMove(fingers[i]);
                            } else {
                                handleFingerUp(fingers[i]);
                                fingers[i] = null;
                                numFingers--;
                                if (numFingers == 0) {
                                    activeCapturedTouchpadStream = false;
                                    streamCapturedRotationMode = TouchpadRotationMode.OFF;
                                    cancelSimulatedTouchPress();
                                }
                            }
                        }
                    }
                }
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                if (fingers[pointerId] != null) {
                    TouchpadRotationMode strokeMode = activeCapturedTouchpadStream
                            ? streamCapturedRotationMode
                            : TouchpadRotationMode.OFF;
                    float upRawX = event.getX(actionIndex);
                    float upRawY = event.getY(actionIndex);
                    float upX = rotateCoordX(upRawX, upRawY, strokeMode);
                    float upY = rotateCoordY(upRawX, upRawY, strokeMode);
                    fingers[pointerId].update(upX, upY);
                    handleFingerUp(fingers[pointerId]);
                    fingers[pointerId] = null;
                    numFingers--;
                    if (numFingers == 0) {
                        activeCapturedTouchpadStream = false;
                        streamCapturedRotationMode = TouchpadRotationMode.OFF;
                        cancelSimulatedTouchPress();
                    }
                }
                break;
            }
        }

        return true;
    }

    void cancelTouchInput() {
        if (activeCapturedTouchpadStream
                && streamCapturedRotationMode != TouchpadRotationMode.OFF
                && numFingers > 0) {
            suppressResidualCapturedStroke = true;
        }
        hasAbsoluteMousePosition = false;
        activeCapturedTouchpadStream = false;
        streamCapturedRotationMode = TouchpadRotationMode.OFF;
        cancelSimulatedTouchPress();
        cancelPointerButtonLeft(fingerPointerButtonLeft);
        cancelPointerButtonRight(fingerPointerButtonRight);
        for (byte i = 0; i < MAX_FINGERS; i++) {
            fingers[i] = null;
        }
        numFingers = 0;
        scrollAccumY = 0;
        scrolling = false;
        suppressNextLeftTap = false;
        handleTsCancel();
    }

    private void cancelSimulatedTouchPress() {
        continueClick = false;
        if (simulatedTouchPressRunnable != null) {
            removeCallbacks(simulatedTouchPressRunnable);
            simulatedTouchPressRunnable = null;
        }
        if (simulatedTouchButtonDown) {
            if (xServer.pointer.isButtonPressed(Pointer.Button.BUTTON_LEFT)) {
                xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
            }
            simulatedTouchButtonDown = false;
        }
    }

    private void scheduleSimulatedTouchPress() {
        if (simulatedTouchPressRunnable != null) {
            removeCallbacks(simulatedTouchPressRunnable);
        }
        simulatedTouchPressRunnable = new Runnable() {
            @Override
            public void run() {
                if (simulatedTouchPressRunnable != this) return;
                simulatedTouchPressRunnable = null;
                if (continueClick) {
                    moveAbsoluteMouse(lastTouchedPosX, lastTouchedPosY);
                    xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT);
                    simulatedTouchButtonDown = true;
                }
            }
        };
        postDelayed(simulatedTouchPressRunnable, CLICK_DELAYED_TIME);
    }

    private void cancelPointerButtonLeft(Finger finger) {
        if (finger == null || finger != fingerPointerButtonLeft) return;
        fingerPointerButtonLeft = null;
        if (xServer.isRelativeMouseMovement()) {
            xServer.getWinHandler().mouseEvent(MouseEventFlags.LEFTUP, 0, 0, 0);
        }
        else if (xServer.pointer.isButtonPressed(Pointer.Button.BUTTON_LEFT)) {
            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
        }
    }

    private void cancelPointerButtonRight(Finger finger) {
        if (finger == null || finger != fingerPointerButtonRight) return;
        fingerPointerButtonRight = null;
        if (xServer.isRelativeMouseMovement()) {
            xServer.getWinHandler().mouseEvent(MouseEventFlags.RIGHTUP, 0, 0, 0);
        }
        else if (xServer.pointer.isButtonPressed(Pointer.Button.BUTTON_RIGHT)) {
            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_RIGHT);
        }
    }

    private boolean handleTouchscreenEvent(MotionEvent event) {
        // gestureConfig is guaranteed non-null (initialized at construction, setter enforces non-null)
        return handleGestureTouchscreenEvent(event);
    }

    private boolean handleLegacyTouchscreenEvent(MotionEvent event) {
        // Original GameNative touchscreen handling (unused; kept for reference)
        int action = event.getActionMasked();

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                handleTouchDown(event);
                break;
            case MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() == 2) {
                    handleTwoFingerScroll(event);
                } else {
                    handleTouchMove(event);
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                if (event.getPointerCount() == 2) {
                    handleTwoFingerTap(event);
                } else {
                    handleTouchUp(event);
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                if (xServer.isRelativeMouseMovement()) {
                    xServer.getWinHandler().mouseEvent(MouseEventFlags.LEFTUP, 0, 0, 0);
                    xServer.getWinHandler().mouseEvent(MouseEventFlags.RIGHTUP, 0, 0, 0);
                }
                else {
                    xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
                    xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_RIGHT);
                }
                break;
        }
        return true;
    }

    // Original GameNative touchscreen handler methods
    private void handleTouchDown(MotionEvent event) {
        float[] transformedPoint = XForm.transformPoint(xform, event.getX(), event.getY());
        moveCursorTo((int) transformedPoint[0], (int) transformedPoint[1]);

        // Handle long press for right click (or use a dedicated method to detect long press)
        if (event.getPointerCount() == 1) {
            if (xServer.isRelativeMouseMovement())
                xServer.getWinHandler().mouseEvent(MouseEventFlags.LEFTDOWN, 0, 0, 0);
            else {
                pressExecuted = false;
                delayedPress = () -> {
                    pressExecuted = true;
                    xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT);
                };
                postDelayed(delayedPress, CLICK_DELAYED_TIME);
            }
        }
    }

    private void handleTouchMove(MotionEvent event) {
        float[] transformedPoint = XForm.transformPoint(xform, event.getX(), event.getY());
        moveCursorTo((int) transformedPoint[0], (int) transformedPoint[1]);
    }

    private void handleTouchUp(MotionEvent event) {
        if (xServer.isRelativeMouseMovement())
            xServer.getWinHandler().mouseEvent(MouseEventFlags.LEFTUP, 0, 0, 0);
        else {
            if (pressExecuted) {
                // press already happened → release immediately
                xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
            } else {
                // finger lifted *before* the press fires
                // queue a release to run just after the pending press
                postDelayed(() -> xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT), CLICK_DELAYED_TIME);
            }
        }
    }

    private void handleTwoFingerScroll(MotionEvent event) {
        float scrollDistance = event.getY(0) - event.getY(1);
        if (Math.abs(scrollDistance) > 10) {
            if (scrollDistance > 0) {
                xServer.injectPointerButtonPress(Pointer.Button.BUTTON_SCROLL_UP);
                xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_SCROLL_UP);
            } else {
                xServer.injectPointerButtonPress(Pointer.Button.BUTTON_SCROLL_DOWN);
                xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_SCROLL_DOWN);
            }
        }
    }

    private void handleTwoFingerTap(MotionEvent event) {
        if (event.getPointerCount() == 2) {
            if (xServer.isRelativeMouseMovement()) {
                xServer.getWinHandler().mouseEvent(MouseEventFlags.RIGHTDOWN, 0, 0, 0);
                xServer.getWinHandler().mouseEvent(MouseEventFlags.RIGHTUP, 0, 0, 0);
            }
            else {
                xServer.injectPointerButtonPress(Pointer.Button.BUTTON_RIGHT);
                xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_RIGHT);
            }
        }
    }

    // Gesture-aware touchscreen handling (delegates to Ts* methods)
    // Uses gestureOwnedPointerIds to track which pointer IDs belong to the gesture
    // system vs on-screen controls, preventing conflicts when e.g. d-pad + screen tap.
    private boolean handleGestureTouchscreenEvent(MotionEvent event) {
        int action = event.getActionMasked();
        int actionIndex = event.getActionIndex();
        int pointerId = event.getPointerId(actionIndex);

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                // First pointer overall — gesture system claims it
                gestureOwnedPointerIds.clear();
                gestureOwnedPointerIds.add(pointerId);
                gestureFingerCount = 1;
                handleTsDown(event, actionIndex);
                break;

            case MotionEvent.ACTION_POINTER_DOWN:
                // New pointer arrived — gesture system claims it
                if (!gestureOwnedPointerIds.contains(pointerId)) {
                    gestureOwnedPointerIds.add(pointerId);
                    gestureFingerCount++;
                }
                if (gestureFingerCount == 1) {
                    // First gesture finger (controls own earlier pointers)
                    handleTsDown(event, actionIndex);
                } else if (gestureFingerCount == 2) {
                    handleTsPointerDown(event);
                } else if (gestureFingerCount == 3) {
                    handleTsThreeFingerDown(event);
                }
                break;

            case MotionEvent.ACTION_MOVE:
                if (gestureFingerCount >= 3) {
                    handleTsThreeFingerMove(event);
                } else if (gestureFingerCount >= 2) {
                    handleTsTwoFingerMove(event);
                } else if (gestureFingerCount == 1 && !gestureOwnedPointerIds.isEmpty()) {
                    int idx = event.findPointerIndex(gestureOwnedPointerIds.get(0));
                    if (idx >= 0) handleTsMove(event, idx);
                }
                break;

            case MotionEvent.ACTION_POINTER_UP:
                if (gestureOwnedPointerIds.contains(pointerId)) {
                    int prevCount = gestureFingerCount;
                    gestureOwnedPointerIds.remove(Integer.valueOf(pointerId));
                    gestureFingerCount = Math.max(0, gestureFingerCount - 1);
                    if (prevCount == 3 && gestureFingerCount == 2) {
                        // Three-finger gesture ending
                        handleTsThreeFingerUp(event);
                    } else if (prevCount == 2 && gestureFingerCount == 1) {
                        // Two-finger gesture ending (2→1)
                        handleTsPointerUp(event);
                    } else if (prevCount >= 4) {
                        // 4→3 (and any higher transition): no-op so the active
                        // 3-finger gesture is not torn down by two-finger cleanup.
                    } else if (prevCount >= 1 && gestureFingerCount == 0) {
                        // Last gesture finger lifted while controls still hold pointers
                        handleTsUp(event, actionIndex);
                    }
                }
                break;

            case MotionEvent.ACTION_UP:
                if (gestureOwnedPointerIds.contains(pointerId)) {
                    int prevCount = gestureFingerCount;
                    gestureOwnedPointerIds.remove(Integer.valueOf(pointerId));
                    gestureFingerCount = Math.max(0, gestureFingerCount - 1);
                    // Clean up multi-finger state if needed, routing by previous
                    // gesture mode so a 3-finger gesture isn't ended via the
                    // two-finger cleanup path.
                    if (prevCount >= 3) {
                        handleTsThreeFingerUp(event);
                    } else if (prevCount == 2) {
                        handleTsPointerUp(event);
                    }
                    handleTsUp(event, actionIndex);
                }
                // ACTION_UP = last pointer overall — full cleanup
                gestureOwnedPointerIds.clear();
                gestureFingerCount = 0;
                break;

            case MotionEvent.ACTION_CANCEL:
                gestureOwnedPointerIds.clear();
                gestureFingerCount = 0;
                handleTsCancel();
                break;
        }
        return true;
    }

    // ── Primary finger down ──────────────────────────────────────────
    private void handleTsDown(MotionEvent event, int actionIndex) {
        flushPendingTapRelease();
        flushPendingHoldClickRelease();
        finishHoldMouseButtonTouch();

        setRadialMenuGesturePoint(event.getX(actionIndex), event.getY(actionIndex));
        float[] pt = XForm.transformPoint(xform, event.getX(actionIndex), event.getY(actionIndex));
        int x = (int) pt[0];
        int y = (int) pt[1];

        longPressTriggered = longPressActionHeld = false;
        doubleTapDetected = false;
        isDragging = false;
        dragButtonPressed = false;
        holdMouseButtonTouchActive = false;
        holdMouseButtonTouchAction = null;
        resetRelativeDragRemainder();
        movedBeyondTapThreshold = false;
        multiFingerGestureUsed = false;
        twoFingerDragging = false;
        twoFingerTapPossible = false;
        twoFingerTapFired = false;
        twoFingerMiddleButtonDown = false;
        twoFingerGestureMode = TWO_FINGER_GESTURE_NONE;
        threeFingerTapPossible = false;
        threeFingerDragging = false;
        threeFingerTapFired = false;
        threeFingerGestureMode = THREE_FINGER_GESTURE_NONE;
        threeFingerHoldTriggered = false;
        accumulatedThreeFingerDelta = 0;

        // Store raw touch coordinates for long-press movement tolerance
        touchDownRawX = event.getX(actionIndex);
        touchDownRawY = event.getY(actionIndex);
        singleFingerLastRawX = touchDownRawX;
        singleFingerLastRawY = touchDownRawY;

        // Move cursor to touch point
        moveCursorTo(x, y);

        if (gestureConfig.getHoldMouseButtonWhileTouchingEnabled()) {
            startHoldMouseButtonTouch(event.getX(actionIndex), event.getY(actionIndex));
            return;
        }

        // Double-tap detection (fixed action: double left click)
        if (gestureConfig.getDoubleTapEnabled()) {
            long now = System.currentTimeMillis();
            float dist = (float) Math.hypot(x - lastTapX, y - lastTapY);
            if ((now - lastTapTime) < gestureConfig.getDoubleTapDelay()
                    && dist < TouchGestureConfig.DOUBLE_TAP_DISTANCE_PX) {
                // Double-tap detected — send two rapid clicks so Windows/Wine
                // reliably recognises the double-click pattern.
                cancelLongPressTimer();
                doubleTapDetected = true;
                injectClick(TouchGestureConfig.ACTION_LEFT_CLICK);
                injectRelease(TouchGestureConfig.ACTION_LEFT_CLICK);
                injectClick(TouchGestureConfig.ACTION_LEFT_CLICK);
                injectRelease(TouchGestureConfig.ACTION_LEFT_CLICK);
                notifyHighlight(event.getX(actionIndex), event.getY(actionIndex));
                notifyGesture("Double-Tap");
                lastTapTime = 0; // reset so triple doesn't fire
                return;
            }
        }

        // Schedule long-press
        if (gestureConfig.getLongPressEnabled()) {
            longPressRunnable = () -> {
                longPressTriggered = true;
                setRadialMenuGesturePoint(touchDownRawX, touchDownRawY);
                longPressActionHeld = injectHoldAction(
                        gestureConfig.getLongPressAction(),
                        gestureConfig.getLongPressMouseBehavior());
                notifyHighlight(touchDownRawX, touchDownRawY);
                notifyGesture("Long Press", true);
            };
            postDelayed(longPressRunnable, gestureConfig.getLongPressDelay());
        }

        // Tap: immediate cursor move (press is deferred to UP for click, or MOVE for drag)
    }

    // ── Second+ finger down ──────────────────────────────────────────
    private void handleTsPointerDown(MotionEvent event) {
        flushPendingHoldClickRelease();
        // Cancel any single-finger long-press.  cancelLongPressTimer only
        // clears the pending runnable; if the long-press has already fired
        // we must also release the held action before we transition into a
        // multi-finger gesture, otherwise the long-press button/key stays
        // down for the rest of the touch sequence.
        if (longPressTriggered) {
            longPressActionHeld = releaseHoldAction(longPressActionHeld, gestureConfig.getLongPressAction());
            longPressTriggered = false;
        }
        finishHoldMouseButtonTouch();
        cancelLongPressTimer();
        cancelDrag();

        if (gestureFingerCount == 2 && gestureOwnedPointerIds.size() >= 2) {
            twoFingerTapPossible = true;
            twoFingerDragging = false;
            twoFingerGestureMode = TWO_FINGER_GESTURE_NONE;
            twoFingerHoldTriggered = twoFingerHoldActionHeld = false;
            accumulatedPinchDelta = 0;
            accumulatedPanDelta = 0;
            twoFingerDownTime = System.currentTimeMillis();
            twoFingerLastMoveTime = twoFingerDownTime;
            twoFingerLockTime = 0;
            reclassifyPinchDelta = 0;
            reclassifyPanDelta = 0;
            int idx0 = event.findPointerIndex(gestureOwnedPointerIds.get(0));
            int idx1 = event.findPointerIndex(gestureOwnedPointerIds.get(1));
            if (idx0 >= 0 && idx1 >= 0) {
                twoFingerLastX0 = event.getX(idx0);
                twoFingerLastY0 = event.getY(idx0);
                twoFingerLastX1 = event.getX(idx1);
                twoFingerLastY1 = event.getY(idx1);
                setRadialMenuGesturePoint(
                        (twoFingerLastX0 + twoFingerLastX1) / 2f,
                        (twoFingerLastY0 + twoFingerLastY1) / 2f);
                pinchLastDistance = (float) Math.hypot(
                        event.getX(idx0) - event.getX(idx1),
                        event.getY(idx0) - event.getY(idx1));
            }
            // Schedule two-finger hold
            if (gestureConfig.getTwoFingerHoldEnabled()) {
                twoFingerHoldRunnable = () -> {
                    twoFingerHoldTriggered = true;
                    twoFingerTapPossible = false;
                    setRadialMenuGesturePoint(
                            (twoFingerLastX0 + twoFingerLastX1) / 2f,
                            (twoFingerLastY0 + twoFingerLastY1) / 2f);
                    twoFingerHoldActionHeld = injectHoldAction(
                            gestureConfig.getTwoFingerHoldAction(),
                            gestureConfig.getTwoFingerHoldMouseBehavior());
                    notifyHighlight((twoFingerLastX0 + twoFingerLastX1) / 2f, (twoFingerLastY0 + twoFingerLastY1) / 2f);
                    notifyGesture("2F Hold", true);
                };
                postDelayed(twoFingerHoldRunnable, gestureConfig.getTwoFingerHoldDelay());
            }
        }
    }

    // ── Single-finger move ───────────────────────────────────────────
    private void handleTsMove(MotionEvent event, int pointerIndex) {
        // After a multi-finger gesture, ignore single-finger movement until all fingers lift
        if (multiFingerGestureUsed) return;

        setRadialMenuGesturePoint(event.getX(pointerIndex), event.getY(pointerIndex));
        float[] pt = XForm.transformPoint(xform, event.getX(pointerIndex), event.getY(pointerIndex));
        int x = (int) pt[0];
        int y = (int) pt[1];

        if (holdMouseButtonTouchActive) {
            float rawX = event.getX(pointerIndex);
            float rawY = event.getY(pointerIndex);
            if (useRelativeMouseDragMovement()) {
                moveCursorByRelativeDelta(rawX - singleFingerLastRawX, rawY - singleFingerLastRawY);
            } else {
                moveCursorTo(x, y);
            }
            singleFingerLastRawX = rawX;
            singleFingerLastRawY = rawY;
            return;
        }

        // If long press already triggered, ignore movement (right-click already sent)
        if (longPressTriggered) return;

        // Measure raw finger travel from initial touch point
        float rawTravel = (float) Math.hypot(event.getX(pointerIndex) - touchDownRawX, event.getY(pointerIndex) - touchDownRawY);

        // Within long-press tolerance: keep cursor at touch-down point, keep timer alive
        if (rawTravel <= LONG_PRESS_MOVE_TOLERANCE) {
            return;
        }

        // Beyond tolerance — cancel long press
        cancelLongPressTimer();
        movedBeyondTapThreshold = true;

        // Detect drag start
        if (!isDragging && gestureConfig.getDragEnabled()) {
            String dragAction = gestureConfig.getDragAction();
            isDragging = true;
            dragButtonPressed = true;
            singleFingerLastRawX = event.getX(pointerIndex);
            singleFingerLastRawY = event.getY(pointerIndex);
            // Send the configured drag press immediately so that a short
            // move followed straight by UP still produces a press+release
            // pair.  A zero-delta performPanAction just presses the button
            // (or is a no-op for the key-pan variants, which press per
            // direction on their next move frame).
            if (isClickDragAction(dragAction)) {
                if (useRelativeMouseDragMovement()) {
                    pressClickDragAction(dragAction);
                } else {
                    performClickDragAt(event.getX(pointerIndex), event.getY(pointerIndex), dragAction);
                }
            } else {
                performPanAction(0f, 0f, dragAction);
            }
            notifyGesture("Drag", true);
            // Non-click pan actions continue with real deltas on the next frame.
            return;
        }

        if (isDragging) {
            String dragAction = gestureConfig.getDragAction();
            if (isClickDragAction(dragAction) && !useRelativeMouseDragMovement()) {
                moveCursorTo(x, y);
                return;
            }

            float rawX = event.getX(pointerIndex);
            float rawY = event.getY(pointerIndex);
            float dx = rawX - singleFingerLastRawX;
            float dy = rawY - singleFingerLastRawY;
            singleFingerLastRawX = rawX;
            singleFingerLastRawY = rawY;
            if (isClickDragAction(dragAction)) {
                performClickDragWithRelativeMovement(dx, dy, dragAction);
            } else {
                performPanAction(dx, dy, dragAction);
            }
            return;
        }

        // Move cursor
        moveCursorTo(x, y);
    }

    // ── Two-finger move (pan / pinch) ────────────────────────────────
    private void handleTsTwoFingerMove(MotionEvent event) {
        if (multiFingerGestureUsed) return;
        // If a two-finger hold has already fired, ignore subsequent jitter so
        // it can't lock into a pan/zoom gesture mid-hold.
        if (twoFingerHoldTriggered) return;
        if (gestureFingerCount < 2 || gestureOwnedPointerIds.size() < 2) return;

        int idx0 = event.findPointerIndex(gestureOwnedPointerIds.get(0));
        int idx1 = event.findPointerIndex(gestureOwnedPointerIds.get(1));
        if (idx0 < 0 || idx1 < 0) return;

        float x0 = event.getX(idx0), y0 = event.getY(idx0);
        float x1 = event.getX(idx1), y1 = event.getY(idx1);

        // Compute per-frame pan and pinch deltas
        float currDist = (float) Math.hypot(x0 - x1, y0 - y1);
        float framePinchDelta = Math.abs(currDist - pinchLastDistance);

        float midX = (x0 + x1) / 2f;
        float midY = (y0 + y1) / 2f;
        setRadialMenuGesturePoint(midX, midY);
        float lastMidX = (twoFingerLastX0 + twoFingerLastX1) / 2f;
        float lastMidY = (twoFingerLastY0 + twoFingerLastY1) / 2f;
        float dx = midX - lastMidX;
        float dy = midY - lastMidY;
        float framePanDelta = (float) Math.hypot(dx, dy);

        long now = System.currentTimeMillis();

        // #1: Settle window — ignore movement during first 120ms after second finger lands
        if (now - twoFingerDownTime < TWO_FINGER_SETTLE_MS) {
            // Still settling — update stored positions but don't accumulate deltas
            twoFingerLastX0 = x0; twoFingerLastY0 = y0;
            twoFingerLastX1 = x1; twoFingerLastY1 = y1;
            pinchLastDistance = currDist;
            return;
        }

        // #2: Velocity tracking for hold-vs-drag gating
        long frameTime = now - twoFingerLastMoveTime;
        twoFingerLastMoveTime = now;
        float velocity = (frameTime > 0) ? framePanDelta / frameTime : 0; // px/ms

        // Accumulate deltas until we have enough movement to decide gesture type
        if (twoFingerGestureMode == TWO_FINGER_GESTURE_NONE) {
            accumulatedPinchDelta += framePinchDelta;
            accumulatedPanDelta += framePanDelta;
            if (accumulatedPinchDelta + accumulatedPanDelta > (float) gestureConfig.getGestureThreshold()) {
                // Enough movement to lock into a gesture — no longer a tap or hold
                twoFingerTapPossible = false;
                cancelTwoFingerHoldTimer();
                // #4: Ratio comparison — pinch must dominate by PINCH_RATIO_THRESHOLD to be zoom
                if (accumulatedPinchDelta > accumulatedPanDelta * PINCH_RATIO_THRESHOLD
                        && gestureConfig.getPinchEnabled()) {
                    twoFingerGestureMode = TWO_FINGER_GESTURE_ZOOM;
                    twoFingerLockTime = now;
                    notifyGesture("Pinch", true);
                // #2: Velocity gating — require minimum velocity to commit to drag
                } else if (velocity >= MIN_DRAG_VELOCITY && gestureConfig.getTwoFingerDragEnabled()) {
                    twoFingerGestureMode = TWO_FINGER_GESTURE_PAN;
                    twoFingerLockTime = now;
                    notifyGesture("2F Drag", true);
                } else if (accumulatedPanDelta >= accumulatedPinchDelta && gestureConfig.getTwoFingerDragEnabled()) {
                    // Fallback: pan is dominant but velocity was too low — still drag
                    twoFingerGestureMode = TWO_FINGER_GESTURE_PAN;
                    twoFingerLockTime = now;
                    notifyGesture("2F Drag", true);
                } else if (gestureConfig.getPinchEnabled()) {
                    twoFingerGestureMode = TWO_FINGER_GESTURE_ZOOM;
                    twoFingerLockTime = now;
                    notifyGesture("Pinch", true);
                } else if (gestureConfig.getTwoFingerDragEnabled()) {
                    twoFingerGestureMode = TWO_FINGER_GESTURE_PAN;
                    twoFingerLockTime = now;
                    notifyGesture("2F Drag", true);
                }
            }
        }

        // #5: Cancel-and-reclassify — within 100ms of lock-in, allow switching
        if (twoFingerGestureMode != TWO_FINGER_GESTURE_NONE && twoFingerLockTime > 0
                && (now - twoFingerLockTime) < RECLASSIFY_WINDOW_MS) {
            reclassifyPinchDelta += framePinchDelta;
            reclassifyPanDelta += framePanDelta;
            float reclassifyTotal = reclassifyPinchDelta + reclassifyPanDelta;
            if (reclassifyTotal > 20f) { // enough post-lock data to reclassify
                boolean shouldBeZoom = reclassifyPinchDelta > reclassifyPanDelta * PINCH_RATIO_THRESHOLD;
                if (shouldBeZoom && twoFingerGestureMode == TWO_FINGER_GESTURE_PAN
                        && gestureConfig.getPinchEnabled()) {
                    twoFingerGestureMode = TWO_FINGER_GESTURE_ZOOM;
                    releasePanKeys();
                    releaseAllDragButtons();
                    notifyGesture("Pinch (reclassified)", true);
                } else if (!shouldBeZoom && twoFingerGestureMode == TWO_FINGER_GESTURE_ZOOM
                        && gestureConfig.getTwoFingerDragEnabled()) {
                    twoFingerGestureMode = TWO_FINGER_GESTURE_PAN;
                    notifyGesture("2F Drag (reclassified)", true);
                }
                twoFingerLockTime = 0; // done reclassifying
                reclassifyPinchDelta = 0;
                reclassifyPanDelta = 0;
            }
        }

        // ── Pinch-to-zoom (only in zoom mode) ───────────────────────
        if (twoFingerGestureMode == TWO_FINGER_GESTURE_ZOOM) {
            float delta = currDist - pinchLastDistance;
            if (Math.abs(delta) > 10f) {
                performZoomAction(delta > 0);
            }
        }
        pinchLastDistance = currDist; // Always update baseline to avoid stale deltas

        // ── Two-finger drag / pan (only in pan mode) ────────────────
        if (twoFingerGestureMode == TWO_FINGER_GESTURE_PAN) {
            String twoFingerDragAction = gestureConfig.getTwoFingerDragAction();
            if (isClickDragAction(twoFingerDragAction)) {
                if (useRelativeMouseDragMovement()) {
                    twoFingerDragging = true;
                    performClickDragWithRelativeMovement(dx, dy, twoFingerDragAction);
                } else {
                    twoFingerDragging = true;
                    performClickDragAt(midX, midY, twoFingerDragAction);
                }
            } else if (Math.abs(dx) > 3f || Math.abs(dy) > 3f) {
                twoFingerDragging = true;
                performPanAction(dx, dy, twoFingerDragAction);
            }
        }

        twoFingerLastX0 = x0;
        twoFingerLastY0 = y0;
        twoFingerLastX1 = x1;
        twoFingerLastY1 = y1;
    }

    // ── Second finger up ─────────────────────────────────────────────
    private void handleTsPointerUp(MotionEvent event) {
        cancelTwoFingerHoldTimer();
        stopGestureRefresh();
        // Two-finger hold release
        if (twoFingerHoldTriggered) {
            twoFingerHoldActionHeld = releaseHoldAction(twoFingerHoldActionHeld, gestureConfig.getTwoFingerHoldAction());
            twoFingerHoldTriggered = false;
        }
        // Two-finger tap detection
        else if (twoFingerTapPossible && !twoFingerDragging && gestureConfig.getTwoFingerTapEnabled()) {
            // Move cursor to midpoint between the two fingers
            float midX = (twoFingerLastX0 + twoFingerLastX1) / 2f;
            float midY = (twoFingerLastY0 + twoFingerLastY1) / 2f;
            float[] pt = XForm.transformPoint(xform, midX, midY);
            moveCursorTo((int) pt[0], (int) pt[1]);
            setRadialMenuGesturePoint(midX, midY);
            injectClick(gestureConfig.getTwoFingerTapAction());
            injectRelease(gestureConfig.getTwoFingerTapAction());
            notifyHighlight(midX, midY);
            notifyGesture("2F Tap");
            twoFingerTapFired = true;
        }
        releasePanKeys();
        releaseAllDragButtons();
        twoFingerDragging = false;
        twoFingerTapPossible = false;
        twoFingerGestureMode = TWO_FINGER_GESTURE_NONE;
        accumulatedPinchDelta = 0;
        accumulatedPanDelta = 0;
        reclassifyPinchDelta = 0;
        reclassifyPanDelta = 0;
        twoFingerLockTime = 0;
        // Suppress single-finger tap/drag when last finger lifts after any 2F gesture
        movedBeyondTapThreshold = true;
        multiFingerGestureUsed = true;
    }

    // ── Primary finger up (tap / end drag) ───────────────────────────
    private void handleTsUp(MotionEvent event, int actionIndex) {
        cancelLongPressTimer();
        stopGestureRefresh();

        if (holdMouseButtonTouchActive) {
            finishHoldMouseButtonTouch();
            return;
        }

        if (longPressTriggered) {
            // Release the long-press action
            longPressActionHeld = releaseHoldAction(longPressActionHeld, gestureConfig.getLongPressAction());
            longPressTriggered = false;
            return;
        }

        // Always record position/time for double-tap detection, even when
        // a micro-drag was triggered by finger jitter.  This ensures the
        // next tap's double-tap check has fresh data.
        float[] pt = XForm.transformPoint(xform, event.getX(actionIndex), event.getY(actionIndex));

        if (isDragging && dragButtonPressed) {
            // End drag (release any held drag buttons/keys)
            releasePanKeys();
            releaseAllDragButtons();
            dragButtonPressed = false;
            isDragging = false;
            // Record for double-tap even though this was a drag
            lastTapTime = System.currentTimeMillis();
            lastTapX = pt[0];
            lastTapY = pt[1];
            return;
        }

        // Double-tap already sent its clicks on DOWN — skip the tap on UP
        if (doubleTapDetected) {
            doubleTapDetected = false;
            return;
        }

        // Two-finger tap already sent its click on POINTER_UP — skip the tap on UP
        if (twoFingerTapFired) {
            twoFingerTapFired = false;
            return;
        }

        // Three-finger tap already sent its click — skip the tap on UP
        if (threeFingerTapFired) {
            threeFingerTapFired = false;
            return;
        }

        // Simple tap — only if finger stayed within tap tolerance
        if (gestureConfig.getTapEnabled() && !movedBeyondTapThreshold) {
            if (delayedPress != null) {
                // If there's a new single tap within 'CLICK_DELAYED_TIME' ms
                // Immediately release the previous down click
                removeCallbacks(delayedPress);
                injectRelease(delayedPressAction);
                delayedPressAction = null;
            }
            String tapAction = gestureConfig.getTapAction();
            moveCursorTo((int) pt[0], (int) pt[1]);
            setRadialMenuGesturePoint(event.getX(actionIndex), event.getY(actionIndex));
            injectClick(tapAction);
            notifyHighlight(event.getX(actionIndex), event.getY(actionIndex));
            notifyGesture("Tap");
            delayedPressAction = tapAction;
            delayedPress = () -> {
                injectRelease(tapAction);
                delayedPressAction = null;
                delayedPress = null;
            };
            postDelayed(delayedPress, CLICK_DELAYED_TIME);
        }

        // Record for double-tap detection (even if tap itself is disabled,
        // so double-tap can still prime from single touch-ups)
        if (!movedBeyondTapThreshold && (gestureConfig.getTapEnabled() || gestureConfig.getDoubleTapEnabled())) {
            lastTapTime = System.currentTimeMillis();
            lastTapX = pt[0];
            lastTapY = pt[1];
        }
        movedBeyondTapThreshold = false;
    }

    // ── Cancel ───────────────────────────────────────────────────────
    private void handleTsCancel() {
        cancelLongPressTimer();
        cancelTwoFingerHoldTimer();
        cancelThreeFingerHoldTimer();
        cancelActionSequences();
        stopGestureRefresh();
        flushPendingHoldClickRelease();
        // A tap's release is normally scheduled via delayedPress so we can
        // fold a rapid re-tap into a single down-up pair.  If we cancel
        // before that runnable fires, the previously-injected tap press
        // would leak.  Flush it synchronously.
        flushPendingTapRelease();
        finishHoldMouseButtonTouch();
        if (dragButtonPressed) {
            releasePanKeys();
            releaseAllDragButtons();
            dragButtonPressed = false;
        }
        if (longPressTriggered) {
            longPressActionHeld = releaseHoldAction(longPressActionHeld, gestureConfig.getLongPressAction());
            longPressTriggered = false;
        }
        if (twoFingerHoldTriggered) {
            twoFingerHoldActionHeld = releaseHoldAction(twoFingerHoldActionHeld, gestureConfig.getTwoFingerHoldAction());
            twoFingerHoldTriggered = false;
        }
        if (threeFingerHoldTriggered) {
            threeFingerHoldActionHeld = releaseHoldAction(threeFingerHoldActionHeld, gestureConfig.getThreeFingerHoldAction());
            threeFingerHoldTriggered = false;
        }
        releasePanKeys();
        releaseAllDragButtons();
        isDragging = false;
        twoFingerDragging = false;
        twoFingerGestureMode = TWO_FINGER_GESTURE_NONE;
        threeFingerDragging = false;
        threeFingerTapPossible = false;
        threeFingerTapFired = false;
        threeFingerGestureMode = THREE_FINGER_GESTURE_NONE;
        longPressTriggered = false;
        longPressActionHeld = twoFingerHoldActionHeld = threeFingerHoldActionHeld = false;
        holdMouseButtonTouchActive = false;
        holdMouseButtonTouchAction = null;
        multiFingerGestureUsed = false;
        movedBeyondTapThreshold = false;
        doubleTapDetected = false;
        gestureOwnedPointerIds.clear();
        gestureFingerCount = 0;
    }

    // ── Three-finger down ───────────────────────────────────────────
    private void handleTsThreeFingerDown(MotionEvent event) {
        flushPendingHoldClickRelease();
        cancelLongPressTimer();
        cancelDrag();
        cancelTwoFingerHoldTimer();
        stopGestureRefresh();
        // If a two-finger hold already injected its action, release it before
        // transitioning so the held button/key doesn't stay down.
        if (twoFingerHoldTriggered) {
            twoFingerHoldActionHeld = releaseHoldAction(twoFingerHoldActionHeld, gestureConfig.getTwoFingerHoldAction());
            twoFingerHoldTriggered = false;
        }
        // Clean up two-finger state
        releasePanKeys();
        releaseAllDragButtons();
        twoFingerDragging = false;
        twoFingerTapPossible = false;
        twoFingerGestureMode = TWO_FINGER_GESTURE_NONE;

        threeFingerTapPossible = true;
        threeFingerDragging = false;
        threeFingerHoldTriggered = threeFingerHoldActionHeld = false;
        threeFingerGestureMode = THREE_FINGER_GESTURE_NONE;
        accumulatedThreeFingerDelta = 0;
        threeFingerDownTime = System.currentTimeMillis();

        // Compute midpoint of three gesture fingers
        if (gestureOwnedPointerIds.size() >= 3) {
            float sumX = 0, sumY = 0;
            int validCount = 0;
            for (int i = 0; i < 3; i++) {
                int idx = event.findPointerIndex(gestureOwnedPointerIds.get(i));
                if (idx >= 0) {
                    sumX += event.getX(idx);
                    sumY += event.getY(idx);
                    validCount++;
                }
            }
            if (validCount < 3) return; // Can't proceed without all 3 pointers
            threeFingerLastMidX = sumX / 3f;
            threeFingerLastMidY = sumY / 3f;
            setRadialMenuGesturePoint(threeFingerLastMidX, threeFingerLastMidY);
        }

        // Schedule three-finger hold
        if (gestureConfig.getThreeFingerHoldEnabled()) {
            threeFingerHoldRunnable = () -> {
                threeFingerHoldTriggered = true;
                threeFingerTapPossible = false;
                setRadialMenuGesturePoint(threeFingerLastMidX, threeFingerLastMidY);
                threeFingerHoldActionHeld = injectHoldAction(
                        gestureConfig.getThreeFingerHoldAction(),
                        gestureConfig.getThreeFingerHoldMouseBehavior());
                notifyHighlight(threeFingerLastMidX, threeFingerLastMidY);
                notifyGesture("3F Hold", true);
            };
            postDelayed(threeFingerHoldRunnable, gestureConfig.getThreeFingerHoldDelay());
        }
    }

    // ── Three-finger move ────────────────────────────────────────────
    private void handleTsThreeFingerMove(MotionEvent event) {
        if (gestureFingerCount < 3 || gestureOwnedPointerIds.size() < 3) return;
        // If a three-finger hold has already fired, ignore subsequent jitter so
        // it can't lock into a pan gesture mid-hold.
        if (threeFingerHoldTriggered) return;

        float sumX = 0, sumY = 0;
        int validCount = 0;
        for (int i = 0; i < 3; i++) {
            int idx = event.findPointerIndex(gestureOwnedPointerIds.get(i));
            if (idx >= 0) {
                sumX += event.getX(idx);
                sumY += event.getY(idx);
                validCount++;
            }
        }
        if (validCount < 3) return;

        float midX = sumX / 3f;
        float midY = sumY / 3f;
        setRadialMenuGesturePoint(midX, midY);
        float dx = midX - threeFingerLastMidX;
        float dy = midY - threeFingerLastMidY;
        float frameDelta = (float) Math.hypot(dx, dy);

        // #1: Settle window — ignore movement during first 50ms after third finger lands
        long now = System.currentTimeMillis();
        if (now - threeFingerDownTime < THREE_FINGER_SETTLE_MS) {
            threeFingerLastMidX = midX;
            threeFingerLastMidY = midY;
            return;
        }

        if (threeFingerGestureMode == THREE_FINGER_GESTURE_NONE) {
            accumulatedThreeFingerDelta += frameDelta;
            if (accumulatedThreeFingerDelta > (float) gestureConfig.getGestureThreshold()) {
                threeFingerTapPossible = false;
                cancelThreeFingerHoldTimer();
                if (gestureConfig.getThreeFingerDragEnabled()) {
                    threeFingerGestureMode = THREE_FINGER_GESTURE_PAN;
                    notifyGesture("3F Drag", true);
                }
            }
        }

        if (threeFingerGestureMode == THREE_FINGER_GESTURE_PAN) {
            // #3: Minimum drag distance - require 3px of per-frame movement for non-click pan actions
            String threeFingerDragAction = gestureConfig.getThreeFingerDragAction();
            if (isClickDragAction(threeFingerDragAction)) {
                if (useRelativeMouseDragMovement()) {
                    threeFingerDragging = true;
                    performClickDragWithRelativeMovement(dx, dy, threeFingerDragAction);
                } else {
                    threeFingerDragging = true;
                    performClickDragAt(midX, midY, threeFingerDragAction);
                }
            } else if (Math.abs(dx) > 3f || Math.abs(dy) > 3f) {
                threeFingerDragging = true;
                performPanAction(dx, dy, threeFingerDragAction);
            }
        }

        threeFingerLastMidX = midX;
        threeFingerLastMidY = midY;
    }

    // ── Three-finger up (3→2 transition) ─────────────────────────────
    private void handleTsThreeFingerUp(MotionEvent event) {
        cancelThreeFingerHoldTimer();
        stopGestureRefresh();

        if (threeFingerHoldTriggered) {
            threeFingerHoldActionHeld = releaseHoldAction(threeFingerHoldActionHeld, gestureConfig.getThreeFingerHoldAction());
            threeFingerHoldTriggered = false;
        } else if (threeFingerTapPossible && !threeFingerDragging
                && gestureConfig.getThreeFingerTapEnabled()) {
            setRadialMenuGesturePoint(threeFingerLastMidX, threeFingerLastMidY);
            injectClick(gestureConfig.getThreeFingerTapAction());
            injectRelease(gestureConfig.getThreeFingerTapAction());
            notifyHighlight(threeFingerLastMidX, threeFingerLastMidY);
            notifyGesture("3F Tap");
            threeFingerTapFired = true;
        }

        releasePanKeys();
        releaseAllDragButtons();
        threeFingerDragging = false;
        threeFingerTapPossible = false;
        threeFingerGestureMode = THREE_FINGER_GESTURE_NONE;
        // Suppress single-finger tap/drag when last finger lifts after any 3F gesture
        movedBeyondTapThreshold = true;
        multiFingerGestureUsed = true;
    }

    // ── Helpers ──────────────────────────────────────────────────────

    private void flushPendingTapRelease() {
        if (delayedPress != null) {
            // If there's a new single tap within 'CLICK_DELAYED_TIME' ms
            // Immediately release the previous down click
            removeCallbacks(delayedPress);
            injectRelease(delayedPressAction);
            delayedPressAction = null;
            delayedPress = null;
        }
    }

    private void flushPendingHoldClickRelease() {
        if (pendingHoldClickRelease != null) {
            removeCallbacks(pendingHoldClickRelease);
            String action = pendingHoldClickReleaseAction;
            pendingHoldClickRelease = null;
            pendingHoldClickReleaseAction = null;
            injectRelease(action);
        }
    }

    private void startHoldMouseButtonTouch(float viewX, float viewY) {
        String action = getHoldMouseButtonTouchAction();
        if (!injectClick(action)) return;
        holdMouseButtonTouchAction = action;
        holdMouseButtonTouchActive = true;
        notifyHighlight(viewX, viewY);
        notifyGesture("Hold Mouse Button", true);
    }

    private void finishHoldMouseButtonTouch() {
        if (!holdMouseButtonTouchActive) return;
        stopGestureRefresh();
        injectRelease(holdMouseButtonTouchAction);
        holdMouseButtonTouchActive = false;
        holdMouseButtonTouchAction = null;
        resetRelativeDragRemainder();
    }

    private String getHoldMouseButtonTouchAction() {
        String action = gestureConfig.getHoldMouseButtonWhileTouchingAction();
        if (TouchGestureConfig.ACTION_RIGHT_CLICK.equals(action)
                || TouchGestureConfig.ACTION_MIDDLE_CLICK.equals(action)) {
            return action;
        }
        return TouchGestureConfig.ACTION_LEFT_CLICK;
    }

    private void cancelLongPressTimer() {
        if (longPressRunnable != null) {
            removeCallbacks(longPressRunnable);
            longPressRunnable = null;
        }
    }

    private void cancelDrag() {
        if (isDragging && dragButtonPressed) {
            releasePanKeys();
            releaseAllDragButtons();
            dragButtonPressed = false;
        }
        isDragging = false;
    }

    private void cancelTwoFingerHoldTimer() {
        if (twoFingerHoldRunnable != null) {
            removeCallbacks(twoFingerHoldRunnable);
            twoFingerHoldRunnable = null;
        }
    }

    private void cancelThreeFingerHoldTimer() {
        if (threeFingerHoldRunnable != null) {
            removeCallbacks(threeFingerHoldRunnable);
            threeFingerHoldRunnable = null;
        }
    }

    private void moveCursorTo(int x, int y) {
        if (xServer.isRelativeMouseMovement()) {
            notifyMouseMovement(x, y);
            xServer.getWinHandler().mouseEvent(MouseEventFlags.MOVE, x, y, 0);
        } else {
            moveAbsoluteMouse(x, y);
        }
    }

    private void moveAbsoluteMouse(int x, int y) {
        // Initial placement is activity; compare subsequent samples to manual input, not the gyro-moved cursor.
        notifyMouseMovement(hasAbsoluteMousePosition ? x - lastAbsoluteMouseX : 1f,
                hasAbsoluteMousePosition ? y - lastAbsoluteMouseY : 0f);
        lastAbsoluteMouseX = x;
        lastAbsoluteMouseY = y;
        hasAbsoluteMousePosition = true;
        xServer.injectPointerMove(x, y);
    }

    private boolean injectClick(String action) {
        if (action == null) return false;
        List<String> parts = TouchGestureConfig.actionParts(action);
        if (parts.size() > 1) {
            if (TouchGestureConfig.isActionSequence(action)) {
                performActionSequence(parts, TouchGestureConfig.actionSequenceDelayMs(action));
                return false;
            }
            boolean held = false;
            for (String part : parts) {
                if (injectClick(part)) held = true;
            }
            return held;
        }
        if (TouchGestureConfig.ACTION_SHOW_KEYBOARD.equals(action)) {
            if (showKeyboardCallback != null) showKeyboardCallback.run();
            notifyGesture("Keyboard");
            return false;
        }
        if (TouchGestureConfig.ACTION_OPEN_RADIAL_MENU.equals(action)) {
            if (openRadialMenuCallback != null) {
                openRadialMenuCallback.onOpenRadialMenu(radialMenuGestureX, radialMenuGestureY);
            }
            notifyGesture("Radial Menu");
            return false;
        }
        if (TouchGestureConfig.ACTION_KEY_TILDE.equals(action)) {
            Binding.KEY_TILDE.inject(xServer, true);
            return true;
        }
        XKeycode keycode = actionToKeycode(action);
        if (keycode != null) {
            xServer.injectKeyPress(keycode);
            return true;
        }
        // Unknown "key_*" actions must not fall through to the default-left-click
        // button path; actionToKeycode logged a warning, just bail.
        if (action.startsWith("key_")) return false;
        Pointer.Button btn = actionToButton(action);
        if (btn != null) {
            if (xServer.isRelativeMouseMovement()) {
                xServer.getWinHandler().mouseEvent(buttonToDownFlag(btn), 0, 0, 0);
            } else {
                xServer.injectPointerButtonPress(btn);
            }
            return true;
        }
        return false;
    }

    private void injectRelease(String action) {
        if (action == null) return;
        if (TouchGestureConfig.isActionSequence(action)) return;
        List<String> parts = TouchGestureConfig.actionParts(action);
        if (parts.size() > 1) {
            for (int i = parts.size() - 1; i >= 0; i--) {
                injectRelease(parts.get(i));
            }
            return;
        }
        if (TouchGestureConfig.ACTION_SHOW_KEYBOARD.equals(action)) {
            return; // One-shot action, no release needed
        }
        if (TouchGestureConfig.ACTION_OPEN_RADIAL_MENU.equals(action)) {
            return; // One-shot action, no release needed
        }
        if (TouchGestureConfig.ACTION_KEY_TILDE.equals(action)) {
            Binding.KEY_TILDE.inject(xServer, false);
            return;
        }
        XKeycode keycode = actionToKeycode(action);
        if (keycode != null) {
            xServer.injectKeyRelease(keycode);
            return;
        }
        // Mirror injectClick: don't release a button for an unknown key_* action.
        if (action.startsWith("key_")) return;
        Pointer.Button btn = actionToButton(action);
        if (btn != null) {
            if (xServer.isRelativeMouseMovement()) {
                xServer.getWinHandler().mouseEvent(buttonToUpFlag(btn), 0, 0, 0);
            } else {
                xServer.injectPointerButtonRelease(btn);
            }
        }
    }

    private boolean injectHoldAction(String action, String mouseBehavior) {
        if (isMouseClickAction(action) && TouchGestureConfig.MOUSE_BEHAVIOR_CLICK.equals(mouseBehavior)) {
            flushPendingHoldClickRelease();
            if (injectClick(action)) {
                pendingHoldClickReleaseAction = action;
                pendingHoldClickRelease = () -> {
                    String pendingAction = pendingHoldClickReleaseAction;
                    pendingHoldClickRelease = null;
                    pendingHoldClickReleaseAction = null;
                    injectRelease(pendingAction);
                };
                postDelayed(pendingHoldClickRelease, CLICK_DELAYED_TIME);
            }
            return false;
        }
        return injectClick(action);
    }

    private boolean releaseHoldAction(boolean held, String action) {
        if (held) injectRelease(action);
        return false;
    }

    private boolean isMouseClickAction(String action) {
        return TouchGestureConfig.containsMouseButtonAction(action);
    }

    private void performActionSequence(List<String> parts, int sequenceDelayMs) {
        final int generation = actionSequenceGeneration;
        final int pressDurationMs = Math.min(SEQUENCE_PRESS_MS, Math.max(1, sequenceDelayMs - 1));
        int delay = 0;
        for (String part : parts) {
            postDelayed(() -> {
                if (generation != actionSequenceGeneration) return;
                if (injectClick(part)) {
                    activeSequenceActions.merge(part, 1, Integer::sum);
                    postDelayed(() -> {
                        if (generation != actionSequenceGeneration) return;
                        releaseSequenceAction(part);
                    }, pressDurationMs);
                }
            }, delay);
            delay += sequenceDelayMs;
        }
    }

    private void releaseSequenceAction(String action) {
        Integer count = activeSequenceActions.get(action);
        if (count == null) return;
        if (count > 1) {
            activeSequenceActions.put(action, count - 1);
            return;
        }
        activeSequenceActions.remove(action);
        injectRelease(action);
    }

    private void cancelActionSequences() {
        actionSequenceGeneration++;
        ArrayList<String> actions = new ArrayList<>(activeSequenceActions.keySet());
        for (int i = actions.size() - 1; i >= 0; i--) {
            injectRelease(actions.get(i));
        }
        activeSequenceActions.clear();
    }

    private XKeycode actionToKeycode(String action) {
        if (action == null || !action.startsWith("key_")) return null;
        String keyName = action.substring(4);
        try {
            return XKeycode.valueOf("KEY_" + keyName);
        } catch (IllegalArgumentException e) {
            // Saved gesture config references a key that no longer exists in XKeycode.
            Log.w("TouchpadView", "Unknown gesture key action: " + action);
            return null;
        }
    }

    private Pointer.Button actionToButton(String action) {
        if (action == null) return Pointer.Button.BUTTON_LEFT;
        switch (action) {
            case TouchGestureConfig.ACTION_RIGHT_CLICK:  return Pointer.Button.BUTTON_RIGHT;
            case TouchGestureConfig.ACTION_MIDDLE_CLICK: return Pointer.Button.BUTTON_MIDDLE;
            default:                                     return Pointer.Button.BUTTON_LEFT;
        }
    }

    private int buttonToDownFlag(Pointer.Button btn) {
        if (btn == Pointer.Button.BUTTON_RIGHT)  return MouseEventFlags.RIGHTDOWN;
        if (btn == Pointer.Button.BUTTON_MIDDLE) return MouseEventFlags.MIDDLEDOWN;
        return MouseEventFlags.LEFTDOWN;
    }

    private int buttonToUpFlag(Pointer.Button btn) {
        if (btn == Pointer.Button.BUTTON_RIGHT)  return MouseEventFlags.RIGHTUP;
        if (btn == Pointer.Button.BUTTON_MIDDLE) return MouseEventFlags.MIDDLEUP;
        return MouseEventFlags.LEFTUP;
    }

    private float twoFingerDistance(MotionEvent event) {
        float dx = event.getX(0) - event.getX(1);
        float dy = event.getY(0) - event.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    private void performZoomAction(boolean zoomIn) {
        String action = gestureConfig.getPinchAction();
        switch (action) {
            case TouchGestureConfig.ZOOM_SCROLL_WHEEL:
                Pointer.Button scrollBtn = zoomIn ? Pointer.Button.BUTTON_SCROLL_UP : Pointer.Button.BUTTON_SCROLL_DOWN;
                xServer.injectPointerButtonPress(scrollBtn);
                xServer.injectPointerButtonRelease(scrollBtn);
                break;
            case TouchGestureConfig.ZOOM_PLUS_MINUS:
                XKeycode key = zoomIn ? XKeycode.KEY_EQUAL : XKeycode.KEY_MINUS;
                xServer.injectKeyPress(key);
                xServer.injectKeyRelease(key);
                break;
            case TouchGestureConfig.ZOOM_PAGE_UP_DOWN:
                XKeycode pgKey = zoomIn ? XKeycode.KEY_PRIOR : XKeycode.KEY_NEXT;
                xServer.injectKeyPress(pgKey);
                xServer.injectKeyRelease(pgKey);
                break;
        }
    }

    private void performPanAction(float dx, float dy, String action) {
        pressPanComboModifiers(action);
        action = TouchGestureConfig.primaryAction(action);
        switch (action) {
            case TouchGestureConfig.PAN_MIDDLE_MOUSE:
                performMiddleMousePan(dx, dy);
                break;
            case TouchGestureConfig.PAN_INVERTED_MIDDLE_MOUSE:
                performMiddleMousePan(-dx, -dy);
                break;
            case TouchGestureConfig.PAN_WASD:
                performKeyPan(dx, dy, XKeycode.KEY_A, XKeycode.KEY_D, XKeycode.KEY_W, XKeycode.KEY_S);
                break;
            case TouchGestureConfig.PAN_INVERTED_WASD:
                performKeyPan(dx, dy, XKeycode.KEY_D, XKeycode.KEY_A, XKeycode.KEY_S, XKeycode.KEY_W);
                break;
            case TouchGestureConfig.PAN_ARROW_KEYS:
                performKeyPan(dx, dy, XKeycode.KEY_LEFT, XKeycode.KEY_RIGHT, XKeycode.KEY_UP, XKeycode.KEY_DOWN);
                break;
            case TouchGestureConfig.PAN_INVERTED_ARROW_KEYS:
                performKeyPan(dx, dy, XKeycode.KEY_RIGHT, XKeycode.KEY_LEFT, XKeycode.KEY_DOWN, XKeycode.KEY_UP);
                break;
            case TouchGestureConfig.PAN_LEFT_CLICK_DRAG:
                performClickDrag(dx, dy, Pointer.Button.BUTTON_LEFT);
                break;
            case TouchGestureConfig.PAN_RIGHT_CLICK_DRAG:
                performClickDrag(dx, dy, Pointer.Button.BUTTON_RIGHT);
                break;
        }
    }

    private boolean isClickDragAction(String action) {
        String primaryAction = TouchGestureConfig.primaryAction(action);
        return TouchGestureConfig.PAN_LEFT_CLICK_DRAG.equals(primaryAction)
                || TouchGestureConfig.PAN_RIGHT_CLICK_DRAG.equals(primaryAction);
    }

    private boolean useRelativeMouseDragMovement() {
        return TouchGestureConfig.MOUSE_DRAG_MOVEMENT_RELATIVE.equals(gestureConfig.getMouseDragMovementMode());
    }

    private Pointer.Button buttonForClickDragAction(String action) {
        return TouchGestureConfig.PAN_RIGHT_CLICK_DRAG.equals(TouchGestureConfig.primaryAction(action))
                ? Pointer.Button.BUTTON_RIGHT : Pointer.Button.BUTTON_LEFT;
    }

    private void performClickDragAt(float rawX, float rawY, String action) {
        pressClickDragAction(action);
        float[] pt = XForm.transformPoint(xform, rawX, rawY);
        moveCursorTo((int) pt[0], (int) pt[1]);
    }

    private void performMiddleMousePan(float dx, float dy) {
        if (!twoFingerMiddleButtonDown) {
            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_MIDDLE);
            twoFingerMiddleButtonDown = true;
        }
        moveCursorByDelta(dx, dy);
    }

    private void performClickDrag(float dx, float dy, Pointer.Button button) {
        pressClickDragButton(button);
        moveCursorByDelta(dx, dy);
    }

    private void performClickDragWithRelativeMovement(float dx, float dy, String action) {
        pressClickDragAction(action);
        moveCursorByRelativeDelta(dx, dy);
    }

    private void pressClickDragAction(String action) {
        pressPanComboModifiers(action);
        pressClickDragButton(buttonForClickDragAction(action));
    }

    private void pressClickDragButton(Pointer.Button button) {
        if (button == Pointer.Button.BUTTON_LEFT && !leftClickDragButtonDown) {
            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT);
            leftClickDragButtonDown = true;
        } else if (button == Pointer.Button.BUTTON_RIGHT && !rightClickDragButtonDown) {
            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_RIGHT);
            rightClickDragButtonDown = true;
        }
    }

    private void moveCursorByRelativeDelta(float dx, float dy) {
        float[] ptOrigin = XForm.transformPoint(xform, 0, 0);
        float[] ptDelta  = XForm.transformPoint(xform, dx, dy);
        float transformedDx = ptDelta[0] - ptOrigin[0];
        float transformedDy = ptDelta[1] - ptOrigin[1];
        notifyMouseMovement(transformedDx, transformedDy);
        int mx;
        int my;
        if (xServer.isMouseDragCompatibilityEnabled()) {
            relativeDragRemainderX += transformedDx;
            relativeDragRemainderY += transformedDy;
            mx = (int) relativeDragRemainderX;
            my = (int) relativeDragRemainderY;
            relativeDragRemainderX -= mx;
            relativeDragRemainderY -= my;
            if (mx == 0 && my == 0) return;
        } else {
            mx = (int) transformedDx;
            my = (int) transformedDy;
        }
        if (xServer.isRelativeMouseMovement()) {
            xServer.getWinHandler().mouseEvent(MouseEventFlags.MOVE, mx, my, 0);
        } else {
            xServer.injectPointerMoveDelta(mx, my);
        }
    }

    private void moveCursorByDelta(float dx, float dy) {
        notifyMouseMovement(dx, dy);
        float[] ptOrigin = XForm.transformPoint(xform, 0, 0);
        float[] ptDelta  = XForm.transformPoint(xform, dx, dy);
        int mx = (int) (ptDelta[0] - ptOrigin[0]);
        int my = (int) (ptDelta[1] - ptOrigin[1]);
        int curX = xServer.pointer.getX();
        int curY = xServer.pointer.getY();
        if (xServer.isRelativeMouseMovement()) {
            xServer.getWinHandler().mouseEvent(MouseEventFlags.MOVE, curX + mx, curY + my, 0);
        } else {
            xServer.injectPointerMove(curX + mx, curY + my);
        }
    }

    private void releaseTwoFingerMiddleButton() {
        if (twoFingerMiddleButtonDown) {
            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_MIDDLE);
            twoFingerMiddleButtonDown = false;
        }
    }

    private void releaseClickDragButtons() {
        if (leftClickDragButtonDown) {
            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
            leftClickDragButtonDown = false;
        }
        if (rightClickDragButtonDown) {
            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_RIGHT);
            rightClickDragButtonDown = false;
        }
    }

    private void releaseAllDragButtons() {
        releaseTwoFingerMiddleButton();
        releaseClickDragButtons();
        resetRelativeDragRemainder();
        releasePanComboModifiers();
    }

    private void resetRelativeDragRemainder() {
        relativeDragRemainderX = 0;
        relativeDragRemainderY = 0;
    }

    private void pressPanComboModifiers(String action) {
        if (TouchGestureConfig.isActionSequence(action)) {
            releasePanComboModifiers();
            return;
        }
        ArrayList<String> parts = new ArrayList<>(TouchGestureConfig.actionParts(action));
        if (parts.size() <= 1) {
            releasePanComboModifiers();
            return;
        }

        ArrayList<String> modifiers = new ArrayList<>(parts);
        modifiers.remove(modifiers.size() - 1);
        if (activePanModifierActions != null && activePanModifierActions.equals(modifiers)) return;

        releasePanComboModifiers();
        activePanModifierActions = modifiers;
        for (String modifier : activePanModifierActions) injectClick(modifier);
    }

    private void releasePanComboModifiers() {
        if (activePanModifierActions == null) return;
        for (int i = activePanModifierActions.size() - 1; i >= 0; i--) {
            injectRelease(activePanModifierActions.get(i));
        }
        activePanModifierActions = null;
    }

    private void performKeyPan(float dx, float dy, XKeycode leftKey, XKeycode rightKey, XKeycode upKey, XKeycode downKey) {
        // When fingers are actively moving, update key states to match the
        // swipe direction.  When fingers stop moving but stay on screen,
        // keep the current keys held — movement continues until finger-up
        // calls releasePanKeys().

        float totalDelta = Math.abs(dx) + Math.abs(dy);
        if (totalDelta < 5f) return; // Fingers stationary, keep current keys

        // --- Significant movement detected: update each axis ---

        // Horizontal: determine desired state from this frame's delta
        boolean wantLeft  = dx < -3f;
        boolean wantRight = dx > 3f;

        if (panKeyLeft && !wantLeft)   { xServer.injectKeyRelease(leftKey);  panKeyLeft = false; }
        if (panKeyRight && !wantRight) { xServer.injectKeyRelease(rightKey); panKeyRight = false; }
        if (wantLeft && !panKeyLeft)   { xServer.injectKeyPress(leftKey);    panKeyLeft = true; panLeftKey = leftKey; }
        if (wantRight && !panKeyRight) { xServer.injectKeyPress(rightKey);   panKeyRight = true; panRightKey = rightKey; }

        // Vertical: determine desired state from this frame's delta
        boolean wantUp   = dy < -3f;
        boolean wantDown = dy > 3f;

        if (panKeyUp && !wantUp)     { xServer.injectKeyRelease(upKey);   panKeyUp = false; }
        if (panKeyDown && !wantDown) { xServer.injectKeyRelease(downKey); panKeyDown = false; }
        if (wantUp && !panKeyUp)     { xServer.injectKeyPress(upKey);     panKeyUp = true; panUpKey = upKey; }
        if (wantDown && !panKeyDown) { xServer.injectKeyPress(downKey);   panKeyDown = true; panDownKey = downKey; }
    }

    private void releasePanKeys() {
        if (panKeyLeft  && panLeftKey  != null) { xServer.injectKeyRelease(panLeftKey);  panKeyLeft = false; }
        if (panKeyRight && panRightKey != null) { xServer.injectKeyRelease(panRightKey); panKeyRight = false; }
        if (panKeyUp    && panUpKey    != null) { xServer.injectKeyRelease(panUpKey);    panKeyUp = false; }
        if (panKeyDown  && panDownKey  != null) { xServer.injectKeyRelease(panDownKey);  panKeyDown = false; }
    }

    private void handleFingerUp(Finger finger1) {
        switch (this.numFingers) {
            case 1:
                if (finger1.isTap() && !suppressNextLeftTap) {
                    boolean capturedRotationActive = this.activeCapturedTouchpadStream
                            && this.streamCapturedRotationMode != TouchpadRotationMode.OFF;
                    if (this.moveCursorToTouchpoint && !capturedRotationActive) {
                        moveAbsoluteMouse(finger1.x, finger1.y);
                    }
                    pressPointerButtonLeft(finger1);
                    break;
                }
                suppressNextLeftTap = false;
                break;
            case 2:
                Finger finger2 = findSecondFinger(finger1);
                if (finger2 != null && finger1.isTap()) {
                    pressPointerButtonRight(finger1);
                    suppressNextLeftTap = true;
                    break;
                }
                break;
            case 4:
                if (this.fourFingersTapCallback != null) {
                    for (byte i = 0; i < 4; i = (byte) (i + 1)) {
                        Finger[] fingerArr = this.fingers;
                        if (fingerArr[i] != null && !fingerArr[i].isTap()) {
                            return;
                    }
                }
                this.fourFingersTapCallback.run();
                break;
            }
            break;
        }
        releasePointerButtonLeft(finger1);
        releasePointerButtonRight(finger1);
    }

    private void handleFingerMove(Finger finger1) {
        byte b;
        if (isEnabled()) {
            boolean skipPointerMove = false;
            Finger finger2 = this.numFingers == 2 ? findSecondFinger(finger1) : null;
            if (finger2 != null) {
                ScreenInfo screenInfo = this.xServer.screenInfo;
                float resolutionScale = 1000.0f / Math.min((int) screenInfo.width, (int) screenInfo.height);
                float currDistance = ((float) Math.hypot(finger1.x - finger2.x, finger1.y - finger2.y)) * resolutionScale;
                if (currDistance < MAX_TWO_FINGERS_SCROLL_DISTANCE) {
                    float f = this.scrollAccumY + (((finger1.y + finger2.y) * 0.5f) - ((finger1.lastY + finger2.lastY) * 0.5f));
                    this.scrollAccumY = f;
                    if (f < -100.0f) {
                        XServer xServer = this.xServer;
                        Pointer.Button button = Pointer.Button.BUTTON_SCROLL_DOWN;
                        xServer.injectPointerButtonPress(button);
                        this.xServer.injectPointerButtonRelease(button);
                        this.scrollAccumY = 0.0f;
                    } else if (f > 100.0f) {
                        XServer xServer2 = this.xServer;
                        Pointer.Button button2 = Pointer.Button.BUTTON_SCROLL_UP;
                        xServer2.injectPointerButtonPress(button2);
                        this.xServer.injectPointerButtonRelease(button2);
                        this.scrollAccumY = 0.0f;
                    }
                    scrolling = true;
                } else if (currDistance >= MAX_TWO_FINGERS_SCROLL_DISTANCE && !this.xServer.pointer.isButtonPressed(Pointer.Button.BUTTON_LEFT) && finger2.travelDistance() < MAX_TAP_TRAVEL_DISTANCE) {
                    pressPointerButtonLeft(finger1);
                    skipPointerMove = true;
                }
            }
            if (!this.scrolling && (b = this.numFingers) <= 2 && !skipPointerMove) {
                boolean capturedRotationActive = this.activeCapturedTouchpadStream
                        && this.streamCapturedRotationMode != TouchpadRotationMode.OFF;
                if (capturedRotationActive || !this.moveCursorToTouchpoint || b != 1) {
                int dx = finger1.deltaX();
                int dy = finger1.deltaY();
                    notifyMouseMovement(dx, dy);
                    WinHandler winHandler = this.xServer.getWinHandler();
                    if (this.xServer.isRelativeMouseMovement()) {
                        winHandler.mouseEvent(MouseEventFlags.MOVE, dx, dy, 0);
                        return;
                    } else {
                        this.xServer.injectPointerMoveDelta(dx, dy);
                        return;
                    }
                }
                moveAbsoluteMouse(finger1.x, finger1.y);
            }
        }
    }

    private Finger findSecondFinger(Finger finger) {
        for (byte i = 0; i < MAX_FINGERS; i++) {
            Finger[] fingerArr = this.fingers;
            if (fingerArr[i] != null && fingerArr[i] != finger) {
                return fingerArr[i];
            }
        }
        return null;
    }

    private void pressPointerButtonLeft(Finger finger) {
        if (isEnabled() && this.pointerButtonLeftEnabled) {
            // Relative mouse movement support
            if (this.xServer.isRelativeMouseMovement()) {
                this.xServer.getWinHandler().mouseEvent(MouseEventFlags.LEFTDOWN, 0, 0, 0);
                this.fingerPointerButtonLeft = finger;
                return;
            }
            Pointer pointer = this.xServer.pointer;
            Pointer.Button button = Pointer.Button.BUTTON_LEFT;
            if (pointer.isButtonPressed(button)) {
                this.xServer.injectPointerButtonRelease(button);
                simulatedTouchButtonDown = false;
            }
            this.xServer.injectPointerButtonPress(button);
            this.fingerPointerButtonLeft = finger;
        }
    }

    private void pressPointerButtonRight(Finger finger) {
        if (isEnabled() && this.pointerButtonRightEnabled) {
            // Relative mouse movement support
            if (this.xServer.isRelativeMouseMovement()) {
                this.xServer.getWinHandler().mouseEvent(MouseEventFlags.RIGHTDOWN, 0, 0, 0);
                this.fingerPointerButtonRight = finger;
                return;
            }
            Pointer pointer = this.xServer.pointer;
            Pointer.Button button = Pointer.Button.BUTTON_RIGHT;
            if (pointer.isButtonPressed(button)) {
                this.xServer.injectPointerButtonRelease(button);
            }
            this.xServer.injectPointerButtonPress(button);
            this.fingerPointerButtonRight = finger;
        }
    }

    private void releasePointerButtonLeft(Finger finger) {
        if (!isEnabled() || !this.pointerButtonLeftEnabled || finger != this.fingerPointerButtonLeft) return;
        final Finger capturedFinger = this.fingerPointerButtonLeft;
        // Relative mouse movement support
        if (this.xServer.isRelativeMouseMovement()) {
            postDelayed(() -> {
                if (fingerPointerButtonLeft != capturedFinger) return;
                xServer.getWinHandler().mouseEvent(MouseEventFlags.LEFTUP, 0, 0, 0);
                fingerPointerButtonLeft = null;
            }, 30);
        } else {
            postDelayed(() -> {
                if (fingerPointerButtonLeft != capturedFinger) return;
                if (xServer.pointer.isButtonPressed(Pointer.Button.BUTTON_LEFT)) {
                    xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
                }
                fingerPointerButtonLeft = null;
            }, 30);
        }
    }

    private void releasePointerButtonRight(Finger finger) {
        if (!isEnabled() || !this.pointerButtonRightEnabled || finger != this.fingerPointerButtonRight) return;
        final Finger capturedFinger = this.fingerPointerButtonRight;
        // Relative mouse movement support
        if (this.xServer.isRelativeMouseMovement()) {
            postDelayed(() -> {
                if (fingerPointerButtonRight != capturedFinger) return;
                xServer.getWinHandler().mouseEvent(MouseEventFlags.RIGHTUP, 0, 0, 0);
                fingerPointerButtonRight = null;
            }, 30);
        } else {
            postDelayed(() -> {
                if (fingerPointerButtonRight != capturedFinger) return;
                if (xServer.pointer.isButtonPressed(Pointer.Button.BUTTON_RIGHT)) {
                    xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_RIGHT);
                }
                fingerPointerButtonRight = null;
            }, 30);
        }
    }

    public void setSensitivity(float sensitivity) {
        this.sensitivity = sensitivity;
    }

    public void setPointerButtonLeftEnabled(boolean pointerButtonLeftEnabled) {
        this.pointerButtonLeftEnabled = pointerButtonLeftEnabled;
    }

    public void setPointerButtonRightEnabled(boolean pointerButtonRightEnabled) {
        this.pointerButtonRightEnabled = pointerButtonRightEnabled;
    }

    public void setFourFingersTapCallback(Runnable fourFingersTapCallback) {
        this.fourFingersTapCallback = fourFingersTapCallback;
    }

    public void setMoveCursorToTouchpoint(boolean moveCursorToTouchpoint) {
        this.moveCursorToTouchpoint = moveCursorToTouchpoint;
    }

    /**
     * Moves the pointer for a drag owned by an on-screen look-through button.
     * This deliberately bypasses tap, hold, scroll, pinch, and multi-finger recognition.
     */
    public void movePointerFromLookThrough(float deltaX, float deltaY) {
        if (touchscreenMouseDisabled) return;

        float[] delta = computeDeltaPoint(0, 0, deltaX, deltaY);
        float moveX = delta[0] * sensitivity;
        float moveY = delta[1] * sensitivity;
        if (Math.abs(moveX) > CURSOR_ACCELERATION_THRESHOLD) moveX *= CURSOR_ACCELERATION;
        if (Math.abs(moveY) > CURSOR_ACCELERATION_THRESHOLD) moveY *= CURSOR_ACCELERATION;

        notifyMouseMovement(moveX, moveY);

        int dx = Mathf.roundPoint(moveX);
        int dy = Mathf.roundPoint(moveY);
        if (xServer.isRelativeMouseMovement()) {
            xServer.getWinHandler().mouseEvent(MouseEventFlags.MOVE, dx, dy, 0);
        } else {
            xServer.injectPointerMoveDelta(dx, dy);
        }
    }

    public boolean onExternalMouseEvent(MotionEvent event) {
        boolean handled = false;
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            int actionButton = event.getActionButton();
            switch (event.getAction()) {
                case MotionEvent.ACTION_BUTTON_PRESS:
                    if (actionButton == MotionEvent.BUTTON_PRIMARY) {
                        if (xServer.isRelativeMouseMovement())
                            xServer.getWinHandler().mouseEvent(MouseEventFlags.LEFTDOWN, 0, 0, 0);
                        else
                            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT);
                    } else if (actionButton == MotionEvent.BUTTON_SECONDARY) {
                        if (xServer.isRelativeMouseMovement())
                            xServer.getWinHandler().mouseEvent(MouseEventFlags.RIGHTDOWN, 0, 0, 0);
                        else
                            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_RIGHT);
                    } else if (actionButton == MotionEvent.BUTTON_TERTIARY) {
                        if (xServer.isRelativeMouseMovement())
                            xServer.getWinHandler().mouseEvent(MouseEventFlags.MIDDLEDOWN, 0, 0, 0);
                        else
                            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_MIDDLE);
                    }
                    handled = true;
                    break;
                case MotionEvent.ACTION_BUTTON_RELEASE:
                    if (actionButton == MotionEvent.BUTTON_PRIMARY) {
                        if (xServer.isRelativeMouseMovement())
                            xServer.getWinHandler().mouseEvent(MouseEventFlags.LEFTUP, 0, 0, 0);
                        else
                            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
                    } else if (actionButton == MotionEvent.BUTTON_SECONDARY) {
                        if (xServer.isRelativeMouseMovement())
                            xServer.getWinHandler().mouseEvent(MouseEventFlags.RIGHTUP, 0, 0, 0);
                        else
                            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_RIGHT);
                    } else if (actionButton == MotionEvent.BUTTON_TERTIARY) {
                        if (xServer.isRelativeMouseMovement())
                            xServer.getWinHandler().mouseEvent(MouseEventFlags.MIDDLEUP, 0, 0, 0);
                        else
                            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_MIDDLE);
                    }
                    handled = true;
                    break;
                case MotionEvent.ACTION_SCROLL:
                    float scrollY = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
                    if (scrollY <= -1.0f) {
                        if (xServer.isRelativeMouseMovement())
                            xServer.getWinHandler().mouseEvent(MouseEventFlags.WHEEL, 0, 0, (int)scrollY);
                        else {
                            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_SCROLL_DOWN);
                            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_SCROLL_DOWN);
                        }
                    } else if (scrollY >= 1.0f) {
                        if (xServer.isRelativeMouseMovement())
                            xServer.getWinHandler().mouseEvent(MouseEventFlags.WHEEL, 0, 0,(int)scrollY);
                        else {
                            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_SCROLL_UP);
                            xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_SCROLL_UP);
                        }
                    }
                    handled = true;
                    break;
            }
        }
        return handled;
    }

    public float[] computeDeltaPoint(float lastX, float lastY, float x, float y) {
        float[] result = {0, 0};
        XForm.transformPoint(this.xform, lastX, lastY, result);
        float lastX2 = result[0];
        float lastY2 = result[1];
        XForm.transformPoint(this.xform, x, y, result);
        float x2 = result[0];
        float y2 = result[1];
        result[0] = x2 - lastX2;
        result[1] = y2 - lastY2;
        return result;
    }

    @Override // android.view.View.OnCapturedPointerListener
    public boolean onCapturedPointer(View view, MotionEvent event) {
        TouchpadRotationMode effectiveMode = TouchpadRotationMode.OFF;
        if (this.touchpadRotationMode != TouchpadRotationMode.OFF) {
            InputDevice device = event.getDevice();
            if (TouchpadRotationMode.shouldRotateCapturedEvent(this, event)
                    && !ExternalController.isGameController(device)) {
                effectiveMode = resolveEffectiveTouchpadRotationMode();
            }
            int deviceId = event.getDeviceId();
            if (deviceId != lastLoggedCapturedDeviceId || effectiveMode != lastLoggedEffectiveMode) {
                lastLoggedCapturedDeviceId = deviceId;
                lastLoggedEffectiveMode = effectiveMode;
                int deviceSources = device != null ? device.getSources() : 0;
                String deviceName = device != null ? device.getName() : "null";
                int vendorId = device != null ? device.getVendorId() : 0;
                int productId = device != null ? device.getProductId() : 0;
                String isExternal = (device != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                        ? Boolean.toString(device.isExternal())
                        : "unknown";
                Timber.tag("TouchpadView").d(
                        "onCapturedPointer: configuredMode=%s effectiveMode=%s displayRotation=%d eventSource=0x%x deviceId=%d deviceName=%s vendorId=0x%x productId=0x%x isExternal=%s deviceSources=0x%x",
                        this.touchpadRotationMode,
                        effectiveMode,
                        cachedBuiltInDisplayRotation,
                        event.getSource(),
                        deviceId,
                        deviceName,
                        vendorId,
                        productId,
                        isExternal,
                        deviceSources);
            }
        }

        if (event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) {
            return handleTouchpadEvent(event, true, effectiveMode);
        }
        if (event.getAction() == MotionEvent.ACTION_MOVE ||
            event.getAction() == MotionEvent.ACTION_HOVER_MOVE) {
            float dx = 0f;
            float dy = 0f;

            int historySize = event.getHistorySize();
            for (int i = 0; i < historySize; i++) {
                dx += event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_X, i);
                dy += event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_Y, i);
            }

            dx += event.getAxisValue(MotionEvent.AXIS_RELATIVE_X);
            dy += event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y);
            if (effectiveMode != TouchpadRotationMode.OFF
                    && (event.getSource() & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
                    && dx == 0f && dy == 0f) {
                for (int i = 0; i < historySize; i++) {
                    dx += event.getHistoricalAxisValue(MotionEvent.AXIS_X, i);
                    dy += event.getHistoricalAxisValue(MotionEvent.AXIS_Y, i);
                }
                dx += event.getAxisValue(MotionEvent.AXIS_X);
                dy += event.getAxisValue(MotionEvent.AXIS_Y);
            }
            if (effectiveMode != TouchpadRotationMode.OFF) {
                float rotatedDx = TouchpadRotationMode.rotateX(dx, dy, effectiveMode);
                float rotatedDy = TouchpadRotationMode.rotateY(dx, dy, effectiveMode);
                dx = rotatedDx;
                dy = rotatedDy;
            }
            this.xServer.injectPointerMoveDelta(Mathf.roundPoint(dx), Mathf.roundPoint(dy));
            return true;
        }
        event.setSource(event.getSource() | InputDevice.SOURCE_MOUSE);
        return onExternalMouseEvent(event);
    }

    public void setSimTouchScreen(boolean simTouchScreen) {
        this.simTouchScreen = simTouchScreen;
        xServer.setSimulateTouchScreen(this.simTouchScreen);
    }

    public boolean isSimTouchScreen() {
        return simTouchScreen;
    }

    public void setTouchscreenMode(boolean isTouchscreenMode) {
        Log.d("TouchpadView", "Setting touchscreen mode to " + isTouchscreenMode);
        this.isTouchscreenMode = isTouchscreenMode;
    }

    public boolean isTouchscreenMode() {
        return this.isTouchscreenMode;
    }

    public void setGestureConfig(TouchGestureConfig config) {
        this.gestureConfig = config != null ? config : new TouchGestureConfig();
    }

    public TouchGestureConfig getGestureConfig() {
        return this.gestureConfig;
    }

    public void setShowKeyboardCallback(Runnable callback) {
        this.showKeyboardCallback = callback;
    }

    public void setOpenRadialMenuCallback(OpenRadialMenuCallback callback) {
        this.openRadialMenuCallback = callback;
    }

    public void setClickHighlightListener(ClickHighlightListener listener) {
        this.clickHighlightListener = listener;
    }

    public void setTouchscreenMouseDisabled(boolean disabled) {
        this.touchscreenMouseDisabled = disabled;
    }
}
