package com.winlator.inputcontrols;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.winlator.PrefManager;
import com.winlator.math.Mathf;
import com.winlator.winhandler.WinHandler;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;

public class ExternalController {
    public static final float STICK_DEAD_ZONE = 0.15f;
    public static final byte IDX_BUTTON_A = 0;
    public static final byte IDX_BUTTON_B = 1;
    public static final byte IDX_BUTTON_X = 2;
    public static final byte IDX_BUTTON_Y = 3;
    public static final byte IDX_BUTTON_L1 = 4;
    public static final byte IDX_BUTTON_R1 = 5;
    public static final byte IDX_BUTTON_SELECT = 6;
    public static final byte IDX_BUTTON_START = 7;
    public static final byte IDX_BUTTON_L3 = 8;
    public static final byte IDX_BUTTON_R3 = 9;
    public static final byte IDX_BUTTON_L2 = 10;
    public static final byte IDX_BUTTON_R2 = 11;
    public static final byte TRIGGER_IS_BUTTON = 0;
    public static final byte TRIGGER_IS_AXIS = 1;
    public static final byte TRIGGER_IS_BOTH = 2;

    // Controllers for players 2-4 are created on demand by WinHandler and do not belong to a
    // ControlsProfile, so the active profile's tuning is shared. Publishing one immutable object
    // prevents an input event from observing a mixture of old and new values while settings save.
    private static final class StickTuningConfig {
        final float deadzoneLeft;
        final float deadzoneRight;
        final float sensitivityLeft;
        final float sensitivityRight;
        final ControlsProfile.StickDeadzoneMode deadzoneModeLeft;
        final ControlsProfile.StickDeadzoneMode deadzoneModeRight;
        final ControlsProfile.StickDigitalMode directionModeLeft;
        final ControlsProfile.StickDigitalMode directionModeRight;
        final Object owner;
        final boolean enabled;

        StickTuningConfig(@Nullable ControlsProfile profile, @Nullable Object owner) {
            boolean tuningEnabled = profile != null && profile.isStickTuningConfigured();
            enabled = tuningEnabled;
            deadzoneLeft = tuningEnabled
                    ? profile.getLeftStickDeadzone()
                    : ControlsProfile.MIN_STICK_DEADZONE;
            deadzoneRight = tuningEnabled
                    ? profile.getRightStickDeadzone()
                    : ControlsProfile.MIN_STICK_DEADZONE;
            sensitivityLeft = tuningEnabled
                    ? profile.getLeftStickSensitivity()
                    : ControlsProfile.DEFAULT_STICK_SENSITIVITY;
            sensitivityRight = tuningEnabled
                    ? profile.getRightStickSensitivity()
                    : ControlsProfile.DEFAULT_STICK_SENSITIVITY;
            deadzoneModeLeft = tuningEnabled
                    ? profile.getLeftStickDeadzoneMode()
                    : ControlsProfile.DEFAULT_STICK_DEADZONE_MODE;
            deadzoneModeRight = tuningEnabled
                    ? profile.getRightStickDeadzoneMode()
                    : ControlsProfile.DEFAULT_STICK_DEADZONE_MODE;
            directionModeLeft = tuningEnabled
                    ? profile.getLeftStickDigitalMode()
                    : ControlsProfile.DEFAULT_STICK_DIGITAL_MODE;
            directionModeRight = tuningEnabled
                    ? profile.getRightStickDigitalMode()
                    : ControlsProfile.DEFAULT_STICK_DIGITAL_MODE;
            this.owner = owner;
        }
    }

    private static volatile StickTuningConfig stickTuning = new StickTuningConfig(null, null);

    private String id;
    private String name;
    private int deviceId = -1;
    private byte triggerType = TRIGGER_IS_AXIS;
    private final ArrayList<ExternalControllerBinding> controllerBindings = new ArrayList<>();
    // Bumped on add and remove, so a cache of the bindings also notices a swap that keeps the count.
    private int controllerBindingsVersion;
    public final GamepadState state = new GamepadState();
    private boolean processTriggerButtonOnMotionEvent = true;
    private float rawThumbLX;
    private float rawThumbLY;
    private float rawThumbRX;
    private float rawThumbRY;
    private int snappedLeftDirection = StickVectorProcessor.DIRECTION_NONE;
    private int snappedRightDirection = StickVectorProcessor.DIRECTION_NONE;
    // Reused by tuneStick() instead of allocating on every stick event.
    private final StickVectorProcessor.MutableVector tunedStick = new StickVectorProcessor.MutableVector();

    /** Applies {@code profile}'s stick tuning until its owner releases the shared configuration. */
    public static synchronized void setStickTuning(ControlsProfile profile, @NonNull Object owner) {
        stickTuning = new StickTuningConfig(profile, owner);
    }

    /** Clears tuning only when {@code owner} still owns the active configuration. */
    public static synchronized void clearStickTuning(@NonNull Object owner) {
        if (stickTuning.owner == owner) stickTuning = new StickTuningConfig(null, null);
    }

    public String getName() {
        return this.name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getId() {
        return this.id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public byte getTriggerType() {
        return triggerType;
    }

    public void setTriggerType(byte mode) {
        triggerType = mode;
    }

    private Context context;

    public void setContext(Context context) {
        this.context = context;
        PrefManager.init(context);
    }

    public int getDeviceId() {
        if (this.deviceId == -1) {
            int[] deviceIds = InputDevice.getDeviceIds();
            int length = deviceIds.length;
            int i = 0;
            while (true) {
                if (i < length) {
                    int deviceId = deviceIds[i];
                InputDevice device = InputDevice.getDevice(deviceId);
                    if (device == null || !device.getDescriptor().equals(this.id)) {
                        i++;
                    } else {
                    this.deviceId = deviceId;
                    break;
                    }
                } else {
                    break;
                }
            }
        }
        return this.deviceId;
    }

    public boolean isConnected() {
        for (int deviceId : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(deviceId);
            if (device != null && device.getDescriptor().equals(this.id)) {
                return true;
            }
        }
        return false;
    }

    public ExternalControllerBinding getControllerBinding(int keyCode) {
        Iterator<ExternalControllerBinding> it = this.controllerBindings.iterator();
        while (it.hasNext()) {
            ExternalControllerBinding controllerBinding = it.next();
            if (controllerBinding.getKeyCodeForAxis() == keyCode) {
                return controllerBinding;
            }
        }
        return null;
    }

    public ExternalControllerBinding getControllerBindingAt(int index) {
        return this.controllerBindings.get(index);
    }

    public void addControllerBinding(ExternalControllerBinding controllerBinding) {
        if (getControllerBinding(controllerBinding.getKeyCodeForAxis()) == null) {
            this.controllerBindings.add(controllerBinding);
            this.controllerBindingsVersion++;
        }
    }

    public int getPosition(ExternalControllerBinding controllerBinding) {
        return this.controllerBindings.indexOf(controllerBinding);
    }

    public void removeControllerBinding(ExternalControllerBinding controllerBinding) {
        if (this.controllerBindings.remove(controllerBinding)) this.controllerBindingsVersion++;
    }

    public int getControllerBindingCount() {
        return this.controllerBindings.size();
    }

    public int getControllerBindingsVersion() {
        return this.controllerBindingsVersion;
    }

    public ArrayList<ExternalControllerBinding> getControllerBindings() {
        return new ArrayList<>(this.controllerBindings);
    }

    public JSONObject toJSONObject() {
        try {
            if (this.controllerBindings.isEmpty()) {
                return null;
            }
            JSONObject controllerJSONObject = new JSONObject();
            controllerJSONObject.put("id", this.id);
            controllerJSONObject.put("name", this.name);
            JSONArray controllerBindingsJSONArray = new JSONArray();
            Iterator<ExternalControllerBinding> it = this.controllerBindings.iterator();
            while (it.hasNext()) {
                ExternalControllerBinding controllerBinding = it.next();
                controllerBindingsJSONArray.put(controllerBinding.toJSONObject());
            }
            controllerJSONObject.put("controllerBindings", controllerBindingsJSONArray);
            return controllerJSONObject;
        } catch (JSONException e) {
            return null;
        }
    }

    public boolean equals(Object obj) {
        return obj instanceof ExternalController ? ((ExternalController)obj).id.equals(this.id) : super.equals(obj);
    }
    @NonNull
    @Override
    public String toString() {
        return getDeviceId() + " | " + getName();
    }

    static float resolveRawAxis(boolean reported, float retained, float value) {
        return JoyConSupport.axisValue(reported, retained, value);
    }

    private void processJoystickInput(MotionEvent event, InputDevice device, boolean isJoyCon, int historyPos) {
        boolean z = false;
        int source = event.getSource();
        rawThumbLX = updateRawAxis(event, device, source, MotionEvent.AXIS_X, historyPos, rawThumbLX);
        rawThumbLY = updateRawAxis(event, device, source, MotionEvent.AXIS_Y, historyPos, rawThumbLY);
        rawThumbRX = updateRawAxis(event, device, source, MotionEvent.AXIS_Z, historyPos, rawThumbRX);
        rawThumbRY = updateRawAxis(event, device, source, MotionEvent.AXIS_RZ, historyPos, rawThumbRY);
        StickTuningConfig tuning = stickTuning;
        if (tuning.enabled) {
            tuneStick(rawThumbLX, rawThumbLY, tuning.deadzoneLeft, tuning.sensitivityLeft,
                    tuning.deadzoneModeLeft, tuning.directionModeLeft, false);
            this.state.thumbLX = tunedStick.x;
            this.state.thumbLY = tunedStick.y;
            tuneStick(rawThumbRX, rawThumbRY, tuning.deadzoneRight, tuning.sensitivityRight,
                    tuning.deadzoneModeRight, tuning.directionModeRight, true);
            this.state.thumbRX = tunedStick.x;
            this.state.thumbRY = tunedStick.y;
        } else {
            // Untuned: tune() would be the identity, so skip its math.
            snappedLeftDirection = StickVectorProcessor.DIRECTION_NONE;
            snappedRightDirection = StickVectorProcessor.DIRECTION_NONE;
            this.state.thumbLX = Mathf.clamp(rawThumbLX, -1, 1);
            this.state.thumbLY = Mathf.clamp(rawThumbLY, -1, 1);
            this.state.thumbRX = Mathf.clamp(rawThumbRX, -1, 1);
            this.state.thumbRY = Mathf.clamp(rawThumbRY, -1, 1);
        }
        if (historyPos == -1 && !isJoyCon) {
            float axisX = getCenteredAxis(event, MotionEvent.AXIS_HAT_X, -1);
            float axisY = getCenteredAxis(event, MotionEvent.AXIS_HAT_Y, -1);
            GamepadState gamepadState = this.state;
            gamepadState.dpad[0] = axisY == -1.0f;
            GamepadState gamepadState2 = this.state;
            gamepadState2.dpad[1] = axisX == 1.0f;
            GamepadState gamepadState3 = this.state;
            gamepadState3.dpad[2] = axisY == 1.0f;
            GamepadState gamepadState4 = this.state;
            boolean[] zArr = gamepadState4.dpad;
            if (axisX == -1.0f) {
                z = true;
            }
            zArr[3] = z;
        }
    }

    private void tuneStick(
            float x,
            float y,
            float deadzone,
            float sensitivity,
            ControlsProfile.StickDeadzoneMode deadzoneMode,
            ControlsProfile.StickDigitalMode directionMode,
            boolean rightStick) {
        StickVectorProcessor.tune(x, y, deadzone, sensitivity, deadzoneMode, tunedStick);
        applyDirectionSnapping(tunedStick, directionMode, rightStick);
    }

    StickVectorProcessor.Vector applyDirectionSnapping(
            StickVectorProcessor.Vector vector,
            ControlsProfile.StickDigitalMode mode,
            boolean rightStick) {
        StickVectorProcessor.MutableVector snapped = new StickVectorProcessor.MutableVector(vector.x, vector.y);
        applyDirectionSnapping(snapped, mode, rightStick);
        return snapped.toVector();
    }

    private void applyDirectionSnapping(
            StickVectorProcessor.MutableVector vector,
            ControlsProfile.StickDigitalMode mode,
            boolean rightStick) {
        ControlsProfile.StickDigitalMode resolvedMode = mode != null
                ? mode
                : ControlsProfile.DEFAULT_STICK_DIGITAL_MODE;
        if (resolvedMode == ControlsProfile.StickDigitalMode.UNRESTRICTED) {
            if (rightStick) snappedRightDirection = StickVectorProcessor.DIRECTION_NONE;
            else snappedLeftDirection = StickVectorProcessor.DIRECTION_NONE;
            return;
        }
        int previousDirection = rightStick ? snappedRightDirection : snappedLeftDirection;
        int direction = StickVectorProcessor.snapDirection(
                vector.x, vector.y, resolvedMode, previousDirection);
        if (rightStick) snappedRightDirection = direction;
        else snappedLeftDirection = direction;
        StickVectorProcessor.snapToDirection(vector.x, vector.y, direction, vector);
    }

    private static float updateRawAxis(
            MotionEvent event, InputDevice device, int source, int axis, int historyPos, float retained) {
        InputDevice.MotionRange range = device != null ? device.getMotionRange(axis, source) : null;
        float value = 0.0f;
        if (range != null) {
            float raw = historyPos < 0 ? event.getAxisValue(axis) : event.getHistoricalAxisValue(axis, historyPos);
            if (Math.abs(raw) > range.getFlat()) value = raw;
        }
        return resolveRawAxis(range != null, retained, value);
    }

    private void processTriggerButton(MotionEvent event) {
        float l = event.getAxisValue(event.getAxisValue(MotionEvent.AXIS_LTRIGGER) == 0.0f ? MotionEvent.AXIS_BRAKE : MotionEvent.AXIS_LTRIGGER);
        float r = event.getAxisValue(event.getAxisValue(MotionEvent.AXIS_RTRIGGER) == 0.0f ? MotionEvent.AXIS_GAS : MotionEvent.AXIS_RTRIGGER);
        l = (l <= 0.01f) ? 0.0f : Math.min(1.0f, Math.max(0.0f, l));
        r = (r <= 0.01f) ? 0.0f : Math.min(1.0f, Math.max(0.0f, r));
        this.state.triggerL = l;
        this.state.triggerR = r;
        this.state.setPressed(IDX_BUTTON_L2, l > 0.0f);
        this.state.setPressed(IDX_BUTTON_R2, r > 0.0f);
    }

    public boolean isXboxController() {
        InputDevice device = InputDevice.getDevice(getDeviceId());
        if (device == null) return false;
        int vendorId = device.getVendorId();
        return vendorId == 0x045E; // Microsoft's Vendor ID for Xbox controllers
    }

    private void processXboxTriggerButton(MotionEvent event) {
        // Retrieve axis values for triggers
        float l = event.getAxisValue(MotionEvent.AXIS_LTRIGGER) == 0f
                ? event.getAxisValue(MotionEvent.AXIS_BRAKE)
                : event.getAxisValue(MotionEvent.AXIS_LTRIGGER);
        float r = event.getAxisValue(MotionEvent.AXIS_RTRIGGER) == 0f
                ? event.getAxisValue(MotionEvent.AXIS_GAS)
                : event.getAxisValue(MotionEvent.AXIS_RTRIGGER);

        // Simulate full press by setting trigger values to 1.0f when pulled
        if (l > 0.0f) {
            state.triggerL = 1.0f; // Simulate full press
            state.setPressed(IDX_BUTTON_L2, true);
        } else {
            state.triggerL = 0.0f; // Simulate release
            state.setPressed(IDX_BUTTON_L2, false);
        }

        if (r > 0.0f) {
            state.triggerR = 1.0f; // Simulate full press
            state.setPressed(IDX_BUTTON_R2, true);
        } else {
            state.triggerR = 0.0f; // Simulate release
            state.setPressed(IDX_BUTTON_R2, false);
        }
    }

    public boolean updateStateFromMotionEvent(MotionEvent event) {
        if (isJoystickDevice(event)) {
            InputDevice device = event.getDevice();
            boolean isJoyCon = JoyConSupport.isJoyCon(device);
            if (triggerType == TRIGGER_IS_AXIS && !isJoyCon)
                processTriggerButton(event);
            else if (triggerType == TRIGGER_IS_BUTTON && isXboxController())
                processXboxTriggerButton(event);
            // Only the newest sample of a batch counts, except under direction snapping, whose hysteresis follows each one.
            if (snapsDirections(stickTuning)) {
                int historySize = event.getHistorySize();
                for (int i = 0; i < historySize; i++) processJoystickInput(event, device, isJoyCon, i);
            }
            processJoystickInput(event, device, isJoyCon, -1);
            return true;
        }
        return false;
    }

    private static boolean snapsDirections(StickTuningConfig tuning) {
        return tuning.enabled && (isSnapping(tuning.directionModeLeft) || isSnapping(tuning.directionModeRight));
    }

    private static boolean isSnapping(@Nullable ControlsProfile.StickDigitalMode mode) {
        return mode != null && mode != ControlsProfile.StickDigitalMode.UNRESTRICTED;
    }

    public boolean updateStateFromKeyEvent(KeyEvent event) {
        boolean z = false;
        boolean pressed = event.getAction() == KeyEvent.ACTION_DOWN;
        int keyCode = JoyConSupport.remapKeyCode(event.getDevice(), event);
        int buttonIdx = getButtonIdxByKeyCode(keyCode);
        if (buttonIdx != -1) {
            if (buttonIdx == IDX_BUTTON_L2) {
                if (triggerType == TRIGGER_IS_BUTTON || JoyConSupport.isJoyCon(event.getDevice())) {
                    state.triggerL = pressed ? 1.0f : 0f;
                    state.setPressed(buttonIdx, pressed);
                } else
                    return true;
            } else if (buttonIdx == IDX_BUTTON_R2) {
                if (triggerType == TRIGGER_IS_BUTTON || JoyConSupport.isJoyCon(event.getDevice())) {
                    state.triggerR = pressed ? 1.0f : 0f;
                    state.setPressed(buttonIdx, pressed);
                } else
                    return true;
            } else
                state.setPressed(buttonIdx, pressed);
            return true;
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                GamepadState gamepadState = this.state;
                gamepadState.dpad[0] = pressed;
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                GamepadState gamepadState2 = this.state;
                boolean[] zArr = gamepadState2.dpad;
                if (pressed) {
                    z = true;
                }
                zArr[2] = z;
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                GamepadState gamepadState3 = this.state;
                boolean[] zArr2 = gamepadState3.dpad;
                if (pressed) {
                    z = true;
                }
                zArr2[3] = z;
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                GamepadState gamepadState4 = this.state;
                boolean[] zArr3 = gamepadState4.dpad;
                if (pressed) {
                    z = true;
                }
                zArr3[1] = z;
                return true;
            default:
                return false;
        }
    }

    public static ArrayList<ExternalController> getControllers() {
        int[] deviceIds = InputDevice.getDeviceIds();
        ArrayList<ExternalController> controllers = new ArrayList<>();
        for (int i = deviceIds.length-1; i >= 0; i--) {
            InputDevice device = InputDevice.getDevice(deviceIds[i]);
            if (isGameController(device)) {
                ExternalController controller = new ExternalController();
                controller.setId(device.getDescriptor());
                controller.setName(device.getName());
                controllers.add(controller);
            }
        }
        return controllers;
    }

    public static ExternalController getController(String id) {
        Iterator<ExternalController> it = getControllers().iterator();
        while (it.hasNext()) {
            ExternalController controller = it.next();
            if (controller.getId().equals(id)) {
                return controller;
            }
        }
        return null;
    }

    public static ExternalController getController(int deviceId) {
        int[] deviceIds = InputDevice.getDeviceIds();
        for (int i = deviceIds.length-1; i >= 0; i--) {
            if (deviceIds[i] == deviceId || deviceId == 0) {
                InputDevice device = InputDevice.getDevice(deviceIds[i]);
                if (isGameController(device)) {
                    ExternalController controller = new ExternalController();
                    controller.setId(device.getDescriptor());
                    controller.setName(device.getName());
                    controller.deviceId = deviceIds[i];
                    return controller;
                }
            }
        }
        return null;
    }

    // hasKeys() is a binder call, and this runs on every input event. A changed device comes back as a new InputDevice.
    private static final class GameControllerCheck {
        final InputDevice device;
        final boolean isGameController;

        GameControllerCheck(InputDevice device, boolean isGameController) {
            this.device = device;
            this.isGameController = isGameController;
        }
    }

    private static final ConcurrentHashMap<Integer, GameControllerCheck> gameControllerChecks = new ConcurrentHashMap<>();

    public static void forgetDevice(int deviceId) {
        gameControllerChecks.remove(deviceId);
    }

    public static boolean isGameController(InputDevice device) {
        if (device == null) return false;
        GameControllerCheck cached = gameControllerChecks.get(device.getId());
        if (cached != null && cached.device == device) return cached.isGameController;
        boolean result = computeIsGameController(device);
        gameControllerChecks.put(device.getId(), new GameControllerCheck(device, result));
        return result;
    }

    private static boolean computeIsGameController(InputDevice device) {
        if (device.isVirtual()) return false;

        boolean isGamepad = device.supportsSource(InputDevice.SOURCE_GAMEPAD);
        boolean isJoystick = device.supportsSource(InputDevice.SOURCE_JOYSTICK);

        // Only consider axes reported under a controller source class. Composite HID
        // devices (e.g. keyboards with built-in touchpads) expose AXIS_X/AXIS_Y through
        // SOURCE_MOUSE and may wrongly claim SOURCE_JOYSTICK in their source mask, which
        // caused them to be treated as gamepads. SOURCE_GAMEPAD is queried as well, for
        // drivers that attach the sticks to the gamepad source instead.
        boolean hasAxes =
                hasControllerAxis(device, android.view.MotionEvent.AXIS_X) ||
                        hasControllerAxis(device, android.view.MotionEvent.AXIS_Y);

        boolean[] hasGamepadKeysArray = device.hasKeys(
                KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_BUTTON_X,
                KeyEvent.KEYCODE_BUTTON_Y
        );

        boolean hasGamepadKeys = false;
        for (boolean hasKey : hasGamepadKeysArray) {
            if (hasKey) {
                hasGamepadKeys = true;
                break;
            }
        }

        return (isGamepad && hasGamepadKeys) ||
                (isJoystick && hasAxes);
    }

    /** Shared with {@link ControllerManager#isGameController(InputDevice)}. */
    static boolean hasControllerAxis(InputDevice device, int axis) {
        return device.getMotionRange(axis, InputDevice.SOURCE_JOYSTICK) != null ||
                device.getMotionRange(axis, InputDevice.SOURCE_GAMEPAD) != null;
    }

    public static float getCenteredAxis(MotionEvent event, int axis, int historyPos) {
        if (axis == MotionEvent.AXIS_HAT_X || axis == MotionEvent.AXIS_HAT_Y) {
            float value = event.getAxisValue(axis);
            if (Math.abs(value) == 1.0f) {
                return value;
        }
            return 0.0f;
        }
        InputDevice device = event.getDevice();
        InputDevice.MotionRange range = device != null ? device.getMotionRange(axis, event.getSource()) : null;
        if (range != null) {
            float flat = range.getFlat();
            float value2 = historyPos < 0 ? event.getAxisValue(axis) : event.getHistoricalAxisValue(axis, historyPos);
            if (Math.abs(value2) > flat) {
                return value2;
            }
            return 0.0f;
        }
        return 0.0f;
    }

    public static boolean isJoystickDevice(MotionEvent event) {
        return (event.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK && event.getAction() == MotionEvent.ACTION_MOVE;
    }

    public static int getButtonIdxByKeyCode(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A:
                return IDX_BUTTON_A;
            case KeyEvent.KEYCODE_BUTTON_B:
                return IDX_BUTTON_B;
            case KeyEvent.KEYCODE_BUTTON_C:
            case KeyEvent.KEYCODE_BUTTON_Z:
            default:
                return -1;
            case KeyEvent.KEYCODE_BUTTON_X:
                return IDX_BUTTON_X;
            case KeyEvent.KEYCODE_BUTTON_Y:
                return IDX_BUTTON_Y;
            case KeyEvent.KEYCODE_BUTTON_L1:
                return IDX_BUTTON_L1;
            case KeyEvent.KEYCODE_BUTTON_R1:
                return IDX_BUTTON_R1;
            case KeyEvent.KEYCODE_BUTTON_L2:
                return IDX_BUTTON_L2;
            case KeyEvent.KEYCODE_BUTTON_R2:
                return IDX_BUTTON_R2;
            case KeyEvent.KEYCODE_BUTTON_THUMBL:
                return IDX_BUTTON_L3;
            case KeyEvent.KEYCODE_BUTTON_THUMBR:
                return IDX_BUTTON_R3;
            case KeyEvent.KEYCODE_BUTTON_START:
                return IDX_BUTTON_START;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                return IDX_BUTTON_SELECT;
        }
    }
}
